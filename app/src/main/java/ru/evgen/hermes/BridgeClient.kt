package ru.evgen.hermes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone side of the phone-bridge queue.
 *
 * Every call rides the app's existing cookie through [ApiClient.send], so the
 * bridge needs no credential of its own — nothing to leak into a build, nothing
 * to provision, and the same login that already works for chat works here.
 *
 * The wire is deliberately tiny: heartbeat in, commands out, results back. All
 * the policy (what may run unattended, what needs a tap) lives on the host, so
 * this class never decides whether a command is allowed — it asks and reports.
 */
class BridgeClient(context: Context) {

    private val app: Context = context.applicationContext
    private val api = ApiClient.get(context)

    data class Command(val id: String, val cmd: String, val timeoutS: Int)

    data class Approval(val id: String, val cmd: String, val note: String?)

    data class Poll(val command: Command?, val approvals: List<Approval>, val stale: Boolean = false)

    /** Registers/refreshes this device and reports what the shell can do. */
    fun heartbeat(shizuku: String): Boolean {
        val body = JSONObject()
            .put("device_id", BridgePrefs.deviceId(app))
            .put("name", android.os.Build.MODEL)
            .put("model", android.os.Build.MODEL)
            .put("android", android.os.Build.VERSION.RELEASE)
            .put("app_version", appVersion())
            .put("shizuku", shizuku)
        return ok(api.send("POST", BASE + "/device", body.toString()))
    }

    /**
     * Long-poll. `wait` is the server's hold window in seconds.
     *
     * The answer carries both halves of the work — a command to run and any
     * write waiting for a human — because one round trip that can act on both
     * keeps the loop simple and the latency low.
     */
    fun poll(wait: Int): Poll {
        val path = BASE + "/poll?device_id=" + BridgePrefs.deviceId(app) + "&wait=" + wait
        val (code, body) = api.send("GET", path)
        if (code !in 200..299 || body == null) return Poll(null, emptyList())
        return parsePoll(body)
    }

    fun result(id: String, exit: Int, stdout: String, stderr: String, durationMs: Long): Boolean {
        val body = JSONObject()
            .put("id", id)
            .put("exit_code", exit)
            .put("stdout", stdout)
            .put("stderr", stderr)
            .put("duration_ms", durationMs)
        return ok(api.send("POST", BASE + "/result", body.toString()))
    }

    fun decide(id: String, allow: Boolean): Boolean {
        val body = JSONObject().put("id", id).put("allow", allow)
        return ok(api.send("POST", BASE + "/decide", body.toString()))
    }

    /** Tell the host this phone stopped accepting work — the kill switch. */
    fun pause(paused: Boolean, note: String?): Boolean {
        val body = JSONObject()
            .put("device_id", BridgePrefs.deviceId(app))
            .put("paused", paused)
            .put("note", note)
        return ok(api.send("POST", BASE + "/pause", body.toString()))
    }

    /** Host-side view: devices, queue counts, recent commands. */
    fun status(): JSONObject? {
        val (code, body) = api.getWithStatus(BASE + "/status")
        if (code !in 200..299 || body == null) return null
        return runCatching { JSONObject(body) }.getOrNull()
    }

    /**
     * Queues a command from the phone itself — the self-check uses this.
     *
     * Deliberately not a second execution path: a command queued here goes
     * through the same classifier, the same queue and the same poll loop as one
     * the agent sends. A "test" that ran the shell directly would prove the shell
     * works and say nothing about the bridge.
     */
    fun enqueue(cmd: String): String? {
        val body = JSONObject()
            .put("cmd", cmd)
            .put("device_id", BridgePrefs.deviceId(app))
        val (code, reply) = api.send("POST", BASE + "/enqueue", body.toString())
        if (code !in 200..299 || reply == null) {
            Diag.log("bridge", "постановка не удалась: HTTP $code")
            return null
        }
        val o = runCatching { JSONObject(reply) }.getOrNull() ?: return null
        if (!o.optBoolean("ok")) {
            Diag.log("bridge", "постановка отклонена: " + o.optString("error"))
            return null
        }
        return o.optString("id").takeIf { it.isNotEmpty() }
    }

    /** One command's state and output, by id. */
    fun command(id: String): JSONObject? {
        val (code, body) = api.getWithStatus(BASE + "/command?id=" + id)
        if (code !in 200..299 || body == null) return null
        return runCatching { JSONObject(body).optJSONObject("command") }.getOrNull()
    }

    private fun ok(reply: Pair<Int, String?>): Boolean {
        val code = reply.first
        if (code in 200..299) return true
        Diag.log("bridge", "запрос отклонён: HTTP $code ${reply.second?.take(160) ?: ""}")
        return false
    }

    private fun appVersion(): String = try {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        info.versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    companion object {
        private const val BASE = "/api/plugins/phone-bridge"

        /**
         * The wire contract with the host, parsed on its own so it can be tested
         * without a phone: a silent parse failure here is the worst kind of bug —
         * the bridge looks connected and no command ever runs.
         *
         * Shapes accepted: `{"command": {...}|null, "approvals": [...]}`, and the
         * older `{"command": {...}}` with no approvals key.
         */
        fun parsePoll(body: String): Poll {
            return try {
                val root = JSONObject(body)
                val cmd = root.optJSONObject("command")?.let {
                    val id = it.optString("id")
                    if (id.isEmpty()) null
                    else Command(id, it.optString("cmd"), it.optInt("timeout_s", 60))
                }
                val list = mutableListOf<Approval>()
                val arr: JSONArray = root.optJSONArray("approvals") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isEmpty()) continue
                    list += Approval(id, o.optString("cmd"), o.optString("note"))
                }
                // A server that never mentions approvals is older than this app:
                // its poll answers `{"command": null}` and nothing else, so a write
                // waiting for a human is invisible and the agent just times out.
                // Silence here cost an hour of hunting a notification that could
                // never arrive, so the absence is reported as a fact.
                Poll(cmd, list, stale = !root.has("approvals"))
            } catch (e: Exception) {
                Poll(null, emptyList())
            }
        }
    }
}
