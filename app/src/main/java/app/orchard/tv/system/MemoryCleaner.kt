package app.orchard.tv.system

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodManager

/**
 * Reclaims memory for the launcher.
 *
 * The answer to "free some memory" on Android is narrow on purpose: a launcher may ask the system
 * to reclaim processes it already considers expendable (`ActivityManager.killBackgroundProcesses`),
 * and the system still decides. Nothing here stops a process by force, deletes files, or touches
 * another app's data; a foreground app, a music player that owns audio focus, or a package the user
 * is watching is simply not touched because the system declines.
 *
 * Two things make this fiddly on televisions:
 *
 *  - From Android 7 the call only returns the caller's own processes (`runningAppProcesses`), so a
 *    launcher usually cannot see what else is running. When that happens the list is not usable as
 *    a candidate list, and the manual button asks about every installed application instead,
 *    letting the system drop whichever of them is in fact reclaimable.
 *  - From Android 14 the call is refused outright for apps without a privileged role, so there the
 *    answer is "unsupported" rather than a silent no-op.
 *
 * Whatever is protected cannot be reclaimed by this class even by accident: input methods, enabled
 * accessibility services (Home's own guard is one), notification listeners, the current Home, and
 * anything installed as a system app.
 */
object MemoryCleaner {

    private const val TAG = "AerialMem"

    enum class Outcome { Done, Unsupported, Protected, Failed, Busy }

    /**
     * @param requested how many packages were handed to the system (not how many actually died:
     *   only the system knows that)
     * @param limitedVisibility true when the process list showed nobody but us, so the count came
     *   from the wider fallback and says little about what was actually reclaimable
     */
    data class Result(
        val outcome: Outcome,
        val requested: Int = 0,
        val limitedVisibility: Boolean = false,
    )

    private val lock = Any()
    private var busy = false

    /** Free memory in bytes, the system's estimate for the whole device. */
    fun available(context: Context): Long {
        val info = ActivityManager.MemoryInfo()
        return runCatching {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
            info.availMem
        }.getOrDefault(0L)
    }

    /**
     * Ask the system to reclaim what it can.
     *
     * @param allowFallback when the process list is useless (Android 7+ televisions), also try every
     *   installed application. Suited to an explicit button press; the idle timer leaves it off,
     *   because walking the package list every few minutes is not free.
     */
    fun clean(context: Context, allowFallback: Boolean = true): Result {
        if (Build.VERSION.SDK_INT >= 34) {
            Log.i(TAG, "clean: unsupported on SDK ${Build.VERSION.SDK_INT}")
            return Result(Outcome.Unsupported)
        }
        synchronized(lock) {
            if (busy) return Result(Outcome.Busy)
            busy = true
        }
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val pm = context.packageManager
            val kept = protectedPackages(context)
            val running = am.runningAppProcesses.orEmpty()
            var requested = 0
            var sawSomeoneElse = false
            var onlyKept = false

            for (proc in running) {
                if (proc.uid == Process.myUid()) continue
                sawSomeoneElse = true
                val names = proc.pkgList.orEmpty().ifEmpty { arrayOf(proc.processName) }
                if (names.any { it in kept }) {
                    onlyKept = true
                    continue
                }
                if (proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) continue
                if (names.any { isSystem(pm, it) }) continue
                for (name in names) {
                    if (ask(am, name)) requested++
                }
            }

            var limited = !sawSomeoneElse
            if (limited && allowFallback) {
                for (app in pm.getInstalledApplications(0)) {
                    val pkg = app.packageName
                    if (pkg == context.packageName || pkg in kept) continue
                    if (app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) continue
                    if (ask(am, pkg)) requested++
                }
            }

            val outcome = when {
                requested > 0 -> Outcome.Done
                onlyKept -> Outcome.Protected
                else -> Outcome.Done
            }
            Log.i(TAG, "clean: requested=$requested limited=$limited kept=${kept.size}")
            return Result(outcome, requested, limited)
        } catch (e: SecurityException) {
            // No KILL_BACKGROUND_PROCESSES: the platform will not take the request at all.
            Log.w(TAG, "clean refused", e)
            return Result(Outcome.Failed)
        } catch (e: Exception) {
            Log.w(TAG, "clean failed", e)
            return Result(Outcome.Failed)
        } finally {
            synchronized(lock) { busy = false }
        }
    }

    private fun ask(am: ActivityManager, packageName: String): Boolean =
        runCatching { am.killBackgroundProcesses(packageName) }.isSuccess

    private fun isSystem(pm: PackageManager, packageName: String): Boolean = runCatching {
        pm.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    }.getOrDefault(false)

    /**
     * Packages that must survive a cleanup: us, whatever draws Home now, the keyboard, accessibility
     * services (Home's guard lives in one) and notification listeners (some firmwares bring Home
     * back through one).
     */
    private fun protectedPackages(context: Context): Set<String> {
        val kept = linkedSetOf(context.packageName)
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.inputMethodList.orEmpty().forEach { kept += it.packageName }
        }
        addServicePackages(context, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, kept)
        addServicePackages(context, "enabled_notification_listeners", kept)
        runCatching {
            val home = context.packageManager.resolveActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY,
            )
            home?.activityInfo?.packageName?.let { kept += it }
        }
        return kept
    }

    private fun addServicePackages(context: Context, key: String, into: MutableSet<String>) {
        runCatching {
            val value = Settings.Secure.getString(context.contentResolver, key) ?: return@runCatching
            for (entry in value.split(':')) {
                if (entry.isBlank()) continue
                ComponentName.unflattenFromString(entry)?.packageName?.let { into += it }
            }
        }
    }
}
