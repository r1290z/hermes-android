package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge's wire contract, checked without a phone.
 *
 * The failure this guards against is silent: a poll the app cannot parse looks
 * exactly like an idle queue — the bridge reports itself connected, the agent
 * queues a command, and nothing ever runs. So every shape the host can send is
 * pinned here, including the empty and malformed ones.
 */
class BridgePollParseTest {

    @Test
    fun `a command is parsed with its timeout`() {
        val poll = BridgeClient.parsePoll(
            """{"command":{"id":"abc123","cmd":"getprop ro.product.model","timeout_s":45},
               "approvals":[]}"""
        )
        assertNotNull(poll.command)
        assertEquals("abc123", poll.command!!.id)
        assertEquals("getprop ro.product.model", poll.command!!.cmd)
        assertEquals(45, poll.command!!.timeoutS)
        assertTrue(poll.approvals.isEmpty())
    }

    @Test
    fun `an idle poll has no command`() {
        val poll = BridgeClient.parsePoll("""{"command":null,"approvals":[]}""")
        assertNull(poll.command)
        assertTrue(poll.approvals.isEmpty())
    }

    @Test
    fun `approvals ride the same answer`() {
        val poll = BridgeClient.parsePoll(
            """{"command":null,"approvals":[
                 {"id":"w1","cmd":"pm install /sdcard/x.apk","note":"pm install — изменяет состояние"},
                 {"id":"w2","cmd":"settings put global adb_enabled 0","note":null}]}"""
        )
        assertNull(poll.command)
        assertEquals(2, poll.approvals.size)
        assertEquals("pm install /sdcard/x.apk", poll.approvals[0].cmd)
        assertEquals("pm install — изменяет состояние", poll.approvals[0].note)
        assertEquals("w2", poll.approvals[1].id)
    }

    @Test
    fun `a command and an approval can arrive together`() {
        val poll = BridgeClient.parsePoll(
            """{"command":{"id":"r1","cmd":"ls /sdcard","timeout_s":60},
                "approvals":[{"id":"w1","cmd":"rm -rf /sdcard/x","note":null}]}"""
        )
        assertEquals("r1", poll.command!!.id)
        assertEquals(1, poll.approvals.size)
    }

    @Test
    fun `an older host without the approvals key still works`() {
        val poll = BridgeClient.parsePoll("""{"command":{"id":"r1","cmd":"ls","timeout_s":60}}""")
        assertEquals("r1", poll.command!!.id)
        assertTrue(poll.approvals.isEmpty())
    }

    @Test
    fun `a host that never mentions approvals is flagged as stale`() {
        // Exactly what a gateway running an old copy of the plugin answers. The
        // command still runs, so nothing looks broken — but a write waiting for a
        // human can never reach the phone, and only this flag says so.
        val old = BridgeClient.parsePoll("""{"command":null}""")
        assertTrue(old.stale)
        val current = BridgeClient.parsePoll("""{"command":null,"approvals":[]}""")
        assertTrue(!current.stale)
        // Garbage is not evidence of an old server: the loop must not cry wolf.
        assertTrue(!BridgeClient.parsePoll("not json").stale)
    }

    @Test
    fun `a missing timeout falls back to the default`() {
        val poll = BridgeClient.parsePoll("""{"command":{"id":"r1","cmd":"ls"}}""")
        assertEquals(60, poll.command!!.timeoutS)
    }

    @Test
    fun `garbage does not throw`() {
        for (body in listOf("", "not json", "[]", "null", "{}", """{"command":"text"}""")) {
            val poll = BridgeClient.parsePoll(body)
            assertNull("for body: $body", poll.command)
            assertTrue(poll.approvals.isEmpty())
        }
    }

    @Test
    fun `an approval without an id is dropped rather than unanswerable`() {
        val poll = BridgeClient.parsePoll(
            """{"command":null,"approvals":[{"cmd":"rm -rf /sdcard"},"junk"]}"""
        )
        assertTrue(poll.approvals.isEmpty())
    }

    @Test
    fun `a command without an id is not runnable and is dropped`() {
        val poll = BridgeClient.parsePoll("""{"command":{"cmd":"ls","timeout_s":60}}""")
        assertNull(poll.command)
    }
}
