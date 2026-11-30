package ru.evgen.hermes

/**
 * Whether this chat has a turn it can stop.
 *
 * The stop chip is painted from local state, and local state is easy to leave behind:
 * a stream this screen started (`streaming`) or the server saying "a turn is running
 * here" (`serverRunning`). The reported bug was exactly that — a turn running in one
 * session, the stop chip showing in the next chat opened, because the streaming flag
 * followed the user across the switch.
 *
 * So ownership is checked, not just the flags: a stream belongs to the session that
 * started it, and a stop button in another session would stop nothing (or worse,
 * interrupt work the user is not looking at).
 */
object TurnOwnership {

    /**
     * @param streamingSession the session whose stream this screen is drawing, or null
     * @param currentSession the session on screen, or null for an unsaved new chat
     * @param serverRunning the server reports a turn running in [currentSession]
     */
    fun active(
        streamingSession: String?,
        currentSession: String?,
        serverRunning: Boolean
    ): Boolean {
        val streamingHere = streamingSession != null && streamingSession == currentSession
        return streamingHere || (serverRunning && currentSession != null)
    }

    /**
     * Whether a send should be routed into the running turn instead of starting a new
     * one.
     *
     * False for a chat with no session ever: steer and queue are session-scoped RPCs,
     * so asking there gives two answers that both do nothing. That was a real bug —
     * after a turn in one chat, «Новый сеанс» would not send anything at all.
     */
    fun canRoute(currentSession: String?, streaming: Boolean, serverRunning: Boolean): Boolean =
        currentSession != null && (streaming || serverRunning)
}
