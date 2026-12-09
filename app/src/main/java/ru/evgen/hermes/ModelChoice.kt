package ru.evgen.hermes

/**
 * What the model picker is choosing between, and what it has chosen so far.
 *
 * Separate from the dialog on purpose: the dialog was a list of checkboxes whose
 * taps never reached the list — a `CheckBox` in a `ListView` row swallows the
 * touch, so the tick moved and nothing else did, and with no positive button
 * there was no second way to say "this one". The rule that was missing is here,
 * and it is testable without an Activity: [pending] is what the ticks show,
 * [canApply] is whether «Применить» does anything.
 */
class ModelChoice(providers: List<ApiClient.ModelProvider>, current: String?) {

    /** One line of the picker: a provider heading, or a model under it. */
    class Row(val isHeader: Boolean, val text: String, val slug: String, val provider: String)

    /** The provider name as a heading, and its models sorted — providers arrive
     *  unsorted and a 500-slug routerai list is unusable in arrival order. */
    private val allRows: List<Row> = buildList {
        for (p in providers) {
            if (!p.authenticated) continue
            add(Row(true, "${p.name} (${p.models.size})", "", p.slug))
            for (m in p.models.sorted()) add(Row(false, m, m, p.slug))
        }
    }

    /** What the list is showing right now; [allRows] until a search narrows it. */
    var shown: List<Row> = allRows
        private set

    /** The model the session is on. Applying it again is a no-op, not an error. */
    var current: String? = current
        private set

    /** The model the ticks are on. Starts at [current], moves on every tap. */
    var pending: String? = current
        private set

    fun isEmpty(): Boolean = allRows.isEmpty()

    /**
     * Narrows the list to the providers that have a model matching [query].
     *
     * The whole group is kept, heading and siblings alike: searching «sonnet»
     * and getting one row with no idea which provider it belongs to is worse than
     * getting the short list of models it was picked from.
     */
    fun filter(query: String) {
        val q = query.trim().lowercase()
        shown = if (q.isEmpty()) allRows else {
            val providersOf = allRows
                .filter { !it.isHeader && it.text.lowercase().contains(q) }
                .map { it.provider }
                .toSet()
            allRows.filter { it.provider in providersOf }
        }
    }

    /** Marks the model at [position] as the pending choice. False for a heading. */
    fun select(position: Int): Boolean {
        val row = shown.getOrNull(position) ?: return false
        if (row.isHeader) return false
        pending = row.slug
        return true
    }

    /** True when the ticked model is not the one already in force. */
    fun canApply(): Boolean = pending != null && pending != current

    /** The slug to send, once the user has pressed «Применить». */
    fun take(): String? = pending?.takeIf { canApply() }

    /** Called after the gateway confirms the switch. */
    fun committed(slug: String) {
        current = slug
        pending = slug
    }
}
