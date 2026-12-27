package app.orchard.tv.lite

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Boot: put the guard back if a standby took it out of the enabled list, and show Lite on the way
 * up so a TV that starts its own launcher anyway ends on Aerial instead. Harmless when the guard is
 * off — the receiver only puts back a service the owner had already switched on.
 */
class LiteBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != "android.intent.action.QUICKBOOT_POWERON") return
        Log.i(LiteGuardService.TAG, "booted; checking the guard")
        LiteGuardSetup.ensureEnabled(context)
        if (!LiteGuardSetup.isEnabled(context)) return
        runCatching {
            context.startActivity(
                Intent(context, HomeActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                    ),
            )
        }.onFailure { Log.w(LiteGuardService.TAG, "could not open Lite at boot", it) }
    }
}
