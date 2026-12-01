package ru.evgen.hermes

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The bridge's own screen: the switch, what Shizuku can do, how long the bridge
 * may run, and a live check.
 *
 * The check matters more than it looks. "Мост включён" only says the service is
 * up; whether a command can actually run depends on Shizuku having its binder and
 * its grant, and whether the host can be reached depends on the session cookie.
 * Those are three different failures with one symptom — the agent saying it
 * cannot reach the phone — so the screen proves each one separately instead of
 * reporting a single vague state.
 */
class BridgeActivity : Activity() {

    private lateinit var switch: Switch
    private lateinit var state: TextView
    private lateinit var shizuku: TextView
    private lateinit var device: TextView
    private lateinit var log: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this)
        super.onCreate(savedInstanceState)
        // Palette before any view: colours resolve at inflation.
        Theme.apply(this)
        setContentView(R.layout.activity_bridge)
        Diag.init(this)

        switch = findViewById(R.id.switchBridge)
        state = findViewById(R.id.txtState)
        shizuku = findViewById(R.id.txtShizuku)
        device = findViewById(R.id.txtDevice)
        log = findViewById(R.id.txtLog)

        findViewById<android.widget.ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        switch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (!BridgePrefs.enabled(this)) BridgePrefs.enable(this, 0)
                if (!BridgeService.start(this)) {
                    switch.isChecked = false
                    BridgePrefs.setEnabled(this, false)
                    Toast.makeText(this, "Нет разрешения на уведомления — мост не запустить",
                        Toast.LENGTH_LONG).show()
                }
            } else {
                BridgePrefs.setEnabled(this, false)
                BridgePrefs.clearDeadline(this)
                Thread { runCatching { BridgeClient(this).pause(true, "выключен в приложении") } }.start()
                BridgeService.stop(this)
            }
            refresh()
        }

        findViewById<Button>(R.id.btn15).setOnClickListener { startFor(15) }
        findViewById<Button>(R.id.btn60).setOnClickListener { startFor(60) }
        findViewById<Button>(R.id.btnInf).setOnClickListener { startFor(0) }
        findViewById<Button>(R.id.btnTest).setOnClickListener { test() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun startFor(minutes: Int) {
        BridgePrefs.enable(this, minutes)
        if (!BridgeService.start(this)) {
            Toast.makeText(this, "Нет разрешения на уведомления — мост не запустить",
                Toast.LENGTH_LONG).show()
            BridgePrefs.setEnabled(this, false)
            switch.isChecked = false
        } else {
            switch.isChecked = true
        }
        refresh()
    }

    private fun refresh() {
        val on = BridgePrefs.enabled(this)
        if (switch.isChecked != on) switch.isChecked = on
        val shizukuState = ShizukuInstall.state(this)
        shizuku.text = "Shizuku: " + ShizukuInstall.describe(this)

        val deadline = BridgePrefs.deadline(this)
        val limit = when {
            !on -> ""
            deadline <= 0 -> " · без ограничения по времени"
            else -> " · до " + time(deadline)
        }
        val verdict = when {
            !on -> "Мост выключен: агент не может ничего выполнить на телефоне."
            shizukuState == ShizukuInstall.State.READY ->
                "Мост включён$limit. Агент может выполнять команды."
            shizukuState == ShizukuInstall.State.NOT_RUNNING ->
                "Мост включён, но Shizuku не запущен — команды не выполнятся." +
                    " Запусти Shizuku (беспроводная отладка) и вернись сюда."
            shizukuState == ShizukuInstall.State.NO_PERMISSION ->
                "Мост включён, но приложению не выдано разрешение Shizuku."
            else -> "Мост включён, но Shizuku не установлен — нужен shell-доступ."
        }
        state.text = verdict
        device.text = "Устройство: " + BridgePrefs.deviceId(this) + "\nСервер: " + ApiClient.get(this).base
        refreshLog()
    }

    /** Last commands from the host, so the screen shows what the bridge did. */
    private fun refreshLog() {
        Thread {
            val status = runCatching { BridgeClient(this).status() }.getOrNull()
            val text = if (status == null) {
                "Сервер не ответил — нет связи или сеанс истёк."
            } else {
                buildString {
                    append(queueLine(status))
                    val recent = status.optJSONArray("recent")
                    if (recent != null && recent.length() > 0) {
                        append("\n\nПоследние команды:")
                        for (i in 0 until recent.length()) {
                            val c = recent.optJSONObject(i) ?: continue
                            append("\n").append(row(c))
                        }
                    }
                }
            }
            runOnUiThread { if (!isFinishing) log.text = text }
        }.apply { isDaemon = true }.start()
    }

    private fun queueLine(status: JSONObject): String {
        val queue = status.optJSONObject("queue")
        val parts = mutableListOf<String>()
        if (queue != null) {
            for (key in queue.keys()) {
                parts += "$key: ${queue.optInt(key)}"
            }
        }
        val devices = status.optJSONArray("devices")
        val online = if (devices == null) 0 else (0 until devices.length()).count {
            devices.optJSONObject(it)?.optBoolean("online") == true
        }
        return "На связи: $online · очередь: " + (parts.joinToString(", ").ifEmpty { "пусто" })
    }

    private fun row(c: JSONObject): String {
        val id = c.optString("id").take(6)
        val cmd = c.optString("cmd").let { if (it.length > 46) it.take(46) + "…" else it }
        val exit = if (c.isNull("exit_code")) "—" else c.optInt("exit_code").toString()
        val ms = if (c.isNull("duration_ms")) "" else " · ${c.optInt("duration_ms")} мс"
        return "$id · ${c.optString("state")} · exit $exit$ms\n  $cmd"
    }

    /**
     * Proves the whole path with one read-only command: the service is up, the
     * cookie works, the host queues it, the phone runs it through Shizuku, and the
     * result comes back to the host.
     *
     * It goes through the queue on purpose — running `getprop` locally would prove
     * the shell works and say nothing about the bridge, which is the part that
     * breaks silently.
     */
    private fun test() {
        val btn = findViewById<Button>(R.id.btnTest)
        if (!BridgePrefs.enabled(this)) {
            Toast.makeText(this, "Сначала включи мост", Toast.LENGTH_SHORT).show()
            return
        }
        btn.isEnabled = false
        btn.text = "Проверяю…"
        Thread {
            val client = BridgeClient(this)
            val started = System.currentTimeMillis()
            val id = client.enqueue("getprop ro.product.model")
            var line: String
            if (id == null) {
                line = "Сервер не принял команду: нет связи, истёк сеанс или" +
                    " сервер ещё не перезапущен после установки моста."
            } else {
                var row: JSONObject? = null
                val until = System.currentTimeMillis() + 25_000
                while (System.currentTimeMillis() < until) {
                    row = client.command(id)
                    val state = row?.optString("state") ?: ""
                    if (state == "done" || state == "expired" || state == "denied" ||
                        state == "cancelled"
                    ) break
                    Thread.sleep(500)
                }
                line = when {
                    row == null -> "Сервер не отдал результат команды $id."
                    row.optString("state") == "done" -> buildString {
                        append("Мост работает: exit ").append(row.optInt("exit_code"))
                        val out = row.optString("stdout").trim()
                        if (out.isNotEmpty()) append(", «").append(out.take(60)).append("»")
                        val err = row.optString("stderr").trim()
                        if (err.isNotEmpty()) append("\nstderr: ").append(err.take(160))
                    }
                    else -> "Команда в состоянии «" + row.optString("state") + "» — не выполнилась."
                }
            }
            val took = System.currentTimeMillis() - started
            runOnUiThread {
                btn.isEnabled = true
                btn.text = "Проверить связь с сервером"
                log.text = line + "\n(" + took + " мс)"
                refreshLog()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun time(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    companion object {
        fun open(activity: Activity) {
            activity.startActivity(Intent(activity, BridgeActivity::class.java))
        }
    }
}
