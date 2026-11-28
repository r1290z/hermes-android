package ru.evgen.hermes

import org.json.JSONObject

/**
 * The numbers behind the widgets page, and their parsing.
 *
 * Every value here comes from an endpoint the desktop dashboard itself uses, so the
 * page cannot drift from what the server actually reports:
 *
 *  - `/api/system/stats` — CPU, memory, disk of the host that runs the agent;
 *  - `/api/status` — gateway state, Hermes version, per-platform connection state;
 *  - `/api/analytics/usage?days=N` — tokens and call counts per day;
 *  - `/api/plugins/kanban/stats` — board counters.
 *
 * Parsing lives here, not in the fragment, so the shapes are unit-tested: a wrong key
 * shows an empty tile, which looks like "nothing to report" instead of a bug.
 */
object Widgets {

    /** Host health, as percentages 0..100 and bytes. */
    data class Host(
        val hostname: String = "",
        val cpuPercent: Double = -1.0,
        val ramPercent: Double = -1.0,
        val diskPercent: Double = -1.0,
        val uptimeSeconds: Long = 0,
        val hermesVersion: String = ""
    ) {
        val known: Boolean get() = ramPercent >= 0 || diskPercent >= 0
    }

    /** Gateway state and the platforms it is connected to. */
    data class Gateway(
        val state: String = "",
        val version: String = "",
        val canUpdate: Boolean = false,
        val platforms: List<Pair<String, String>> = emptyList()
    ) {
        val connected: Int get() = platforms.count { it.second == "connected" }
    }

    /** One day of usage, priced by [Prices] at the call site. */
    data class Usage(
        val day: String = "",
        val inputTokens: Long = 0,
        val outputTokens: Long = 0,
        val cacheTokens: Long = 0,
        val apiCalls: Int = 0,
        val sessions: Int = 0
    )

    /**
     * Provider balance, from the host's `hermes-balance` plugin.
     *
     * The key that reads it can spend money, so it stays on the host and the phone asks
     * the plugin. `ok = false` means the plugin answered but could not read the balance
     * (no key, provider down) — that is shown as a reason, not as zero rubles.
     */
    data class Balance(
        val ok: Boolean = false,
        val amount: Double = 0.0,
        val currency: String = "RUB",
        val fetchedAt: Long = 0,
        val error: String = "",
        val cached: Boolean = false
    )

    /** Board counters. The endpoint reports only statuses that have rows. */
    data class Kanban(
        val byStatus: Map<String, Int> = emptyMap(),
        val oldestReadySeconds: Long = -1
    ) {
        fun count(vararg names: String): Int = names.sumOf { byStatus[it] ?: 0 }
        val total: Int get() = byStatus.values.sum()
    }

    // ── Parsing ──────────────────────────────────────────────────────────────

    fun host(raw: String?): Host {
        val o = obj(raw) ?: return Host()
        val mem = o.optJSONObject("memory")
        val disk = o.optJSONObject("disk")
        return Host(
            hostname = o.optString("hostname"),
            cpuPercent = o.optDouble("cpu_percent", -1.0),
            ramPercent = mem?.optDouble("percent", -1.0) ?: -1.0,
            diskPercent = disk?.optDouble("percent", -1.0) ?: -1.0,
            uptimeSeconds = o.optLong("uptime_seconds", 0L),
            hermesVersion = o.optString("hermes_version")
        )
    }

    fun gateway(raw: String?): Gateway {
        val o = obj(raw) ?: return Gateway()
        val platforms = ArrayList<Pair<String, String>>()
        val map = o.optJSONObject("gateway_platforms")
        if (map != null) {
            for (key in map.keys()) {
                val row = map.optJSONObject(key) ?: continue
                platforms.add(key to row.optString("state"))
            }
        }
        platforms.sortBy { it.first }
        return Gateway(
            state = o.optString("gateway_state"),
            version = o.optString("version"),
            canUpdate = o.optBoolean("can_update_hermes"),
            platforms = platforms
        )
    }

    /** The last row of `daily` — that is today (or the most recent day with data). */
    fun todayUsage(raw: String?): Usage {
        val o = obj(raw) ?: return Usage()
        val daily = o.optJSONArray("daily") ?: return Usage()
        val row = daily.optJSONObject(daily.length() - 1) ?: return Usage()
        return Usage(
            day = row.optString("day"),
            inputTokens = row.optLong("input_tokens"),
            outputTokens = row.optLong("output_tokens"),
            cacheTokens = row.optLong("cache_read_tokens"),
            apiCalls = row.optInt("api_calls"),
            sessions = row.optInt("sessions")
        )
    }

    /** Sum of every day in the report, for the period the caller asked for. */
    fun sumUsage(raw: String?): Usage {
        val o = obj(raw) ?: return Usage()
        val daily = o.optJSONArray("daily") ?: return Usage()
        var out = Usage()
        for (i in 0 until daily.length()) {
            val row = daily.optJSONObject(i) ?: continue
            out = out.copy(
                inputTokens = out.inputTokens + row.optLong("input_tokens"),
                outputTokens = out.outputTokens + row.optLong("output_tokens"),
                cacheTokens = out.cacheTokens + row.optLong("cache_read_tokens"),
                apiCalls = out.apiCalls + row.optInt("api_calls"),
                sessions = out.sessions + row.optInt("sessions")
            )
        }
        return out
    }

    fun kanban(raw: String?): Kanban {
        val o = obj(raw) ?: return Kanban()
        val byStatus = LinkedHashMap<String, Int>()
        val map = o.optJSONObject("by_status")
        if (map != null) {
            for (key in map.keys()) byStatus[key] = map.optInt(key)
        }
        val oldest = if (o.isNull("oldest_ready_age_seconds")) -1L
        else o.optLong("oldest_ready_age_seconds", -1L)
        return Kanban(byStatus, oldest)
    }

    fun balance(raw: String?): Balance {
        val o = obj(raw) ?: return Balance(error = "нет ответа")
        return Balance(
            ok = o.optBoolean("ok"),
            amount = o.optDouble("balance", 0.0),
            currency = o.optString("currency").ifEmpty { "RUB" },
            fetchedAt = o.optLong("fetched_at", 0L),
            error = o.optString("error"),
            cached = o.optBoolean("cached")
        )
    }

    private fun obj(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    // ── Shaping ──────────────────────────────────────────────────────────────

    /** «4д 6ч», or «—» when the host did not report uptime. */
    fun uptime(seconds: Long): String {
        if (seconds <= 0) return "—"
        val days = seconds / 86400
        val hours = (seconds % 86400) / 3600
        return if (days > 0) "${days}д ${hours}ч" else "${hours}ч"
    }

    /** Percent as a whole number, or «—» when unknown. */
    fun percent(value: Double): String =
        if (value < 0) "—" else value.toInt().toString() + "%"

    /**
     * Money with kopecks: «285,28 ₽».
     *
     * Unlike [Prices.money], which drops the cents above a hundred because a bill of
     * «285 ₽» reads fine, a balance is a number the user watches against a top-up — the
     * kopecks are the interesting part.
     */
    fun money(value: Double, currency: String = "RUB"): String {
        val sign = if (currency.equals("RUB", true) || currency.equals("RUR", true)) "₽" else currency
        val text = String.format(java.util.Locale.US, "%.2f", value).replace('.', ',')
        return "$text $sign"
    }

    /** «18.3M» — token counts do not fit in a tile. */
    fun tokens(value: Long): String = when {
        value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(java.util.Locale.US, "%.0fK", value / 1_000.0)
        else -> value.toString()
    }
}
