package ru.evgen.hermes

/**
 * What the notifications card lists: the sessions with something new, newest first.
 *
 * A "notification from a session" is not a separate server object on this gateway —
 * the `unread` column is never set to true and there is no notifications endpoint.
 * What actually exists is a message count that grew since the session was last on
 * screen (see [ReadMarks]), so the card is built from exactly that. Keeping the
 * selection logic here instead of in the fragment makes it testable: a wrong filter
 * shows an empty card, which reads as "nothing new" rather than as a bug.
 */
object Unread {

    /**
     * Sessions with something new, newest first.
     *
     * Runs are excluded: a session with a turn still going has not answered yet, so
     * calling it a notification would announce an answer that does not exist.
     */
    fun sessions(all: List<Session>): List<Session> =
        all.filter { it.unread && !it.running }.sortedByDescending { it.lastActive }

    /** How many are behind the «ещё N» row. */
    fun hidden(total: Int, shown: Int): Int = (total - shown).coerceAtLeast(0)

    /**
     * What a row says: the preview, or — when the session has none yet — a line that
     * still tells the user which chat is waiting.
     */
    fun line(session: Session): String {
        val preview = session.preview.trim()
        if (preview.isNotEmpty()) return preview
        return if (session.messageCount > 0) "новый ответ" else "новый сеанс"
    }

    /**
     * Relative time the way a notification list reads: minutes, then hours, then days.
     * «сейчас» rather than «0 мин» for the first minute.
     */
    fun whenText(lastActiveMs: Long, now: Long = System.currentTimeMillis()): String {
        if (lastActiveMs <= 0) return ""
        val minutes = (now - lastActiveMs) / 60000
        return when {
            minutes < 1 -> "сейчас"
            minutes < 60 -> "$minutes мин"
            minutes < 24 * 60 -> "${minutes / 60} ч"
            minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)} д"
            else -> java.text.SimpleDateFormat("dd.MM", java.util.Locale.US)
                .format(java.util.Date(lastActiveMs))
        }
    }
}
