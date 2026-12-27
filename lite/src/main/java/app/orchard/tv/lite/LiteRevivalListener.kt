package app.orchard.tv.lite

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.util.Log
import java.io.FileDescriptor
import java.io.PrintWriter

/**
 * Brings the guard back after the firmware kills Aerial Lite.
 *
 * Xiaomi force-stops every third-party app when the TV goes to standby, and Android drops a
 * force-stopped app's accessibility service from the enabled list for good. Notification listeners
 * are treated differently: the system keeps the approval and binds the listener again shortly after
 * its process dies. That rebind is what reliably restarts Lite after a standby, so it is used for
 * exactly this. No notification is read or touched.
 */
class LiteRevivalListener : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())
    private var attempts = 0
    private var destroyed = false
    private var watchingUnlock = false
    private val check = Runnable { checkGuard() }
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = start("user unlocked")
    }

    override fun onCreate() {
        super.onCreate()
        // Some firmwares bind this at boot but leave the guard listed and unbound; neither
        // onListenerConnected nor USER_UNLOCKED can be relied on alone.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_UNLOCKED))
                watchingUnlock = true
            }
        }
        start("service created")
    }

    override fun onListenerConnected() {
        if (destroyed) return
        Log.i(LiteGuardService.TAG, "revived by the notification listener binding")
        runCatching {
            LiteGuardSetup.ensureEnabled(this)
            if (!LiteGuardService.running) LiteGuardSetup.rebindIfStalled(this)
        }.onFailure { Log.w(LiteGuardService.TAG, "initial recovery failed", it) }
        start("listener connected")
    }

    private fun start(reason: String) {
        if (destroyed) return
        attempts = 0
        handler.removeCallbacks(check)
        handler.postDelayed(check, DELAYS_MS[0])
    }

    private fun checkGuard() {
        if (destroyed) return
        if (LiteGuardService.running) return
        if (attempts >= DELAYS_MS.size) return
        val delay = DELAYS_MS[attempts]
        attempts++
        runCatching {
            LiteGuardSetup.ensureEnabled(this)
            LiteGuardSetup.rebindIfStalled(this)
        }.onFailure { Log.w(LiteGuardService.TAG, "recovery attempt $attempts failed", it) }
        handler.postDelayed(check, delay)
    }

    override fun dump(fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        writer.println("Aerial Lite revival: attempts=$attempts guardRunning=${LiteGuardService.running}")
        writer.println("guardEnabled=${LiteGuardSetup.isEnabled(this)} canWrite=${LiteGuardSetup.canWrite(this)}")
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(check)
        if (watchingUnlock) runCatching { unregisterReceiver(unlocked) }
        watchingUnlock = false
        super.onDestroy()
    }

    private companion object {
        val DELAYS_MS = longArrayOf(5_000, 5_000, 10_000, 15_000, 30_000, 60_000)
    }
}
