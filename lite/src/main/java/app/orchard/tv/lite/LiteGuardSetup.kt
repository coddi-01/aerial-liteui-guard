package app.orchard.tv.lite

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Bookkeeping for Lite's Home Guard (the full app's GuardSetup, cut down to what a Lite TV needs):
 * whether the accessibility service is on, putting it back after a firmware takes it out, and
 * rebinding it when it is listed but unbound.
 *
 * All of the writes below need WRITE_SECURE_SETTINGS, which an ordinary install does not get:
 * it is granted once with adb (`pm grant app.orchard.tv.lite android.permission.WRITE_SECURE_SETTINGS`,
 * Lite already asks for it for the brightness slider). Without it the guard still works as long as
 * the owner switched it on in the TV's own accessibility settings; it just cannot put itself back.
 */
internal object LiteGuardSetup {
    const val TAG = "AerialLiteGuard"

    fun service(context: Context): ComponentName = ComponentName(context, LiteGuardService::class.java)

    fun canWrite(context: Context): Boolean =
        context.checkCallingOrSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    private fun entries(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun sameEntry(entry: String, want: String): Boolean =
        runCatching { ComponentName.unflattenFromString(entry)?.flattenToString() == want }.getOrDefault(false)

    fun isEnabled(context: Context): Boolean {
        val want = service(context).flattenToString()
        return entries(context).any { sameEntry(it, want) }
    }

    /**
     * Adds the guard back to the enabled list. Xiaomi force-stops third-party apps in standby, and
     * Android drops a force-stopped app's accessibility service from the list for good; this is the
     * only way back in without touching the TV.
     */
    fun ensureEnabled(context: Context) {
        if (!canWrite(context)) return
        if (isEnabled(context)) return
        runCatching {
            val cr = context.contentResolver
            val me = service(context).flattenToString()
            Settings.Secure.putString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                (entries(context) + me).joinToString(":"),
            )
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "guard put back into the enabled services")
        }.onFailure { Log.w(TAG, "could not put the guard back", it) }
    }

    /**
     * Off, then on. Some firmwares keep the guard in the list but never bind it again after a
     * standby wake, and writing the same list twice changes nothing; taking it out and putting it
     * back makes Android bind it afresh. A moment between the two writes, and the list is read
     * again so a service another app added meanwhile is kept.
     */
    fun rebindIfStalled(context: Context) {
        if (LiteGuardService.running) return
        if (!canWrite(context)) return
        if (!isEnabled(context)) {
            ensureEnabled(context)
            return
        }
        val me = service(context).flattenToString()
        runCatching {
            val cr = context.contentResolver
            val others = entries(context).filter { !sameEntry(it, me) }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching {
                    val now = entries(context).filter { !sameEntry(it, me) }
                    Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        (now + me).joinToString(":"),
                    )
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                    Log.i(TAG, "guard taken out and put back")
                }.onFailure { Log.w(TAG, "could not put the guard back again", it) }
            }, 1_500)
        }.onFailure { Log.w(TAG, "could not rebind the guard", it) }
    }
}
