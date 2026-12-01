package ru.evgen.hermes

import android.app.BroadcastOptions
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * The tap on «Разрешить» / «Отклонить» in an approval notification.
 *
 * This is the only place in the app that grants a state-changing command, and it
 * is deliberately a broadcast receiver with two fixed answers: no free-form text,
 * no "remember my choice", nothing an agent can forge. The verdict goes straight
 * to the host, which owns the queue — the app never decides on its own that a
 * command may run.
 */
class BridgeApprovalReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val allow = intent.action == ACTION_ALLOW
        val pending = goAsync()
        Thread {
            try {
                val client = BridgeClient(context)
                val sent = client.decide(id, allow)
                Diag.log("bridge", "решение по $id: " + if (allow) "разрешено" else "отклонено" +
                    if (sent) "" else " (не доставлено)")
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(Notifications.bridgeApprovalId(id))
                // The command is runnable now: wake the loop instead of waiting out
                // the current long-poll window.
                if (allow && sent) BridgeService.nudge(context)
            } finally {
                pending.finish()
            }
        }.apply { isDaemon = true }.start()
    }

    companion object {
        const val ACTION_ALLOW = "ru.evgen.hermes.BRIDGE_ALLOW"
        const val ACTION_DENY = "ru.evgen.hermes.BRIDGE_DENY"
        const val EXTRA_ID = "command_id"
    }
}
