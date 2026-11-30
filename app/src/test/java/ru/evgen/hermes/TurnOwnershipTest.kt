package ru.evgen.hermes

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stop chip belongs to the session that owns the turn.
 *
 * The bug this pins: a turn running in session A, the user opens session B, and the
 * header of B offers «Стоп» — the streaming flag had followed them across the switch.
 */
class TurnOwnershipTest {

    @Test
    fun `a stream in this very session is stoppable`() {
        assertTrue(TurnOwnership.active("A", "A", serverRunning = false))
    }

    @Test
    fun `a stream left behind in another session is not`() {
        assertFalse(TurnOwnership.active("A", "B", serverRunning = false))
    }

    @Test
    fun `the server saying a turn runs here is stoppable`() {
        // Started from the computer: nothing streams locally, but the turn is real.
        assertTrue(TurnOwnership.active(null, "A", serverRunning = true))
    }

    @Test
    fun `an idle chat shows nothing`() {
        assertFalse(TurnOwnership.active(null, "A", serverRunning = false))
    }

    @Test
    fun `an unsaved new chat has nothing to stop`() {
        // No id yet means no server-side turn; a stray flag must not paint a button.
        assertFalse(TurnOwnership.active(null, null, serverRunning = false))
        assertFalse(TurnOwnership.active(null, null, serverRunning = true))
    }

    @Test
    fun `switching away from a streaming session hides the chip`() {
        // Same streaming session id, different chat on screen: the case that broke.
        assertFalse(TurnOwnership.active("A", "B", serverRunning = false))
        assertTrue(TurnOwnership.active("A", "A", serverRunning = false))
    }

    @Test
    fun `a new chat never routes into a turn`() {
        // The reported bug: after a turn in another chat, «Новый сеанс» would not send
        // anything, because the composer asked "куда отправить?" — and both answers
        // are session-scoped RPCs with no session to scope to.
        assertFalse(TurnOwnership.canRoute(null, streaming = false, serverRunning = false))
        assertFalse(TurnOwnership.canRoute(null, streaming = false, serverRunning = true))
        assertFalse(TurnOwnership.canRoute(null, streaming = true, serverRunning = true))
    }

    @Test
    fun `a chat with a session routes while a turn runs`() {
        assertTrue(TurnOwnership.canRoute("A", streaming = true, serverRunning = false))
        assertTrue(TurnOwnership.canRoute("A", streaming = false, serverRunning = true))
        assertFalse(TurnOwnership.canRoute("A", streaming = false, serverRunning = false))
    }
}
