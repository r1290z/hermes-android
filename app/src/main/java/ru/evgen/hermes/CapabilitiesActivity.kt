package ru.evgen.hermes

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * «Возможности» — the desktop's capabilities page, on the phone.
 *
 * Two tabs, both backed by plain REST endpoints the dashboard itself uses (verified
 * against a live gateway, not guessed):
 *
 *  - plugins: `/api/dashboard/plugins/hub` (110 installed), plus the catalog
 *    `/api/dashboard/plugins/catalog` — 2692 entries in ONE 9.5 MB JSON with no
 *    server-side search and no gzip. That is why the catalog is a deliberate,
 *    explicitly-sized download cached to disk rather than something the tab loads.
 *  - skills: `/api/skills` (216 installed) and the hub's own server-side search,
 *    which is small and fast, so it is queried as the user types.
 *
 * Nothing here is a WebView: the whole point of the native app is that the phone does
 * not have to render a desktop SPA.
 */
class CapabilitiesActivity : Activity() {

    private lateinit var api: ApiClient
    private lateinit var tabs: LinearLayout
    private lateinit var search: EditText
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var btnCatalog: TextView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private enum class Tab { PLUGINS, SKILLS }

    private var tab = Tab.PLUGINS
    private var query = ""
    private var plugins: List<Capabilities.Plugin> = emptyList()
    private var skills: List<Capabilities.Skill> = emptyList()
    private var hubSkills: List<Capabilities.Skill> = emptyList()
    private var catalog: List<Capabilities.CatalogItem> = emptyList()
    /** Showing the downloaded catalog instead of what is installed. */
    private var catalogMode = false
    private var busy = false
    private var hubSearchJob: Job? = null
    private var hubSearchedFor = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Palette before any view: colours resolve at inflation, so a theme set
        // afterwards changes nothing.
        Theme.apply(this)
        api = ApiClient.get(this)
        if (!api.isLoggedIn()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_capabilities)
        tabs = findViewById(R.id.tabs)
        search = findViewById(R.id.search)
        status = findViewById(R.id.status)
        list = findViewById(R.id.list)
        scroll = findViewById(R.id.scroll)
        btnCatalog = findViewById(R.id.btnCatalog)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnRefresh).setOnClickListener { reload() }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                render()
                // The hub's search is server-side and cheap; asking it as the user
                // types is what makes 2692 remote entries findable at all.
                if (tab == Tab.SKILLS) searchHubSoon()
            }
        })

        btnCatalog.setOnClickListener { onCatalogTap() }
        renderTabs()
        reload()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ── Tabs ─────────────────────────────────────────────────────────────────

    private fun renderTabs() {
        tabs.removeAllViews()
        for ((value, label) in listOf(
            Tab.PLUGINS to "Плагины" + count(plugins.size),
            Tab.SKILLS to "Скиллы" + count(skills.size)
        )) {
            val chip = TextView(this)
            chip.text = label
            Theme.label(chip)
            chip.textSize = 14f
            chip.setPadding(dp(14), dp(8), dp(14), dp(8))
            val active = value == tab
            chip.setTextColor(Theme.color(this@CapabilitiesActivity, if (active) R.attr.appBg else R.attr.textPrimary))
            chip.background = if (active) {
                Theme.drawable(this, R.attr.accentColor)
            } else {
                Theme.drawable(this, R.attr.cardBg)
            }
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            params.marginEnd = dp(8)
            chip.layoutParams = params
            chip.setOnClickListener {
                if (tab == value && !catalogMode) return@setOnClickListener
                tab = value
                catalogMode = false
                query = ""
                search.setText("")
                renderTabs()
                render()
            }
            tabs.addView(chip)
        }
    }

    private fun count(n: Int): String = if (n == 0) "" else " · $n"

    // ── Loading ──────────────────────────────────────────────────────────────

    private fun reload() {
        if (busy) return
        busy = true
        catalogMode = false
        showStatus("Загружаю…")
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val p = api.getWithStatus("/api/dashboard/plugins/hub").let { (code, body) ->
                    if (code !in 200..299) null else Capabilities.plugins(body)
                }
                val s = api.getWithStatus("/api/skills").let { (code, body) ->
                    if (code !in 200..299) null else Capabilities.skills(body)
                }
                p to s
            }
            busy = false
            val (p, s) = loaded
            if (p == null && s == null) {
                showStatus("Не удалось загрузить. Проверьте связь с сервером.")
                return@launch
            }
            plugins = p ?: plugins
            skills = s ?: skills
            renderTabs()
            render()
        }
    }

    /**
     * Server-side hub search, debounced.
     *
     * Debounced because each keystroke would otherwise be its own HTTP round trip on a
     * mobile connection; 400 ms is short enough to feel live.
     */
    private fun searchHubSoon() {
        val q = query.trim()
        if (q.length < 2) {
            hubSkills = emptyList()
            hubSearchedFor = ""
            render()
            return
        }
        if (q == hubSearchedFor) return
        hubSearchJob?.cancel()
        hubSearchJob = scope.launch {
            delay(400)
            val found = withContext(Dispatchers.IO) {
                val (code, body) = api.getWithStatus("/api/skills/hub/search?q=" + enc(q) + "&limit=30")
                if (code in 200..299) Capabilities.hubSkills(body) else emptyList()
            }
            hubSearchedFor = q
            hubSkills = found.filter { h -> skills.none { it.name.equals(h.name, true) } }
            render()
        }
    }

    // ── Rendering ────────────────────────────────────────────────────────────

    private fun render() {
        list.removeAllViews()
        when {
            catalogMode -> renderCatalog()
            tab == Tab.PLUGINS -> renderPlugins()
            else -> renderSkills()
        }
        renderCatalogButton()
    }

    private fun renderPlugins() {
        val rows = Capabilities.filter(plugins, query) { it.name + " " + it.description }
        if (rows.isEmpty()) {
            showStatus(if (query.isBlank()) "Список пуст" else "Ничего не нашлось")
            return
        }
        val on = rows.count { it.enabled }
        showStatus("Установлено ${rows.size} · включено $on")
        for (p in rows) {
            val badge = buildString {
                append(p.status)
                if (p.version.isNotEmpty()) append(" · ").append(p.version)
                if (p.canUpdate) append(" · есть обновление")
            }
            addRow(p.name, badge, p.description) { pluginSheet(p) }
        }
    }

    private fun renderSkills() {
        val mine = Capabilities.filter(skills, query) { it.name + " " + it.description + " " + it.category }
        val off = if (query.length >= 2) hubSkills else emptyList()
        if (mine.isEmpty() && off.isEmpty()) {
            showStatus(
                if (query.isBlank()) "Список пуст"
                else if (query.length < 2) "Введите хотя бы два символа"
                else "Ничего не нашлось"
            )
            return
        }
        val on = mine.count { it.enabled }
        showStatus("Установлено ${mine.size} · включено $on" + if (off.isNotEmpty()) " · в хабе ${off.size}" else "")
        for (s in mine) {
            addRow(s.name, (if (s.enabled) "вкл" else "выкл") + if (s.locked) " · закреплён" else "", s.description) {
                skillSheet(s)
            }
        }
        if (off.isNotEmpty()) {
            val header = TextView(this)
            header.text = "В хабе"
            header.setTextColor(Theme.color(this@CapabilitiesActivity, R.attr.textSecondary))
            header.textSize = 13f
            header.setPadding(0, dp(12), 0, dp(6))
            list.addView(header)
            for (s in off) {
                addRow(s.name, "не установлен", s.description) { installSkill(s) }
            }
        }
    }

    private fun renderCatalog() {
        if (catalog.isEmpty()) {
            showStatus("Каталог не загружен")
            return
        }
        val rows = Capabilities.filter(catalog, query) { it.name + " " + it.title + " " + it.description }
        if (rows.isEmpty()) {
            showStatus("В каталоге ничего не нашлось")
            return
        }
        showStatus("В каталоге ${catalog.size} · найдено ${rows.size}")
        // A phone cannot usefully scroll 2692 cards; the search field is the way in.
        for (c in rows.take(80)) {
            val badge = buildString {
                if (c.installed) append("установлен")
                if (c.category.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(c.category)
                }
            }
            addRow(c.title, badge, c.description) { installFromCatalog(c) }
        }
        if (rows.size > 80) {
            val more = TextView(this)
            more.text = "Показаны первые 80 из ${rows.size} — уточните запрос"
            more.setTextColor(Theme.color(this@CapabilitiesActivity, R.attr.textSecondary))
            more.textSize = 12f
            more.setPadding(0, dp(8), 0, dp(8))
            list.addView(more)
        }
    }

    private fun renderCatalogButton() {
        btnCatalog.text = when {
            catalogMode -> "← К установленным"
            catalog.isEmpty() -> "Каталог плагинов · скачать (9,5 МБ)"
            else -> "Каталог плагинов · ${catalog.size} записей"
        }
    }

    private fun addRow(title: String, badge: String, description: String, onClick: () -> Unit) {
        val view = LayoutInflater.from(this).inflate(R.layout.item_capability, list, false)
        view.findViewById<TextView>(R.id.name).text = title
        val badgeView = view.findViewById<TextView>(R.id.badge)
        badgeView.text = badge
        badgeView.visibility = if (badge.isBlank()) View.GONE else View.VISIBLE
        val desc = view.findViewById<TextView>(R.id.description)
        desc.text = description
        desc.visibility = if (description.isBlank()) View.GONE else View.VISIBLE
        view.setOnClickListener { onClick() }
        list.addView(view)
    }

    // ── Plugin actions ───────────────────────────────────────────────────────

    /**
     * One plugin, as a sheet.
     *
     * The dialog version put the description, the state and four actions into a single
     * AlertDialog: on a phone that filled the screen with platform-styled text. Here the
     * description is a short note, the state is the subtitle, and every action is a row
     * with the app's own typography. Remove is tinted and separated, because it is the
     * one row that cannot be undone from the phone.
     */
    private fun pluginSheet(p: Capabilities.Plugin) {
        val items = ArrayList<Sheet.Item>()
        items.add(
            Sheet.Item(
                if (p.enabled) "Выключить" else "Включить",
                if (p.enabled) "плагин перестанет работать на сервере" else "плагин начнёт работать"
            ) { pluginAction(p, if (p.enabled) "disable" else "enable") }
        )
        if (p.canUpdate) {
            items.add(Sheet.Item("Обновить", "подтянуть свежую версию из источника") {
                pluginAction(p, "update")
            })
        }
        if (p.canRemove) {
            items.add(Sheet.Item("Удалить", "с сервера, с подтверждением", danger = true) {
                confirmDelete(p.name) { deletePlugin(p) }
            })
        }
        items.add(Sheet.Item("Скопировать имя", p.name) { copyToClipboard(p.name) })

        Sheet.show(
            this,
            title = p.name,
            subtitle = listOf(p.status, p.version, p.source)
                .filter { it.isNotBlank() }.joinToString(" · "),
            note = p.description,
            items = items
        )
    }

    private fun pluginAction(p: Capabilities.Plugin, action: String) {
        val path = "/api/dashboard/agent-plugins/" + enc(p.name) + "/" + action
        runAction("Плагин ${p.name}: $action") { api.send("POST", path, "{}") }
    }

    private fun deletePlugin(p: Capabilities.Plugin) {
        runAction("Удаляю ${p.name}") { api.send("DELETE", "/api/dashboard/agent-plugins/" + enc(p.name)) }
    }

    // ── Skill actions ────────────────────────────────────────────────────────

    private fun skillSheet(s: Capabilities.Skill) {
        val items = ArrayList<Sheet.Item>()
        items.add(
            Sheet.Item(
                if (s.enabled) "Выключить" else "Включить",
                if (s.enabled) "навык перестанет попадать в промпт" else "навык станет доступен агенту"
            ) { toggleSkill(s, !s.enabled) }
        )
        if (!s.locked) {
            items.add(Sheet.Item("Удалить", "с сервера, с подтверждением", danger = true) {
                confirmDelete(s.name) { uninstallSkill(s) }
            })
        }
        items.add(Sheet.Item("Скопировать имя", s.name) { copyToClipboard(s.name) })

        Sheet.show(
            this,
            title = s.name,
            subtitle = buildString {
                if (s.enabled) append("включён") else append("выключен")
                if (s.locked) append(" · закреплён")
                if (s.category.isNotBlank()) append(" · ").append(s.category)
            },
            note = s.description,
            items = items
        )
    }

    private fun toggleSkill(s: Capabilities.Skill, enabled: Boolean) {
        val body = JSONObject().put("name", s.name).put("enabled", enabled).toString()
        runAction("Навык ${s.name}: " + if (enabled) "включаю" else "выключаю") {
            api.send("PUT", "/api/skills/toggle", body)
        }
    }

    private fun installSkill(s: Capabilities.Skill) {
        val body = JSONObject().put("identifier", s.identifier).toString()
        runAction("Ставлю навык ${s.name}") { api.send("POST", "/api/skills/hub/install", body) }
    }

    private fun uninstallSkill(s: Capabilities.Skill) {
        val body = JSONObject().put("name", s.name).toString()
        runAction("Удаляю навык ${s.name}") { api.send("POST", "/api/skills/hub/uninstall", body) }
    }

    // ── Catalog ──────────────────────────────────────────────────────────────

    private fun onCatalogTap() {
        if (catalogMode) {
            catalogMode = false
            query = ""
            search.setText("")
            render()
            return
        }
        if (catalog.isNotEmpty()) {
            catalogMode = true
            query = ""
            search.setText("")
            render()
            return
        }
        val cached = catalogFile()
        Diag.log("capab", "каталог: кнопка нажата, кэш " +
            (if (cached.exists()) cached.length().toString() + " байт" else "нет"))
        if (cached.exists() && cached.length() > 1024) {
            showStatus("Читаю сохранённый каталог…")
            scope.launch {
                val rows = withContext(Dispatchers.IO) {
                    Capabilities.catalog(runCatching { cached.readText() }.getOrNull())
                }
                if (rows.isNotEmpty()) {
                    catalog = rows
                    catalogMode = true
                    query = ""
                    search.setText("")
                    render()
                } else {
                    cached.delete()
                    askDownload()
                }
            }
            return
        }
        askDownload()
    }

    private fun askDownload() {
        AlertDialog.Builder(this, Theme.dialogRes(this@CapabilitiesActivity))
            .setTitle("Каталог плагинов")
            .setMessage(
                "Сервер отдаёт каталог одним файлом на 9,5 МБ: поиска на стороне сервера нет, " +
                    "поэтому иначе его не показать.\n\nСкачать один раз и сохранить? Дальше поиск " +
                    "работает без сети."
            )
            .setPositiveButton("Скачать") { _, _ -> downloadCatalog() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Downloads the catalog.
     *
     * Every step is visible and logged, because the first version was neither: a tap on
     * «Скачать» could return silently (the `busy` guard), and a successful download
     * showed a frozen "0%" for as long as it took — indistinguishable from a dead
     * button. The log lines matter as much as the status text: they are what
     * «Лог и падения» → «Прислать» can prove.
     */
    private fun downloadCatalog() {
        if (busy) {
            // Never a silent no-op: a tap that does nothing reads as a broken button.
            showStatus("Идёт другая операция — дождитесь её окончания")
            Toast.makeText(this, "Дождитесь окончания текущей операции", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        val target = catalogFile()
        Diag.log("capab", "каталог: начинаю скачивание")
        showStatus("Скачиваю каталог… 0%")
        btnCatalog.text = "Скачиваю… 0%"
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                api.downloadTo("/api/dashboard/plugins/catalog", target) { done, total ->
                    val text = if (total > 0) {
                        "Скачиваю каталог… " + (done * 100 / total) + "%"
                    } else {
                        "Скачиваю каталог… " + (done / 1024 / 1024) + " МБ"
                    }
                    runOnUiThread {
                        showStatus(text)
                        btnCatalog.text = text
                    }
                }
            }
            Diag.log("capab", "каталог: скачано $bytes байт")
            if (bytes <= 0) {
                busy = false
                target.delete()
                val why = api.lastDownloadError ?: "неизвестная причина"
                Diag.log("capab", "каталог: скачивание не удалось — $why")
                showStatus("Не удалось скачать каталог: $why")
                renderCatalogButton()
                return@launch
            }
            showStatus("Разбираю каталог (" + (bytes / 1024 / 1024) + " МБ)…")
            btnCatalog.text = "Разбираю…"
            val rows = withContext(Dispatchers.IO) {
                val text = runCatching { target.readText() }.getOrNull()
                if (text == null) {
                    Diag.log("capab", "каталог: не прочитался с диска")
                    emptyList()
                } else {
                    val parsed = Capabilities.catalog(text)
                    Diag.log("capab", "каталог: разобрано ${parsed.size} записей")
                    parsed
                }
            }
            busy = false
            if (rows.isEmpty()) {
                target.delete()
                Diag.log("capab", "каталог: пустой разбор, файл удалён")
                showStatus("Каталог скачался, но не разобрался — файл удалён")
                renderCatalogButton()
                return@launch
            }
            catalog = rows
            catalogMode = true
            query = ""
            search.setText("")
            Toast.makeText(this@CapabilitiesActivity, "Каталог: ${rows.size} записей", Toast.LENGTH_SHORT).show()
            render()
        }
    }

    private fun catalogFile() = File(filesDir, "plugin-catalog.json")

    private fun installFromCatalog(c: Capabilities.CatalogItem) {
        if (c.installed) {
            Toast.makeText(this, "Уже установлен", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this, Theme.dialogRes(this@CapabilitiesActivity))
            .setTitle(c.title)
            .setMessage(c.description.ifBlank { "Без описания" } + "\n\nУстановить этот плагин на сервер?")
            .setPositiveButton("Установить") { _, _ ->
                // `catalog_name` alone is enough: the server resolves the entry at its
                // pinned commit. `identifier` is the repo, which the endpoint requires.
                val body = JSONObject()
                    .put("identifier", c.repo.ifEmpty { c.name })
                    .put("catalog_name", c.name)
                    .put("enable", true)
                    .toString()
                runAction("Ставлю ${c.name}") {
                    val result = api.send("POST", "/api/dashboard/agent-plugins/install", body)
                    if (result.first in 200..299) {
                        catalog = catalog.map { if (it.name == c.name) it.copy(installed = true) else it }
                    }
                    result
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ── Plumbing ─────────────────────────────────────────────────────────────

    /**
     * Runs a mutating call, reports the outcome, then reloads the lists.
     *
     * Two kinds of answer are treated differently, because the server really does
     * behave differently: plugin enable/disable answer synchronously, while
     * `skills/hub/install` and `uninstall` start a background process and return its
     * `pid` immediately (measured: the probe install was still running after 90 s).
     * Announcing "Готово" for that would be a lie the user then sees contradicted by an
     * unchanged list, so an answer carrying `pid` is reported as started and the list
     * is re-read a few seconds later.
     */
    private fun runAction(what: String, call: () -> Pair<Int, String?>) {
        if (busy) return
        busy = true
        showStatus("$what…")
        scope.launch {
            val (code, body) = withContext(Dispatchers.IO) { call() }
            busy = false
            when {
                code == -1 -> showStatus("Нет связи с сервером")
                code == 302 || code == 401 -> showStatus("Нужно войти заново")
                code in 200..299 -> {
                    val background = runCatching {
                        JSONObject(body ?: "").optLong("pid", 0L) > 0
                    }.getOrDefault(false)
                    if (background) {
                        Toast.makeText(
                            this@CapabilitiesActivity,
                            "Запущено на сервере — обновлю через несколько секунд",
                            Toast.LENGTH_SHORT
                        ).show()
                        showStatus("Выполняется на сервере…")
                        delay(6000)
                        reload()
                    } else {
                        Toast.makeText(this@CapabilitiesActivity, "Готово", Toast.LENGTH_SHORT).show()
                        // In catalog mode the entry is marked locally: re-downloading
                        // 9.5 MB to flip one flag would be absurd.
                        if (catalogMode) {
                            showStatus("Готово")
                            render()
                        } else {
                            reload()
                        }
                    }
                }
                else -> showStatus(describe(code, body))
            }
        }
    }

    private fun describe(code: Int, body: String?): String {
        val detail = runCatching {
            JSONObject(body ?: "").optString("detail").ifEmpty { body.orEmpty() }
        }.getOrNull() ?: body.orEmpty()
        return "Ошибка $code" + if (detail.isBlank()) "" else ": " + detail.take(200)
    }

    private fun confirmDelete(name: String, onYes: () -> Unit) {
        Sheet.confirm(
            this,
            title = "Удалить «$name»?",
            message = "Действие выполняется на сервере и отменить его с телефона нельзя.",
            positive = "Удалить",
            danger = true
        ) { onYes() }
    }

    private fun copyToClipboard(text: String) {
        val manager = getSystemService(android.content.ClipboardManager::class.java)
        manager?.setPrimaryClip(android.content.ClipData.newPlainText("Hermes", text))
        Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show()
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun enc(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
