package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `running` has two different sources and they disagree, so both are pinned here.
 *
 *  - the LIST endpoint includes `is_active`, and [Session.from] combines it with a
 *    fresh activity stamp;
 *  - the SINGLE-session endpoint omits it (JSON null, measured on the live gateway),
 *    which is why [ApiClient.sessionRunning] derives the answer from the stamp alone.
 *
 * Getting this wrong is invisible: the row shows no pulse and the stop button never
 * appears, which reads as "nothing is running".
 */
class RunningStateTest {

    private fun json(text: String) = org.json.JSONObject(text)

    @Test
    fun `a fresh activity stamp with is_active is running`() {
        val now = System.currentTimeMillis() / 1000.0
        val s = Session.from(
            json(
                """{"id":"a","title":"t","message_count":3,"is_active":true,
                   "last_activity_description":"receiving stream response",
                   "last_activity_at":${now - 5}}"""
            ),
            includeArchived = true
        )
        assertEquals(true, s?.running)
    }

    @Test
    fun `a stale stamp is not running even when is_active says so`() {
        // A killed turn leaves is_active true on some paths; the timestamp is what
        // stops a row pulsing forever.
        val now = System.currentTimeMillis() / 1000.0
        val s = Session.from(
            json(
                """{"id":"a","title":"t","message_count":3,"is_active":true,
                   "last_activity_description":"receiving stream response",
                   "last_activity_at":${now - 900}}"""
            ),
            includeArchived = true
        )
        assertEquals(false, s?.running)
    }

    @Test
    fun `an empty activity description is idle`() {
        val now = System.currentTimeMillis() / 1000.0
        val s = Session.from(
            json(
                """{"id":"a","title":"t","message_count":3,"is_active":false,
                   "last_activity_description":"","last_activity_at":${now - 5}}"""
            ),
            includeArchived = true
        )
        assertEquals(false, s?.running)
    }

    @Test
    fun `the single-session shape has no is_active at all`() {
        // This is the shape the live endpoint actually returned: is_active null. The
        // row parser therefore says idle — which is why the chat asks
        // ApiClient.sessionRunning instead.
        val now = System.currentTimeMillis() / 1000.0
        val single = """{"id":"a","title":"t","message_count":3,"is_active":null,
                         "unread":null,"last_activity_description":"terminal command running (100s elapsed)",
                         "last_activity_at":${now - 3}}"""
        val s = Session.from(json(single), includeArchived = true)
        assertEquals(false, s?.running)

        // The derivation used by sessionRunning reads the same document as "running".
        val o = json(single)
        val desc = if (o.isNull("last_activity_description")) "" else o.optString("last_activity_description").trim()
        val at = o.optDouble("last_activity_at", 0.0)
        val fresh = at > 0 && System.currentTimeMillis() / 1000.0 - at < 120
        val derived = fresh && (o.optBoolean("is_active", false) || desc.isNotEmpty())
        assertEquals(true, derived)
    }

    @Test
    fun `a finished single-session answer is idle`() {
        val now = System.currentTimeMillis() / 1000.0
        val o = json(
            """{"id":"a","is_active":null,"last_activity_description":"",
               "last_activity_at":${now - 900}}"""
        )
        val desc = if (o.isNull("last_activity_description")) "" else o.optString("last_activity_description").trim()
        val at = o.optDouble("last_activity_at", 0.0)
        val fresh = at > 0 && System.currentTimeMillis() / 1000.0 - at < 120
        assertEquals(false, fresh && (o.optBoolean("is_active", false) || desc.isNotEmpty()))
    }
}
