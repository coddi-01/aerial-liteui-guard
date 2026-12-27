package app.orchard.tv.lite

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * Lite's Home Guard: what the full app has and Lite did not.
 *
 * On most China-market TVs the Home key is wired to the firmware's own launcher and the TV starts
 * that launcher again on boot and when it wakes from standby, whatever the default Home is. The
 * full app answers this with an accessibility service that notices the old launcher coming to the
 * front and switches back. This is the same idea, in Lite's own package and without AndroidX:
 *
 *  - the Home key is taken before the firmware sees it (Android 4.3 and up) and Lite is opened
 *    instead, so the old launcher does not even flash on screen;
 *  - whenever a stock launcher window does come to the front anyway (boot, standby wake, a key
 *    event that never reached us), Lite is opened over it;
 *  - only launcher windows are looked at. Nothing on screen is read or logged, and apps the viewer
 *    opens — including the TV's own input player, which declares Home on some TCL sets — are left
 *    alone.
 *
 * [LiteRevivalListener] and [LiteBootReceiver] bring the service back after the firmware kills the
 * process or a standby drops the service from the enabled list.
 */
class LiteGuardService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())

    /** Launcher package to the screens it shows for Home; rebuilt when packages change. */
    @Volatile
    private var homes: Map<String, Set<String>> = emptyMap()

    private var lastKickAt = 0L
    private var lastSelfAt = 0L
    private val kicks = ArrayDeque<Long>()
    private var coolUntil = 0L
    private var homeHeld = false
    private var packageWatch: BroadcastReceiver? = null

    private val refresh = Runnable { readHomes() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        // Android 4.3 and up: see the Home key before the window it would have opened. The
        // capability is declared in res/xml/lite_guard.xml; the flag itself only takes effect
        // once it is set here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            runCatching {
                val info = serviceInfo ?: AccessibilityServiceInfo()
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                serviceInfo = info
            }.onFailure { Log.w(TAG, "could not ask for key events", it) }
        }
        readHomes()
        watchPackages()
        // Back after being killed: the list may have lost the guard in standby.
        LiteGuardSetup.ensureEnabled(this)
        Log.i(TAG, "guard bound, ${homes.size} stock launcher(s) watched")
        announceOnce()
    }

    // ---- Home key ---------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR2) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                // A repeat is the tail of a press already taken.
                if (event.repeatCount > 0) return homeHeld
                // Taken before the firmware's launcher is asked to show itself. Lite in front is
                // the same case: started again through onNewIntent it goes back to the first tile,
                // which is what this key does in Lite. Only a key the guard actually acted on is
                // consumed — one it declines (stood down after flapping) goes through to the TV.
                homeHeld = bringHome(HOME_KEY)
                homeHeld
            }
            KeyEvent.ACTION_UP -> {
                val taken = homeHeld
                homeHeld = false
                taken
            }
            else -> false
        }
    }

    /**
     * A Home key that was taken but never turned into Lite — a firmware that blocks apps from
     * starting activities in the background without the "draw over other apps" allowance — is
     * handed back to the TV, so the key is never simply dead.
     */
    private val homeWatchdog = Runnable {
        if (SystemClock.uptimeMillis() - lastSelfAt < WATCHDOG_MS) return@Runnable
        Log.w(TAG, "Home was taken but Lite did not come to the front; giving the key back")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
        }
    }

    // ---- Stock launcher windows -------------------------------------------------------------

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) {
            lastSelfAt = SystemClock.uptimeMillis()
            return
        }
        val screens = homes[pkg] ?: return
        val cls = event.className?.toString()
        // The TV's own player declares Home on some TCL sets; anything but its launcher screen is
        // an app the viewer opened on purpose and stays.
        if (!cls.isNullOrEmpty() && cls !in screens) return
        handler.removeCallbacks(kickRunnable)
        handler.postDelayed(kickRunnable, SETTLE_MS)
    }

    private val kickRunnable = Runnable { bringHome(STOCK_IN_FRONT) }

    // ---- Bringing Lite forward --------------------------------------------------------------

    /** True when Lite was actually asked to come forward. */
    private fun bringHome(why: String): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now < coolUntil) return false
        if (now - lastKickAt < MIN_GAP_MS) return false
        lastKickAt = now
        noteKick(now)
        Log.i(TAG, "bringing Lite back: $why")
        val started = runCatching {
            startActivity(
                Intent(this, HomeActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            )
        }
        if (started.isFailure) Log.w(TAG, "could not start Lite", started.exceptionOrNull())
        if (why == HOME_KEY) {
            handler.removeCallbacks(homeWatchdog)
            handler.postDelayed(homeWatchdog, WATCHDOG_MS)
        }
        return true
    }

    /**
     * A firmware that puts its launcher back in front a moment after Lite guards against it would
     * be fought over forever; after too many switches in a short window the guard stands down for
     * a minute instead of flickering.
     */
    private fun noteKick(now: Long) {
        kicks.addLast(now)
        while (kicks.isNotEmpty() && now - kicks.first() > FLAP_WINDOW_MS) kicks.removeFirst()
        if (kicks.size > MAX_KICKS) {
            coolUntil = now + COOL_MS
            kicks.clear()
            Log.w(TAG, "the TV keeps taking Home back; standing down for ${COOL_MS / 1000}s")
        }
    }

    // ---- Which packages are launchers -------------------------------------------------------

    /**
     * The launchers to keep away, read the way the full app reads them: everything that declares
     * Home, plus the categories the vendor launchers hide behind (Coocaa's HOME.CC, LITE_HOME, …).
     * Only system apps count, unless one was made the default Home; an app the viewer installed
     * that merely declares Home must never be taken for the TV's own launcher.
     */
    private fun readHomes() {
        val pm = packageManager
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val default = runCatching { pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY) }
            .getOrDefault(emptyList())
        val wide = runCatching { pm.queryIntentActivities(homeIntent, 0) }.getOrDefault(emptyList())
        val vendor = runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN), PackageManager.GET_RESOLVED_FILTER)
                .filter { ri ->
                    ri.filter?.categoriesIterator()?.asSequence()?.any { c -> isVendorHomeCategory(c) } == true
                }
        }.getOrDefault(emptyList())
        val resolved = runCatching {
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()

        val found = HashMap<String, MutableSet<String>>()
        for (ri in default + wide + vendor) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName
            val name = ai.name ?: continue
            if (pkg == packageName) continue
            if (pkg in INPUT_PLAYERS) continue
            if (pkg in NOT_LAUNCHERS) continue
            // Fallback entries only show while nothing else can be Home; a setup screen the
            // firmware puts in front of Home until it has been gone through is not a launcher.
            if (ri.priority < 0) continue
            if (isSetup(ri)) continue
            if (name.endsWith(".FallbackHome")) continue
            val system = runCatching {
                (ai.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            }.getOrDefault(false)
            if (!system && pkg != resolved) continue
            // A tarpaulin screen behind the launcher's own Home entry (LeTV, Tencent's boxes).
            found.getOrPut(pkg) { LinkedHashSet() }.add(name)
            HOME_SCREENS_BEHIND_TRAMPOLINES[pkg]?.forEach { found.getOrPut(pkg) { LinkedHashSet() }.add(it) }
        }
        homes = found
    }

    private fun isSetup(ri: android.content.pm.ResolveInfo): Boolean {
        if (ri.priority <= 0) return false
        val target = ri.activityInfo?.let { it.packageName + "/" + it.name }.orEmpty()
        return Regex("setup|provision", RegexOption.IGNORE_CASE).containsMatchIn(target)
    }

    private fun isVendorHomeCategory(category: String): Boolean =
        category.startsWith(VENDOR_HOME_PREFIX) ||
            (category.endsWith(VENDOR_HOME_SUFFIX) &&
                category != "android.intent.category.SECONDARY_HOME" &&
                !category.endsWith("_AT_HOME"))

    /** Packages enabled, disabled, installed or removed change the list; fold the burst into one read. */
    private fun watchPackages() {
        if (packageWatch != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                handler.removeCallbacks(refresh)
                handler.postDelayed(refresh, PACKAGE_SETTLE_MS)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (runCatching { registerReceiver(receiver, filter) }.isSuccess) packageWatch = receiver
    }

    // ---- Lifecycle --------------------------------------------------------------------------

    /** Told once, so the owner can see the guard is on the first time it binds. */
    private fun announceOnce() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("guard_announced", false)) return
        prefs.edit().putBoolean("guard_announced", true).apply()
        runCatching { Toast.makeText(this, R.string.lite_guard_on, Toast.LENGTH_LONG).show() }
    }

    override fun onInterrupt() {
        // Nothing to interrupt: the guard holds no state between events.
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        packageWatch?.let { runCatching { unregisterReceiver(it) } }
        packageWatch = null
        super.onDestroy()
    }

    companion object {
        const val TAG = "AerialLiteGuard"

        @Volatile
        var running = false

        private const val MIN_GAP_MS = 700L
        private const val SETTLE_MS = 150L
        private const val WATCHDOG_MS = 1_200L
        private const val FLAP_WINDOW_MS = 20_000L
        private const val MAX_KICKS = 6
        private const val COOL_MS = 60_000L
        private const val PACKAGE_SETTLE_MS = 1_000L
        private const val VENDOR_HOME_PREFIX = "android.intent.category.HOME."
        private const val VENDOR_HOME_SUFFIX = "_HOME"

        private const val HOME_KEY = "Home key"
        private const val STOCK_IN_FRONT = "stock launcher in front"

        /** Where inputs play: a Home filter here is not a launcher (TCL 85G60E, issue #223). */
        private val INPUT_PLAYERS = setOf(
            "com.tcl.tv",
            "com.xiaomi.mitv.tvplayer",
            "com.skyworth.tv",
            "com.hisilicon.tvui",
        )

        /** Declare Home, show a splash on the way into apps (LeTV's app daemon, issue #328). */
        private val NOT_LAUNCHERS = setOf("com.stv.appdaemon", "com.letv.lekids")

        /** Launcher package to the screen its Home trampoline opens. */
        private val HOME_SCREENS_BEHIND_TRAMPOLINES = mapOf(
            "com.stv.deskplatform" to listOf("com.stv.deskplatform.ui.activity.Launcher"),
            "com.ktcp.launcher" to listOf("com.ktcp.launcher.activity.LauncherHomeSingleTaskActivity"),
            "com.cos.launcher" to listOf("com.dangbei.tvlauncher.IndexActivity"),
        )
    }
}
