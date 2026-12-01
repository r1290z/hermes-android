package ru.evgen.hermes

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Keeps the phone reachable from the agent.
 *
 * Why a foreground service: the socket/poll lives in this process, and Android
 * freezes a backgrounded process within seconds — without the service the bridge
 * would work exactly until the first screen-off and then look broken from the
 * other side, with no error anywhere. The card is honest ("Мост включён") and
 * carries the off switch.
 *
 * What it does per cycle: heartbeat (so the host knows this phone is alive and
 * whether Shizuku can actually run anything), long-poll for work, run what it
 * gets through the same shell bridge `pm install` uses, report the result.
 * Commands that change state never arrive here — the host holds them until a
 * human taps the approval notification, which is why the poll also carries the
 * pending approvals.
 */
class BridgeService : Service() {

    private var worker: Thread? = null

    /** Wakes the loop when an approval was just answered, so the command runs now
     *  instead of after the current long-poll window expires. */
    @Volatile private var nudge = false

    /** Logged once per run of a stale server, not every poll — the loop is every few seconds. */
    @Volatile private var warnedStale = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBridge("выключен из уведомления")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_NUDGE) {
            nudge = true
            return START_STICKY
        }
        Notifications.ensureChannels(this)
        ensureChannel()
        Diag.init(this)
        // Same contract as the watch: startForeground() must happen on every path
        // that returns from startForegroundService(), or the process is killed.
        val posted = runCatching {
            startForeground(ID_BRIDGE, bridgeNotification("подключаюсь"))
            true
        }.getOrElse { e ->
            Diag.log("bridge", "передний план не включён: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
        if (!posted) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) {
            worker = Thread { loop() }.apply { isDaemon = true; start() }
            Diag.log("bridge", "мост запущен")
        }
        return START_STICKY
    }

    private fun loop() {
        val client = BridgeClient(this)
        var lastShizuku = ""
        try {
            while (true) {
                if (!BridgePrefs.enabled(this)) break
                val deadline = BridgePrefs.deadline(this)
                if (deadline > 0 && System.currentTimeMillis() > deadline) {
                    stopBridge("истекло время работы моста")
                    return
                }
                val shizuku = ShizukuInstall.state(this).name
                if (shizuku != lastShizuku) {
                    Diag.log("bridge", "Shizuku: ${ShizukuInstall.describe(this)}")
                    lastShizuku = shizuku
                }
                // Heartbeat every cycle: it is also how the host learns the bridge
                // is paused or the Shizuku grant was revoked while idle.
                client.heartbeat(shizuku)
                if (!BridgePrefs.enabled(this)) break

                val poll = client.poll(POLL_WAIT_S)
                if (poll.stale && !warnedStale) {
                    warnedStale = true
                    Diag.log("bridge", "сервер не спрашивает подтверждений: шлюз работает со старой" +
                        " версией моста — нужен перезапуск шлюза, иначе пишущие команды не дойдут")
                    updateCard("сервер устарел — перезапусти шлюз")
                } else if (!poll.stale) {
                    warnedStale = false
                }
                val command = poll.command
                if (command != null) {
                    run(command, client)
                    continue
                }
                if (poll.approvals.isNotEmpty()) {
                    for (a in poll.approvals) {
                        Diag.log("bridge", "ждёт разрешения: ${a.cmd.take(60)}")
                        Notifications.showBridgeApproval(this, a.id, a.cmd, a.note)
                    }
                    // The host answers a poll that carries approvals at once, so
                    // re-polling immediately would spin: pause briefly instead.
                    // Notifications are de-duplicated by id, so a repeat is silent.
                    sleep(APPROVAL_RECHECK_MS)
                }
            }
        } catch (e: InterruptedException) {
            // Expected on stop/destroy — not an error worth reporting.
        } catch (e: Throwable) {
            Diag.log("bridge", "цикл упал: ${e.javaClass.simpleName}: ${e.message}")
        }
        Diag.log("bridge", "мост остановлен")
        runCatching { stopForegroundCompat() }
        stopSelf()
    }

    /**
     * Runs one command through Shizuku and reports it.
     *
     * `ShizukuInstall.runCommand` hands back "<exit code>\n<output>" and answers on
     * the main thread, so the wait here is a latch — and a timeout, because a
     * command that hangs must not hold the bridge hostage: the host expires it
     * anyway, and saying "timeout" is more useful than silence.
     */
    private fun run(command: BridgeClient.Command, client: BridgeClient) {
        val started = System.currentTimeMillis()
        val latch = CountDownLatch(1)
        var raw = ""
        ShizukuInstall.runCommand(this, command.cmd) { out ->
            raw = out
            latch.countDown()
        }
        val finished = latch.await(command.timeoutS.toLong() + 5, TimeUnit.SECONDS)
        val took = System.currentTimeMillis() - started
        if (!finished) {
            Diag.log("bridge", "команда не ответила за ${command.timeoutS} с")
            client.result(command.id, -1, "", "нет ответа за ${command.timeoutS} с", took)
            return
        }
        // Shizuku hands back "<exit code>\n<output>" on success, but its own failures
        // arrive as prose ("ошибка вызова: ..."). Reporting those as "нет shell-доступа"
        // sent the reader to check Shizuku permissions for a binder failure — the
        // reason has to be the text Shizuku actually gave.
        val parsed = raw.substringBefore('\n').trim().toIntOrNull()
        val exit = parsed ?: -1
        val body = if (parsed != null) raw.substringAfter('\n', "") else ""
        val err = if (parsed != null) "" else raw.trim()
        Diag.log("bridge", "«${command.cmd.take(60)}» → exit $exit, ${took} мс")
        client.result(command.id, exit, body, err, took)
        updateCard("выполнено: ${command.cmd.take(40)}")
    }

    private fun sleep(ms: Long) {
        // Sleep in slices so a nudge (an approval just answered) is not stuck
        // behind a whole poll window.
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (nudge) {
                nudge = false
                return
            }
            Thread.sleep(200)
        }
    }

    private fun stopBridge(reason: String) {
        Diag.log("bridge", reason)
        BridgePrefs.setEnabled(this, false)
        BridgePrefs.clearDeadline(this)
        runCatching { BridgeClient(this).pause(true, reason) }
        worker?.interrupt()
        worker = null
        runCatching { stopForegroundCompat() }
        stopSelf()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CH_BRIDGE, "Мост к телефону", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Агент может выполнять команды на этом телефоне"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_APPROVAL, "Подтверждение команд", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Команда, которая изменит телефон, ждёт вашего решения"
            }
        )
    }

    private fun updateCard(text: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ID_BRIDGE, bridgeNotification(text))
        }
    }

    private fun bridgeNotification(text: String): android.app.Notification {
        val open = Intent(this, BridgeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val openPi = PendingIntent.getActivity(this, 81, open, flags)
        val stopPi = PendingIntent.getService(
            this, 82,
            Intent(this, BridgeService::class.java).apply { action = ACTION_STOP }, flags
        )
        val shizuku = ShizukuInstall.describe(this)
        return NotificationCompat.Builder(this, CH_BRIDGE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Мост включён")
            .setContentText(text)
            .setSubText("Shizuku: $shizuku")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Выключить", stopPi)
            .build()
    }

    companion object {
        const val ID_BRIDGE = 1200
        const val CH_BRIDGE = "bridge"
        const val CH_APPROVAL = "bridge_approval"
        const val ACTION_STOP = "ru.evgen.hermes.BRIDGE_STOP"
        const val ACTION_NUDGE = "ru.evgen.hermes.BRIDGE_NUDGE"

        private const val POLL_WAIT_S = 25
        private const val APPROVAL_RECHECK_MS = 5_000L

        fun start(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                // A bridge the user cannot see is a bridge they cannot stop.
                Diag.log("bridge", "нет разрешения на уведомления — не запускаю")
                return false
            }
            return try {
                val intent = Intent(context, BridgeService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                Diag.log("bridge", "старт не удался: ${e.javaClass.simpleName}")
                false
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, BridgeService::class.java)) }
        }

        /** Tells a running loop that an approval was answered. */
        fun nudge(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, BridgeService::class.java).apply { action = ACTION_NUDGE }
                )
            }
        }
    }
}
