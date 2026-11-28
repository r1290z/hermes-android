package ru.evgen.hermes

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rows for the «Возможности» screen, and the JSON-to-row mapping.
 *
 * Kept out of the activity so the mapping can be unit-tested: the gateway answers
 * these endpoints with several shapes (a bare array, `{plugins:[…]}`, `{entries:[…]}`,
 * `{results:[…]}`), and getting one of them wrong shows an empty screen rather than
 * an error — the worst kind of bug to find on a phone.
 */
object Capabilities {

    /** An installed agent plugin, from `/api/dashboard/plugins/hub`. */
    data class Plugin(
        val name: String,
        val version: String,
        val description: String,
        val status: String,
        val source: String,
        val canRemove: Boolean,
        val canUpdate: Boolean,
        val hidden: Boolean
    ) {
        val enabled: Boolean get() = status == "enabled"
    }

    /** A skill, either installed (`/api/skills`) or offered by the hub. */
    data class Skill(
        val name: String,
        val description: String,
        val category: String,
        val enabled: Boolean,
        val locked: Boolean,
        val installed: Boolean,
        val identifier: String,
        val source: String
    )

    /** One catalog entry, from `/api/dashboard/plugins/catalog`. */
    data class CatalogItem(
        val name: String,
        val title: String,
        val description: String,
        val category: String,
        val repo: String,
        val version: String,
        val installed: Boolean,
        val tier: String
    )

    // ── Parsing ──────────────────────────────────────────────────────────────

    /**
     * The hub answer is `{plugins: [...]}`; a plain array is accepted too because the
     * dashboard's own client handles both and the shape has moved before.
     */
    fun plugins(raw: String?): List<Plugin> = entries(raw, "plugins").mapNotNull { o ->
        val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Plugin(
            name = name,
            version = o.optString("version"),
            description = o.optString("description"),
            status = o.optString("runtime_status").ifEmpty { "unknown" },
            source = o.optString("source"),
            canRemove = o.optBoolean("can_remove"),
            // The hub exposes `can_update_git`; `can_update` shows up in other builds.
            canUpdate = o.optBoolean("can_update") || o.optBoolean("can_update_git"),
            hidden = o.optBoolean("user_hidden")
        )
    }

    /** `/api/skills` is a bare array. */
    fun skills(raw: String?): List<Skill> = entries(raw, "skills").mapNotNull { o ->
        val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Skill(
            name = name,
            description = o.optString("description"),
            category = o.optString("category"),
            enabled = o.optBoolean("enabled", true),
            locked = o.optBoolean("locked"),
            installed = true,
            identifier = name,
            source = o.optString("provenance")
        )
    }

    /** Hub rows: `{skills:[…]}` or `{results:[…]}` (search), with an `installed` flag. */
    fun hubSkills(raw: String?): List<Skill> =
        (entries(raw, "skills") + entries(raw, "results")).mapNotNull { o ->
            val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Skill(
                name = name,
                description = o.optString("description"),
                category = o.optString("category"),
                enabled = false,
                locked = false,
                installed = o.optBoolean("installed"),
                identifier = o.optString("identifier").ifEmpty { name },
                source = o.optString("source")
            )
        }

    /** The catalog is `{entries:[…]}` and every field is optional in practice. */
    fun catalog(raw: String?): List<CatalogItem> = entries(raw, "entries").mapNotNull { o ->
        val name = o.optString("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        CatalogItem(
            name = name,
            title = o.optString("title").ifEmpty { name },
            description = o.optString("description"),
            category = o.optString("category"),
            repo = o.optString("repo"),
            version = o.optString("version"),
            installed = o.optBoolean("installed"),
            tier = o.optString("tier")
        )
    }

    private fun entries(raw: String?, key: String): List<JSONObject> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull()
        val array: JSONArray? = when {
            root != null -> root.optJSONArray(key) ?: root.optJSONArray("entries")
            else -> runCatching { JSONArray(raw) }.getOrNull()
        }
        if (array == null) return emptyList()
        val out = ArrayList<JSONObject>(array.length())
        for (i in 0 until array.length()) array.optJSONObject(i)?.let(out::add)
        return out
    }

    // ── Filtering ────────────────────────────────────────────────────────────

    /** Case-insensitive match on name and description; blank means "everything". */
    fun <T> filter(rows: List<T>, query: String, text: (T) -> String): List<T> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return rows
        return rows.filter { text(it).lowercase().contains(q) }
    }
}
