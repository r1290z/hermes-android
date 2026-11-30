package ru.evgen.hermes

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Page 0 of the swipe shell: the widgets.
 *
 * This replaces the projects page. The projects page existed to set a session filter,
 * and the filter was the only thing it could do — a whole page for a rarely used
 * dropdown. The widgets page answers the question actually asked when the app is
 * opened: what is happening right now.
 *
 * Every tile reads an endpoint the desktop dashboard uses, so the numbers are the
 * server's own. Tapping a tile goes where the number lives: sessions, expenses, the
 * kanban board. Nothing is a WebView and nothing polls faster than the screen is
 * visible.
 */
class WidgetsFragment : Fragment(R.layout.fragment_widgets) {

    private lateinit var api: ApiClient
    private lateinit var tiles: LinearLayout
    private lateinit var status: TextView
    private lateinit var updated: TextView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loop: Job? = null
    private var loading = false
    private var lastLoadedAt = 0L

    /** Latest snapshot; null fields mean "not loaded yet", not "zero". */
    private var host: Widgets.Host? = null
    private var gateway: Widgets.Gateway? = null
    private var today: Widgets.Usage? = null
    private var week: Widgets.Usage? = null
    private var kanban: Widgets.Kanban? = null
    private var unread = -1
    private var total = -1
    private var running = -1
    /** Sessions with something new, newest first — what the notifications card draws. */
    private var alerts: List<Session> = emptyList()
    /** «ещё N» toggled: show every row instead of the first [ALERTS_COLLAPSED]. */
    private var alertsExpanded = false
    private var update: UpdateChecker.Info? = null
    private var balance: Widgets.Balance? = null
    /** The balance plugin is optional: when it is not installed, the tile is absent. */
    private var balanceAvailable = false
    private var cachedModel: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        api = ApiClient.get(requireContext())
        tiles = view.findViewById(R.id.tiles)
        status = view.findViewById(R.id.status)
        updated = view.findViewById(R.id.updated)
        updated.setOnClickListener { load(force = true) }
        render()
        load()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from a chat or another screen: the numbers have moved. Cheap
        // enough (six small requests) and it is what makes the page feel live.
        if (lastLoadedAt > 0 && System.currentTimeMillis() - lastLoadedAt > 5000) load()
        startLoop()
    }

    override fun onPause() {
        loop?.cancel()
        loop = null
        super.onPause()
    }

    override fun onDestroyView() {
        loop?.cancel()
        scope.cancel()
        super.onDestroyView()
    }

    /** A slow tick while the page is visible; nothing runs in the background. */
    private fun startLoop() {
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                delay(30_000)
                load()
            }
        }
    }

    // ── Loading ──────────────────────────────────────────────────────────────

    private fun load(force: Boolean = false) {
        if (loading) return
        if (!force && lastLoadedAt > 0 && System.currentTimeMillis() - lastLoadedAt < 3000) return
        loading = true
        if (unread < 0) showStatus("Загружаю…")
        scope.launch {
            val data = withContext(Dispatchers.IO) {
                // fetch() touches the activity's context and the network; a fragment
                // detached mid-flight would otherwise throw inside the coroutine and
                // take the process down.
                runCatching { fetch() }.getOrElse { e ->
                    Diag.log("widgets", "снимок не собран: ${e.javaClass.simpleName}: ${e.message}")
                    Snapshot(offline = true)
                }
            }
            loading = false
            lastLoadedAt = System.currentTimeMillis()
            apply(data)
            render()
        }
    }

    private data class Snapshot(
        val sessions: List<Session>? = null,
        val host: Widgets.Host? = null,
        val gateway: Widgets.Gateway? = null,
        val today: Widgets.Usage? = null,
        val week: Widgets.Usage? = null,
        val kanban: Widgets.Kanban? = null,
        val balance: Widgets.Balance? = null,
        val model: String? = null,
        val update: UpdateChecker.Info? = null,
        val offline: Boolean = false
    )

    /**
     * Six independent requests, each optional.
     *
     * One failing endpoint must not blank the whole page — the host tile is useful
     * even when the kanban plugin is disabled. That is why every call is guarded
     * separately and the snapshot carries nulls.
     */
    private fun fetch(): Snapshot {
        val ctx = requireContext()
        var offline = false
        fun body(path: String): String? {
            val (code, raw) = api.getWithStatus(path)
            if (code == -1) offline = true
            return if (code in 200..299) raw else null
        }

        val sessions = api.sessions(limit = 100).takeIf { it.isNotEmpty() }?.map { s ->
            // The server's `unread` column is not what the user sees; the read marks
            // are local (see ReadMarks), so the count has to be recomputed here.
            s.unread = ReadMarks.isUnread(ctx, s)
            s
        }

        val version = UpdateChecker.fetch(api)
        val info = version.first?.takeIf { it.versionCode > appVersionCode(ctx) }

        return Snapshot(
            sessions = sessions,
            host = Widgets.host(body("/api/system/stats")),
            gateway = Widgets.gateway(body("/api/status")),
            today = Widgets.todayUsage(body("/api/analytics/usage?days=2")),
            week = Widgets.sumUsage(body("/api/analytics/usage?days=7")),
            kanban = Widgets.kanban(body("/api/plugins/kanban/stats")),
            // 404 = the plugin is not installed on this host; that is a normal answer,
            // not a failure, and the tile simply does not appear.
            balance = run {
                val (code, raw) = api.getWithStatus("/api/plugins/hermes-balance/balance")
                if (code in 200..299) Widgets.balance(raw) else null
            },
            // The price lane comes from the gateway, and reading it is a network call:
            // it belongs here, on the IO thread, never in render().
            model = api.modelInfo()?.let { info ->
                info.optString("model").ifEmpty {
                    info.optJSONObject("current")?.optString("model").orEmpty()
                }
            }?.takeIf { it.isNotEmpty() },
            update = info,
            offline = offline && sessions == null
        )
    }

    private fun apply(s: Snapshot) {
        s.host?.takeIf { it.known }?.let { host = it }
        s.gateway?.takeIf { it.state.isNotEmpty() }?.let { gateway = it }
        s.today?.takeIf { it.apiCalls > 0 || it.inputTokens > 0 }?.let { today = it }
        s.week?.takeIf { it.apiCalls > 0 }?.let { week = it }
        s.kanban?.takeIf { it.total > 0 }?.let { kanban = it }
        if (s.balance != null) {
            balance = s.balance
            balanceAvailable = true
        } else if (s.sessions != null) {
            // The snapshot only reaches here with sessions loaded; a missing balance then
            // means the plugin is absent, so stop reserving a slot for it.
            balanceAvailable = false
        }
        s.update?.let { update = it }
        s.model?.let { cachedModel = it }
        s.sessions?.let { rows ->
            total = rows.size
            unread = rows.count { it.unread }
            running = rows.count { it.running }
            alerts = Unread.sessions(rows)
        }
        if (s.offline && s.sessions == null) {
            showStatus("Нет связи с сервером")
        } else if (s.sessions == null) {
            showStatus("Нужно войти заново")
        } else {
            showStatus("")
        }
    }

    private fun appVersionCode(ctx: android.content.Context): Int = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }

    // ── Rendering ────────────────────────────────────────────────────────────

    private fun render() {
        tiles.removeAllViews()
        if (!isAdded) return

        renderAlerts()

        if (update != null) {
            val info = update!!
            row(
                tile("Обновление", info.versionName, info.notes.take(70).ifBlank { "Нажмите, чтобы установить" }) {
                    (activity as? MainActivity)?.offerUpdate(info)
                }
            )
        }

        val sessionsTile = tile(
            "Сеансы",
            when {
                unread < 0 -> "…"
                unread > 0 -> "$unread новых"
                else -> "всё прочитано"
            },
            buildString {
                if (total >= 0) append("всего $total")
                if (running > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("идёт $running")
                }
            }
        ) { (activity as? MainActivity)?.openSessionsPage() }

        if (balanceAvailable) {
            row(sessionsTile, balanceTile())
        } else {
            row(sessionsTile)
        }

        row(
            tile("Расходы сегодня", money(), usageSub()) {
                startActivity(Intent(requireContext(), ExpensesActivity::class.java))
            },
            tile("Канбан", kanbanValue(), kanbanSub()) {
                startActivity(
                    Intent(requireContext(), ru.evgen.hermes.kanban.KanbanBoardActivity::class.java)
                )
            }
        )

        row(
            tile("Хост", Widgets.percent(host?.ramPercent ?: -1.0), hostSub()) { showHost() },
            tile(
                "Шлюз",
                gateway?.state?.ifEmpty { "—" } ?: "…",
                buildString {
                    if (!gateway?.version.isNullOrEmpty()) append("v" + gateway!!.version)
                    val platforms = gateway?.platforms.orEmpty()
                    if (platforms.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(platforms.joinToString(", ") { it.first })
                    }
                }
            ) { showGateway() }
        )

        row(
            tile(
                "Фоновые уведомления",
                if (WatchPrefs.enabled(requireContext())) "вкл" else "выкл",
                if (WatchPrefs.enabled(requireContext())) "ответы приходят в шторку"
                else "нажмите, чтобы включить"
            ) { toggleWatch() }
        )

        row(
            tile("Возможности", "плагины", "и скиллы на сервере") {
                startActivity(Intent(requireContext(), CapabilitiesActivity::class.java))
            },
            tile("Настройки", "меню", "архив, поиск, лог") {
                (activity as? MainActivity)?.openMoreMenu()
            }
        )

        updated.text = if (lastLoadedAt > 0) {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(lastLoadedAt))
        } else ""
    }

    private fun balanceTile(): Tile {
        val b = balance
        val value = when {
            b == null -> "…"
            b.ok -> Widgets.money(b.amount, b.currency)
            else -> "—"
        }
        val sub = when {
            b == null -> "читаю с хоста"
            b.ok -> "PlusVibe · " + clock(b.fetchedAt)
            else -> b.error.ifBlank { "не удалось прочитать" }
        }
        return tile("Баланс", value, sub) { showBalance() }
    }

    private fun showBalance() {
        val b = balance ?: return
        val text = if (!b.ok) {
            "Баланс не прочитан: " + b.error.ifBlank { "причина неизвестна" } +
                "\n\nКлюч провайдера хранится на хосте, приложение его не видит."
        } else {
            buildString {
                append("провайдер: PlusVibe\n")
                append("баланс: ").append(Widgets.money(b.amount, b.currency)).append('\n')
                append("обновлён: ").append(clock(b.fetchedAt))
                if (b.cached) append(" (из кэша хоста)")
            }
        }
        Sheet.info(requireContext(), "Баланс", text)
    }

    private fun clock(seconds: Long): String =
        if (seconds <= 0) "—" else SimpleDateFormat("HH:mm", Locale.US).format(Date(seconds * 1000))

    /**
     * The notifications card.
     *
     * Lives on the page rather than on a screen of its own: an inbox that needs a
     * navigation step to be read is an inbox nobody opens. Collapsed it shows the
     * newest four — enough to see whether anything matters — and «ещё N» expands it in
     * place. «Прочитать все» writes the read marker for every listed session and
     * redraws without a network round trip, since the state is local.
     */
    private fun renderAlerts() {
        if (alerts.isEmpty()) return
        val card = LayoutInflater.from(requireContext())
            .inflate(R.layout.widget_notifications, tiles, false)
        val title = card.findViewById<TextView>(R.id.notifTitle)
        title.text = "Уведомления · " + alerts.size
        Theme.label(title)

        val list = card.findViewById<LinearLayout>(R.id.notifList)
        val shown = if (alertsExpanded) alerts else alerts.take(ALERTS_COLLAPSED)
        for (session in shown) list.addView(alertRow(list, session))

        val more = card.findViewById<TextView>(R.id.notifMore)
        val hidden = Unread.hidden(alerts.size, ALERTS_COLLAPSED)
        if (hidden > 0 || alertsExpanded) {
            more.visibility = View.VISIBLE
            more.text = if (alertsExpanded) "Свернуть" else "ещё $hidden"
            more.setOnClickListener {
                alertsExpanded = !alertsExpanded
                render()
            }
        }

        card.findViewById<TextView>(R.id.notifClear).setOnClickListener {
            val cleared = ReadMarks.markAllRead(requireContext(), alerts)
            Diag.log("notif", "прочитано всё: $cleared сеансов")
            alerts = emptyList()
            unread = 0
            Toast.makeText(
                requireContext(),
                if (cleared > 0) "Отмечено прочитанным: $cleared" else "Нечего отмечать",
                Toast.LENGTH_SHORT
            ).show()
            render()
        }

        tiles.addView(card)
    }

    /** One row: dot, session name, when, and the line that came in. */
    private fun alertRow(parent: LinearLayout, session: Session): View {
        val row = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_notification, parent, false)
        val name = row.findViewById<TextView>(R.id.notifName)
        name.text = session.title
        row.findViewById<TextView>(R.id.notifWhen).text = Unread.whenText(session.lastActive)
        row.findViewById<TextView>(R.id.notifPreview).text = Unread.line(session)
        row.setOnClickListener {
            // Opening the chat marks it read through the same path the list uses, so
            // the card and the dots can never disagree.
            (activity as? MainActivity)?.onOpenChat(session.id, session.title)
        }
        return row
    }

    private fun money(): String {
        val u = today ?: return "…"
        // The day's cost, priced here: the gateway reports estimated_cost as 0 for a
        // custom provider, so the tokens are exact and the money has to be derived.
        val rates = Prices.resolve(requireContext(), currentModel()).rates
        return Prices.money(rates.cost(u.inputTokens, u.outputTokens, u.cacheTokens))
    }

    private fun usageSub(): String {
        val u = today ?: return "нет данных за сегодня"
        val parts = ArrayList<String>()
        parts.add(u.apiCalls.toString() + " вызовов")
        parts.add(Prices.tokens(u.inputTokens + u.outputTokens) + " токенов")
        week?.let { w -> parts.add("за 7 дней " + weekMoney(w)) }
        return parts.joinToString(" · ")
    }

    private fun weekMoney(w: Widgets.Usage): String {
        val rates = Prices.resolve(requireContext(), currentModel()).rates
        return Prices.money(rates.cost(w.inputTokens, w.outputTokens, w.cacheTokens))
    }

    /**
     * The model the gateway runs, for the price lane.
     *
     * Read in [fetch] and cached, NEVER here. The first version called
     * `/api/model/info` from this function, which runs inside `render()` on the main
     * thread — a blocking HTTP call, so Android killed the app with
     * `NetworkOnMainThreadException` the moment the widgets page drew its money tile.
     * A price is a nice-to-have; it must not cost a network round trip on the UI thread.
     */
    private fun currentModel(): String = cachedModel ?: "deepseek-v4.1-flash"

    private fun hostSub(): String {
        val h = host ?: return "нет данных"
        val parts = ArrayList<String>()
        if (h.cpuPercent >= 0) parts.add("CPU " + Widgets.percent(h.cpuPercent))
        if (h.diskPercent >= 0) parts.add("диск " + Widgets.percent(h.diskPercent))
        if (h.uptimeSeconds > 0) parts.add(Widgets.uptime(h.uptimeSeconds))
        return parts.joinToString(" · ").ifEmpty { "нет данных" }
    }

    private fun kanbanValue(): String {
        val k = kanban ?: return "…"
        val active = k.count("running", "ready", "todo", "review", "blocked")
        return if (active > 0) "$active в работе" else "чисто"
    }

    private fun kanbanSub(): String {
        val k = kanban ?: return "нет данных"
        val done = k.count("done")
        val parts = ArrayList<String>()
        parts.add("готово $done")
        if (k.oldestReadySeconds > 0) {
            val minutes = k.oldestReadySeconds / 60
            parts.add("старейшая " + if (minutes < 60) "${minutes}м" else "${minutes / 60}ч")
        }
        return parts.joinToString(" · ")
    }

    private fun toggleWatch() {
        val on = !WatchPrefs.enabled(requireContext())
        WatchPrefs.set(requireContext(), on)
        if (on) WatchService.start(requireContext())
        Toast.makeText(
            requireContext(),
            if (on) "Слежу за ответами в фоне" else "Фоновое наблюдение выключено",
            Toast.LENGTH_SHORT
        ).show()
        render()
    }

    // ── Detail dialogs ───────────────────────────────────────────────────────

    private fun showHost() {
        val h = host ?: return
        val text = buildString {
            append("хост: ").append(h.hostname.ifEmpty { "?" }).append('\n')
            append("Hermes: ").append(h.hermesVersion.ifEmpty { "?" }).append('\n')
            append("CPU: ").append(Widgets.percent(h.cpuPercent)).append('\n')
            append("память: ").append(Widgets.percent(h.ramPercent)).append('\n')
            append("диск: ").append(Widgets.percent(h.diskPercent)).append('\n')
            append("аптайм: ").append(Widgets.uptime(h.uptimeSeconds))
        }
        Sheet.info(requireContext(), "Хост", text)
    }

    private fun showGateway() {
        val g = gateway ?: return
        val text = buildString {
            append("состояние: ").append(g.state.ifEmpty { "?" }).append('\n')
            append("версия: ").append(g.version.ifEmpty { "?" }).append('\n')
            if (g.canUpdate) append("есть обновление Hermes\n")
            if (g.platforms.isNotEmpty()) {
                append('\n')
                for ((name, state) in g.platforms) append(name).append(": ").append(state).append('\n')
            }
        }
        Sheet.info(requireContext(), "Шлюз", text.trimEnd())
    }

    // ── Tile plumbing ────────────────────────────────────────────────────────

    private class Tile(val label: String, val value: String, val sub: String, val onClick: () -> Unit)

    private fun tile(label: String, value: String, sub: String, onClick: () -> Unit) =
        Tile(label, value, sub, onClick)

    /** Two tiles per row, each half the width minus the gutter. */
    private fun row(vararg items: Tile) {
        val row = LinearLayout(requireContext())
        row.orientation = LinearLayout.HORIZONTAL
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.bottomMargin = dp(8)
        row.layoutParams = params
        for (item in items) {
            val view = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_widget_tile, row, false)
            val label = view.findViewById<TextView>(R.id.label)
            label.text = item.label
            Theme.label(label)
            view.findViewById<TextView>(R.id.value).text = item.value
            val sub = view.findViewById<TextView>(R.id.sub)
            sub.text = item.sub
            Theme.label(sub)
            sub.visibility = if (item.sub.isBlank()) View.GONE else View.VISIBLE
            view.setOnClickListener { item.onClick() }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginEnd = dp(8)
            view.layoutParams = lp
            row.addView(view)
        }
        // A lone tile still takes half the width, not the whole row: a stretched card
        // next to nothing reads as a layout bug.
        if (items.size == 1) {
            val filler = View(requireContext())
            filler.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            row.addView(filler)
        }
        tiles.addView(row)
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        /** Rows before «ещё N»: the card must not push the tiles off the screen. */
        const val ALERTS_COLLAPSED = 4
    }
}
