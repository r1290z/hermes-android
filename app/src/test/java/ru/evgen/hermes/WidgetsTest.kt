package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tile numbers are parsed from live endpoint shapes (captured 28.11.2026). A wrong
 * key would show «—» on a tile, which reads as "nothing to report" rather than a bug —
 * so the shapes are pinned here.
 */
class WidgetsTest {

    @Test
    fun `host stats read cpu memory disk and uptime`() {
        val raw = """{"hostname":"hermesagent","cpu_count":8,"cpu_percent":35.9,
            "hermes_version":"0.23.3","uptime_seconds":548857,
            "memory":{"total":8522825728,"available":6662106112,"used":1860719616,"percent":21.8},
            "disk":{"total":35749773312,"used":22823448576,"free":11137884160,"percent":67.2}}"""
        val h = Widgets.host(raw)
        assertTrue(h.known)
        assertEquals("hermesagent", h.hostname)
        assertEquals(35.9, h.cpuPercent, 0.01)
        assertEquals(21.8, h.ramPercent, 0.01)
        assertEquals(67.2, h.diskPercent, 0.01)
        assertEquals(548857L, h.uptimeSeconds)
        assertEquals("0.23.3", h.hermesVersion)
    }

    @Test
    fun `a host answer without memory or disk is not treated as known`() {
        val h = Widgets.host("""{"hostname":"x"}""")
        assertFalse(h.known)
        assertEquals("—", Widgets.percent(h.ramPercent))
    }

    @Test
    fun `gateway state counts connected platforms`() {
        val raw = """{"version":"0.23.3","gateway_running":true,"gateway_state":"running",
            "can_update_hermes":true,
            "gateway_platforms":{
                "telegram":{"state":"connected","needs_attention":false},
                "api_server":{"state":"connected"},
                "discord":{"state":"disconnected"}}}"""
        val g = Widgets.gateway(raw)
        assertEquals("running", g.state)
        assertEquals("0.23.3", g.version)
        assertTrue(g.canUpdate)
        assertEquals(3, g.platforms.size)
        assertEquals(2, g.connected)
        // Sorted, so the tile's subtitle is stable between refreshes.
        assertEquals(listOf("api_server", "discord", "telegram"), g.platforms.map { it.first })
    }

    @Test
    fun `today usage takes the last day in the report`() {
        val raw = """{"daily":[
            {"day":"2026-11-27","input_tokens":315767,"output_tokens":88897,
             "cache_read_tokens":18734080,"api_calls":157,"sessions":1},
            {"day":"2026-11-28","input_tokens":5072838,"output_tokens":456023,
             "cache_read_tokens":90871680,"api_calls":825,"sessions":8}]}"""
        val today = Widgets.todayUsage(raw)
        assertEquals("2026-11-28", today.day)
        assertEquals(5072838L, today.inputTokens)
        assertEquals(825, today.apiCalls)
    }

    @Test
    fun `summing the report adds every day`() {
        val raw = """{"daily":[
            {"day":"a","input_tokens":100,"output_tokens":10,"cache_read_tokens":5,"api_calls":2,"sessions":1},
            {"day":"b","input_tokens":200,"output_tokens":20,"cache_read_tokens":7,"api_calls":3,"sessions":2}]}"""
        val sum = Widgets.sumUsage(raw)
        assertEquals(300L, sum.inputTokens)
        assertEquals(30L, sum.outputTokens)
        assertEquals(12L, sum.cacheTokens)
        assertEquals(5, sum.apiCalls)
        assertEquals(3, sum.sessions)
    }

    @Test
    fun `an empty report yields zeros rather than throwing`() {
        assertEquals(0L, Widgets.todayUsage("""{"daily":[]}""").inputTokens)
        assertEquals(0, Widgets.sumUsage(null).apiCalls)
    }

    @Test
    fun `kanban counts statuses and reports the oldest ready age`() {
        val raw = """{"by_status":{"done":106,"running":2,"ready":1},
            "by_assignee":{"coder":{"done":59}},"oldest_ready_age_seconds":420,"now":1795891118}"""
        val k = Widgets.kanban(raw)
        assertEquals(3, k.count("running", "ready"))
        assertEquals(106, k.count("done"))
        assertEquals(109, k.total)
        assertEquals(420L, k.oldestReadySeconds)
    }

    @Test
    fun `a null oldest ready age is minus one, not zero`() {
        val k = Widgets.kanban("""{"by_status":{"done":1},"oldest_ready_age_seconds":null}""")
        assertEquals(-1L, k.oldestReadySeconds)
    }

    @Test
    fun `percent and uptime read like a person wrote them`() {
        assertEquals("23%", Widgets.percent(23.9))
        assertEquals("—", Widgets.percent(-1.0))
        assertEquals("6д 8ч", Widgets.uptime(548857))
        assertEquals("5ч", Widgets.uptime(5 * 3600L))
        assertEquals("—", Widgets.uptime(0))
    }

    @Test
    fun `broken json never throws`() {
        assertFalse(Widgets.host("<html>").known)
        assertEquals("", Widgets.gateway("nope").state)
        assertEquals(0, Widgets.kanban("{}").total)
        assertEquals(0L, Widgets.todayUsage("").inputTokens)
    }

    @Test
    fun `balance reads the plugin answer`() {
        val raw = """{"ok":true,"provider":"plusvibe","balance":285.28,
            "currency":"RUB","fetched_at":1795891961,"cached":false}"""
        val b = Widgets.balance(raw)
        assertTrue(b.ok)
        assertEquals(285.28, b.amount, 0.001)
        assertEquals("RUB", b.currency)
        assertEquals(1795891961L, b.fetchedAt)
        assertEquals("285,28 ₽", Widgets.money(b.amount, b.currency))
    }

    @Test
    fun `a failed balance carries its reason instead of a zero`() {
        val b = Widgets.balance("""{"ok":false,"error":"не настроен ключ PLUSVIBE_API_KEY"}""")
        assertFalse(b.ok)
        assertEquals(0.0, b.amount, 0.001)
        assertTrue(b.error.startsWith("не настроен"))
    }

    @Test
    fun `balance of a non-ruble currency keeps its own symbol`() {
        assertEquals("12,50 USD", Widgets.money(12.5, "USD"))
        assertEquals("7,00 ₽", Widgets.money(7.0, "RUR"))
    }

    @Test
    fun `a missing balance answer is an error, not a zero balance`() {
        val b = Widgets.balance(null)
        assertFalse(b.ok)
        assertTrue(b.error.isNotEmpty())
    }
}
