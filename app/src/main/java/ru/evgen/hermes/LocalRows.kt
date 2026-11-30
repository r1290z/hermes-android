package ru.evgen.hermes

/**
 * Which locally-added rows survive a transcript reload.
 *
 * The transcript is rebuilt from the server's messages on every poll, and a message
 * the user just sent — or a line poured into a running turn — is not in that answer
 * yet. Dropping them made a message typed during a turn vanish until the server
 * stored it: on screen that reads as "the app swallowed it", and only a manual
 * refresh (which reads server rows) brought it back.
 *
 * The rule is text-based because that is the only thing the two sides share: the
 * server stores exactly the string that was submitted, so an echoed message is the
 * same message and must not appear twice. Order is preserved, because these rows
 * belong at the end of the transcript in the order they were typed.
 */
object LocalRows {

    /**
     * @param local texts of the rows added locally, oldest first
     * @param stored texts the freshly loaded transcript already carries
     * @return the texts to keep, in their original order, without duplicates
     */
    fun survivors(local: List<String>, stored: Set<String>): List<String> {
        val seen = stored.toMutableSet()
        return local.filter { it.isNotBlank() && seen.add(it) }
    }
}
