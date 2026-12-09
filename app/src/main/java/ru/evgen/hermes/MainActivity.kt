package ru.evgen.hermes

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.viewpager2.widget.ViewPager2
import androidx.viewpager2.adapter.FragmentStateAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host activity: owns the fragment container (activity_shell) where the session
 * list now lives as [SessionsFragment] — the preparation for swipe navigation.
 * What stays here is everything that is not the list: the "…" menu, update
 * checks, Shizuku, diagnostics log, expenses/projects launchers and logout.
 *
 * FragmentActivity is required to host androidx fragments; the manifest keeps
 * singleTask, because notifications tap into this activity.
 */
class MainActivity : FragmentActivity(), SessionsFragment.Host, ChatFragment.Host {

    private lateinit var api: ApiClient
    private lateinit var pager: ViewPager2
    private lateinit var dots: List<View>

    /** Own scope for host-level work (update checks). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Order matters, and it was wrong: the crash handler has to be installed
        // BEFORE the theme is applied. A theme that fails to apply crashed the app
        // with nothing in «Лог и падения», because the handler that records it was
        // registered a line later.
        CrashLog.install(this)
        Diag.init(this)
        // Palette before any view: colours resolve at inflation, so a theme set
        // afterwards changes nothing.
        Theme.apply(this)
        // Insurance, not decoration. The widgets page shipped a blocking HTTP call on
        // the UI thread and Android killed the app for it (NetworkOnMainThreadException)
        // with nothing in the log to say why. StrictMode now names that class of bug in
        // «Лог и падения». Only network is detected: disk reads and writes happen
        // constantly on the UI thread by design (prefs, layout inflation) and would
        // bury the one line that matters. Penalty is LOG plus our own listener — never
        // death, so a violation can change nothing at runtime.
        val strict = android.os.StrictMode.ThreadPolicy.Builder()
            .detectNetwork()
            .penaltyLog()
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            strict.penaltyListener(java.util.concurrent.Executors.newSingleThreadExecutor()) { violation ->
                val where = violation.stackTrace.take(4)
                    .joinToString(" <- ") { it.className.substringAfterLast('.') + "." + it.methodName }
                Diag.log("strict", "сеть на главном потоке: $where")
            }
        }
        android.os.StrictMode.setThreadPolicy(strict.build())

        api = ApiClient.get(this)
        if (!api.isLoggedIn()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_shell)
        pager = findViewById(R.id.pager)
        dots = listOf(findViewById(R.id.dot0), findViewById(R.id.dot1), findViewById(R.id.dot2))
        pager.adapter = PageAdapter()
        pager.isUserInputEnabled = true
        clearLegacyProjectFilter()
        // Two dots are meaningful in light mode, three are not; the strip hides
        // instead of showing a dot that leads nowhere.
        findViewById<View>(R.id.dots).visibility =
            if (LightMode.enabled(this)) View.GONE else View.VISIBLE
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = renderDots(position)
        })
        renderDots(pager.currentItem)

        Notifications.ensureChannels(this)
        askNotificationPermission()

        // A notification tap: open the session it is about on the chat page.
        openFromIntent(intent)

        checkForUpdates(manual = false)
    }

    /**
     * Notification taps arrive here both on create and via [onNewIntent]
     * (singleTask). Without an id this does nothing — the pager opens on page 0.
     */
    private fun openFromIntent(intent: Intent?) {
        // The widget's «Новый» button: no session to open, just an empty composer.
        if (intent?.getBooleanExtra(EXTRA_NEW_SESSION, false) == true) {
            showChat(null, null)
            return
        }
        val id = intent?.getStringExtra(EXTRA_SESSION_ID) ?: return
        val title = intent.getStringExtra(ChatFragment.EXTRA_SESSION_TITLE)
        showChat(id, title)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromIntent(intent)
    }

    /**
     * The background watch runs only while the app is not on screen.
     *
     * Started in onStop, stopped in onStart: leaving the watch on while the user is
     * reading would post a card for an answer already visible, and a foreground
     * service that never ends is a permanent notification about nothing.
     */
    /**
     * The watch is started HERE, not in onStop.
     *
     * Android 12+ refuses `startForegroundService` once the app counts as
     * background, and by onStop it already does: the call throws
     * ForegroundServiceStartNotAllowedException, the catch logs one Diag line, and
     * the watch silently never runs — exactly the "no notification, no error"
     * symptom. onPause is still inside the allowed window.
     */
    override fun onPause() {
        super.onPause()
        // A turn this phone started is watched by the chat's own poll (kept alive by
        // TurnWatchService); a second watcher would notify twice for one answer.
        if (ChatFragment.streamingSessionId == null && WatchPrefs.enabled(this)) {
            WatchService.start(this)
        }
    }

    override fun onStop() {
        AppForeground.visible = false
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        AppForeground.visible = true
        WatchService.stop(this)
    }

    override fun onRefreshLongPress() {
        checkForUpdates(manual = true)
    }

    override fun onMoreClicked() {
        showMore()
    }

    // ── Swipe shell ───────────────────────────────────────────────────────────

    /** Pages: 0 = widgets, 1 = sessions, 2 = chat — or 0 = sessions, 1 = chat in
     *  «лёгкий режим». The mapping lives in [LightMode] so every caller (page
     *  adapter, session tap, back) agrees on which index is which. */
    private inner class PageAdapter : FragmentStateAdapter(this@MainActivity) {
        override fun getItemCount() = LightMode.pageCount(this@MainActivity)
        override fun createFragment(position: Int): Fragment = when (position) {
            LightMode.chatPage(this@MainActivity) -> ChatFragment()
            LightMode.sessionsPage(this@MainActivity) -> SessionsFragment()
            else -> WidgetsFragment()
        }
    }

    /** A session row tapped on page 1 (or a notification tap): the chat page
     *  switches its session in place, without recreating the fragment. */
    private fun showChat(id: String?, title: String?) {
        val chat = chatFragment()
        if (id == null) {
            // «Новый сеанс»: nothing to open — the page has to be cleared. Without
            // this branch the button only paged over to the chat, which still had
            // the previous session in it, and the composer wrote into that one.
            // The pending handoff must go too, or a chat fragment created later
            // (page not built yet, or recreated) would resurrect the old session
            // from it and the button would look broken again.
            pendingSessionId = null
            pendingSessionTitle = null
            chat?.startNewSession()
        } else if (chat != null) {
            chat.openSession(id, title)
        } else {
            // Not created yet (first tap right after launch). The session is PARKED
            // here and PULLED by ChatFragment when its view exists — do not hand it
            // over through createFragment.
            //
            // The bug this fixes: ViewPager2 calls createFragment() on its own
            // schedule. When the fragment object had already been made (its view
            // still pending), createFragment never ran again, the args stayed null,
            // and the first tap opened an empty «Новый сеанс». Second tap worked
            // because by then the fragment had a view and openSession() ran direct.
            pendingSessionId = id
            pendingSessionTitle = title
        }
        pager.currentItem = LightMode.chatPage(this)
    }

    override fun onOpenChat(id: String?, title: String?) = showChat(id, title)

    /** The chat's back button: to the sessions page, not out of the app. */
    override fun onChatBack() {
        pager.currentItem = LightMode.sessionsPage(this)
    }

    /** The session the chat should open with when its fragment is created —
     *  set when a notification arrives before page 2 was ever shown. */
    private var pendingSessionId: String? = null
    private var pendingSessionTitle: String? = null

    /** The live chat page, or null. A fragment whose view is gone cannot be told to
     *  open anything — touching its views would throw, so it does not count. */
    private fun chatFragment(): ChatFragment? =
        supportFragmentManager.fragments
            .filterIsInstance<ChatFragment>()
            .firstOrNull { it.view != null }

    /**
     * The session the chat page must open, taken once.
     *
     * Pull, not push: the page asks when it is ready to show something. Any other
     * ordering loses the request — a fragment created before this field is set never
     * re-reads it, and a fragment whose view is not built yet cannot accept it.
     */
    override fun takePendingChat(): Pair<String, String?>? {
        val id = pendingSessionId ?: return null
        val title = pendingSessionTitle
        pendingSessionId = null
        pendingSessionTitle = null
        return id to title
    }

    /**
     * The projects page is gone — page 0 is the widgets page now.
     *
     * Its only job was setting a session filter, and the filter was a whole page for a
     * rarely used dropdown. The filter state still exists (the sessions page's banner
     * reads it), so it is cleared once at startup: otherwise a filter left over from
     * an older build would hide sessions with no visible way to undo it.
     */
    private fun clearLegacyProjectFilter() {
        ViewModelProvider(this)[ProjectFilterModel::class.java].selected = null
    }

    /** A widget tile asked for the sessions list. */
    fun openSessionsPage() {
        pager.currentItem = LightMode.sessionsPage(this)
    }

    /** A widget tile asked for the «…» menu (same sheet the toolbar opens). */
    fun openMoreMenu() = showMore()

    /** A widget tile found an update; the normal install flow takes it from here. */
    fun offerUpdate(info: UpdateChecker.Info) =
        UpdateChecker.offer(this, info, currentVersion())

    private fun sessionsFragment(): SessionsFragment? =
        supportFragmentManager.fragments.filterIsInstance<SessionsFragment>().firstOrNull()

    private fun renderDots(position: Int) {
        for (i in dots.indices) {
            dots[i].background?.setTint(
                Theme.color(this@MainActivity, if (i == position) R.attr.accentColor else R.attr.textSecondary)
            )
        }
    }

    /**
     * Back goes one page left, then out of the app.
     *
     * In light mode the left edge is already the session list, so «back» from
     * there means «leave» — the previous code walked to page 0 and stayed on it,
     * which made the button dead in the only mode where it matters most.
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::pager.isInitialized) {
            val first = if (LightMode.enabled(this)) LightMode.sessionsPage(this) else 0
            if (pager.currentItem != first) {
                pager.currentItem = pager.currentItem - 1
                return
            }
        }
        super.onBackPressed()
    }

    // ── The "…" menu ──────────────────────────────────────────────────────────

    /**
     * The "…" button: archive, update, Shizuku state, then the destructive end.
     *
     * A sheet, not a platform dialog — twelve entries as an AlertDialog is a full-screen
     * white slab with stock typography, which is exactly the thing that looked foreign
     * next to the app's own cards.
     */
    private fun showMore() {
        val shizuku = ShizukuInstall.describe(this)
        val watching = WatchPrefs.enabled(this)
        Sheet.show(
            this,
            title = getString(R.string.more) + " · " + versionName() + " (" + currentVersion() + ")",
            subtitle = "Shizuku: $shizuku",
            items = listOf(
                Sheet.Item(getString(R.string.archive)) {
                    startActivity(Intent(this, ArchiveActivity::class.java))
                },
                Sheet.Item(getString(R.string.search_history)) {
                    startActivity(Intent(this, SearchActivity::class.java))
                },
                Sheet.Item(getString(R.string.capabilities), "плагины и скиллы на сервере") {
                    startActivity(Intent(this, CapabilitiesActivity::class.java))
                },
                Sheet.Item("Оформление", "тема: " + Theme.current(this).label) {
                    showThemePicker()
                },
                Sheet.Item(
                    if (LightMode.enabled(this)) "Лёгкий режим: вкл" else "Лёгкий режим: выкл",
                    if (LightMode.enabled(this)) "только сеансы и чат — нажмите, чтобы вернуть виджеты"
                    else "убрать страницу виджетов, оставить сеансы и чат"
                ) { toggleLightMode() },
                Sheet.Item(getString(R.string.expenses)) {
                    startActivity(Intent(this, ExpensesActivity::class.java))
                },
                Sheet.Item("Проверить обновление", "сейчас " + versionName()) {
                    checkForUpdates(manual = true)
                },
                Sheet.Item(
                    if (watching) "Фоновые уведомления: вкл" else "Фоновые уведомления: выкл",
                    if (watching) "нажмите, чтобы выключить" else "нажмите, чтобы включить"
                ) { toggleWatch() },
                Sheet.Item(getString(R.string.notif_samples), "посмотреть, как выглядят") {
                    Notifications.showSamples(this)
                    Toast.makeText(this, "Показал по одному каждого вида", Toast.LENGTH_SHORT).show()
                },
                Sheet.Item("Shizuku", shizuku) { explainShizuku() },
                Sheet.Item(
                    if (BridgePrefs.enabled(this)) "Мост к телефону: вкл" else "Мост к телефону: выкл",
                    "агент выполняет команды на телефоне"
                ) { BridgeActivity.open(this) },
                Sheet.Item("Фоновая работа", "проверить ограничения системы") { checkBackgroundWork() },
                Sheet.Item("Проверка установки", "что установлено и откуда") { checkInstallVerification() },
                Sheet.Item("Лог и падения", "журнал и стек последнего сбоя") { showLog() },
                Sheet.Item(getString(R.string.logout), "выйти из аккаунта", danger = true) { askLogout() }
            )
        )
    }

    /**
     * Restarts the app with the new theme.
     *
     * Deliberately not `recreate()`: that call destroys and rebuilds the activity in
     * the middle of the very touch that asked for it, and on a themed restart it
     * crashed for the user when a palette or look was chosen. Relaunching the task
     * (`CLEAR_TOP` + `finish()`) gives the same visible result — the app comes back
     * repainted — without restoring fragments and a ViewPager2 whose state was saved
     * mid-dialog.
     */
    private fun relaunch() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        startActivity(intent)
        finish()
    }

    /**
     * The palette picker.
     *
     * Three themes, from Oma Launcher's own TOML palettes. Each row carries a colour
     * strip instead of a sentence: choosing a theme is a visual decision, and a name
     * like «Catppuccin Latte» tells nobody whether they want it.
     *
     * Applying one recreates the Activity — that is the only way to repaint views
     * already inflated — and the choice survives restarts until «как в системе» is
     * picked again.
     */
    private fun showThemePicker() {
        val current = Theme.current(this)
        val items = ArrayList<Sheet.Item>()
        for (palette in Theme.Palette.values()) {
            val tick = if (palette == current) "  ✓" else ""
            items.add(
                Sheet.Item(palette.label + tick, swatch = palette.swatch) {
                    if (palette == current && Theme.isChosen(this)) return@Item
                    Theme.choose(this, palette)
                    Diag.log("theme", "выбрана палитра " + palette.id)
                    // A placed home-screen widget draws from its own static drawables,
                    // so it has to be told to repaint in the new palette.
                    HermesWidget.refresh(this)
                    relaunch()
                }
            )
        }
        if (Theme.isChosen(this)) {
            items.add(Sheet.Item("Как в системе", "светлая днём, тёмная ночью") {
                Theme.clear(this)
                Diag.log("theme", "палитра по системе")
                HermesWidget.refresh(this)
                relaunch()
            })
        }
        // Look comes second: the colours decide the mood, the look decides whether the
        // screens read as an app or as a HUD (Oma splits these too).
        items.add(
            Sheet.Item(
                "Рисовка: " + Theme.currentLook(this).label,
                Theme.currentLook(this).hint
            ) { showLookPicker() }
        )

        Sheet.show(
            this,
            title = "Оформление",
            subtitle = if (Theme.isChosen(this)) "выбрана вручную" else "по системе",
            items = items
        )
    }

    /**
     * The look: how surfaces are drawn, independent of the palette.
     *
     * «Omarchy» is the ricing style — sharp corners, a hairline outline on every
     * card, monospaced lowercase labels — taken from Oma's own default. It works over
     * any of the three palettes, which is why it is a separate choice and not a
     * fourth theme.
     */
    private fun showLookPicker() {
        val current = Theme.currentLook(this)
        val items = Theme.Look.values().map { look ->
            Sheet.Item(
                look.label + if (look == current) "  ✓" else "",
                look.hint
            ) {
                if (look == current) return@Item
                Theme.chooseLook(this, look)
                Diag.log("theme", "рисовка: " + look.id)
                HermesWidget.refresh(this)
                relaunch()
            }
        }
        Sheet.show(
            this,
            title = "Рисовка",
            subtitle = "поверх выбранной палитры",
            items = items
        )
    }

    /** What Shizuku is for and what to do when it is not ready — the status line
     *  alone says nothing to someone who has not set it up. */
    private fun explainShizuku() {
        val state = ShizukuInstall.state(this)
        val text = when (state) {
            ShizukuInstall.State.READY ->
                "Shizuku запущен, доступ выдан. Обновления скачиваются и ставятся молча, " +
                    "без запроса «разрешить установку из этого источника»."
            ShizukuInstall.State.NO_PERMISSION ->
                "Shizuku запущен, но приложению ещё не выдан доступ. Нажми «Дать доступ» — " +
                    "Shizuku покажет свой диалог, разреши в нём. Или в самом Shizuku открой " +
                    "раздел «Приложения с доступом» и включи Hermes."
            ShizukuInstall.State.NOT_RUNNING ->
                "Shizuku установлен, но служба не запущена. Открой Shizuku и запусти её " +
                    "(кнопка «Start»), потом вернись сюда и нажми «Дать доступ»."
            ShizukuInstall.State.NOT_INSTALLED ->
                "Shizuku не установлен — обновления ставятся обычным установщиком, " +
                    "с запросом разрешения. Если хочешь обновляться в одно нажатие, " +
                    "поставь Shizuku."
        }
        val builder = AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
            .setTitle("Shizuku")
            .setMessage(text)
            .setNegativeButton("Закрыть", null)
            // The bridge is checkable on its own: this runs one harmless shell
            // command through Shizuku and shows the raw answer, so a failed
            // update stops being a mystery toast.
            .setNeutralButton("Проверить") { _, _ -> checkShizuku() }
        // Asking for the grant has to be reachable on its own. It used to happen
        // only inside an update, so with no newer build available there was no way
        // to hand the app the permission at all.
        if (state == ShizukuInstall.State.NO_PERMISSION) {
            builder.setPositiveButton("Дать доступ") { _, _ -> requestShizuku() }
        }
        builder.show()
    }

    /** Runs the Shizuku self-test and shows exactly what came back. */
    private fun checkShizuku() {
        if (ShizukuInstall.state(this) != ShizukuInstall.State.READY) {
            Toast.makeText(this, "Сначала запусти Shizuku и дай доступ", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Проверяю…", Toast.LENGTH_SHORT).show()
        ShizukuInstall.selfTest(this) { out ->
            AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Shizuku: проверка")
                .setMessage(out.ifBlank { "пустой ответ" })
                .setPositiveButton("Копировать") { _, _ -> copyToClipboard(out) }
                .setNegativeButton("Закрыть", null)
                .show()
        }
    }

    /**
     * Doze is the most likely reason the socket dies while the screen is off:
     * Android freezes the app, the WebSocket times out, and answers stop arriving
     * until the app is opened again. Whitelisting is the fix, and it needs the
     * shell uid — exactly what Shizuku gives us.
     *
     * State is read first and shown raw: claiming "разрешено" from an exit code
     * would be a guess, and this is a thing users will check when something else
     * breaks.
     */
    private fun checkBackgroundWork() {
        if (ShizukuInstall.state(this) != ShizukuInstall.State.READY) {
            AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Фоновая работа")
                .setMessage(
                    "Чтобы вывести приложение из режима энергосбережения (Doze), нужен Shizuku " +
                        "с выданным доступом.\n\nСейчас: " + ShizukuInstall.describe(this)
                )
                .setNegativeButton("Закрыть", null)
                .show()
            return
        }
        val probe = "dumpsys deviceidle whitelist | grep -i " + packageName +
            "; dumpsys deviceidle iswhitelisted " + packageName
        ShizukuInstall.runCommand(this, probe) { out ->
            // `+pkg` present means allowed; `-pkg` means explicitly removed.
            val allowed = out.contains("+" + packageName) || out.contains("user," + packageName) ||
                out.contains("system," + packageName) || out.contains("=true")
            val builder = AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Фоновая работа")
                .setMessage(
                    (if (allowed) "Приложение уже вне Doze: система не будет его усыплять.\n\n"
                    else "Приложение в Doze: в фоне система может усыпить его, и сокет шлюза " +
                        "оборвётся — ответы перестанут приходить, пока не откроешь приложение.\n\n") +
                        "Ответ системы:\n" + out.ifBlank { "(пусто)" }
                )
                .setNegativeButton("Закрыть", null)
            if (!allowed) {
                builder.setPositiveButton("Разрешить в фоне") { _, _ -> whitelistDoze() }
            }
            builder.show()
        }
    }

    private fun whitelistDoze() {
        val cmd = "dumpsys deviceidle whitelist +" + packageName +
            "; dumpsys deviceidle iswhitelisted " + packageName
        Toast.makeText(this, "Разрешаю…", Toast.LENGTH_SHORT).show()
        ShizukuInstall.runCommand(this, cmd) { out ->
            AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Фоновая работа")
                .setMessage("Ответ системы:\n" + out.ifBlank { "(пусто)" })
                .setPositiveButton("Копировать") { _, _ -> copyToClipboard(out) }
                .setNegativeButton("Закрыть", null)
                .show()
        }
    }

    /**
     * Play Protect's install-time verifier is what puts "Установить всё равно?"
     * in front of every update: our APK is signed with our own key, so Google has
     * never seen it and the verifier always has something to say.
     *
     * The system's own settings are shown first (not our guess), then can be
     * switched — `verifier_verify_adb_installs` is the one the update flow uses,
     * `package_verifier_enable` covers installs from the file manager too.
     */
    private fun checkInstallVerification() {
        if (ShizukuInstall.state(this) != ShizukuInstall.State.READY) {
            AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Проверка установки")
                .setMessage(
                    "Нужен Shizuku с выданным доступом — только у него есть право менять эти " +
                        "настройки.\n\nСейчас: " + ShizukuInstall.describe(this)
                )
                .setNegativeButton("Закрыть", null)
                .show()
            return
        }
        ShizukuInstall.verifierState(this) { state ->
            AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
                .setTitle("Проверка установки")
                .setMessage(
                    "Система отвечает:\n$state\n\n" +
                        "0 — проверка выключена, 1 — включена.\n\n" +
                        "Обновления ставятся через shell, поэтому проверку shell-установок " +
                        "приложение выключает само перед каждой установкой. Остальные значения " +
                        "можно переключить здесь."
                )
                .setPositiveButton("Выключить везде") { _, _ -> setVerifier("all", false) }
                .setNeutralButton("Включить обратно") { _, _ -> setVerifier("adb", true) }
                .setNegativeButton("Закрыть", null)
                .show()
        }
    }

    private fun setVerifier(scope: String, on: Boolean) {
        ShizukuInstall.setVerifier(this, scope, on) { value ->
            Toast.makeText(this, "Теперь: $value", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

        cm.setPrimaryClip(android.content.ClipData.newPlainText("hermes", text))
        Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show()
    }

    /**
     * What the app knows about itself: its own event log (connection, turns,
     * Shizuku, update steps) plus, when Shizuku is available, the Android crash
     * buffer for this package.
     *
     * It exists because a crash report used to mean the user retyping a stack
     * trace off the screen. Everything is copyable in one tap.
     */
    /** «Фоновые уведомления: вкл/выкл» — the switch for the watch service. */
    private fun watchLabel(): String =
        if (WatchPrefs.enabled(this)) "Фоновые уведомления: вкл"
        else "Фоновые уведомления: выкл"

    private fun toggleWatch() {
        val on = !WatchPrefs.enabled(this)
        WatchPrefs.set(this, on)
        if (on) {
            WatchService.start(this)
            Toast.makeText(this, "Слежу за ответами в фоне", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Фоновое наблюдение выключено", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Switches between two pages and three.
     *
     * The pager adapter's item count is fixed at construction, and a page change
     * has to re-inflate it anyway — so this relaunches the task instead of trying
     * to mutate a FragmentStateAdapter in place. Same reason as [relaunch]: a
     * LiveData-less adapter that changes its own size loses every fragment it is
     * currently holding, and ViewPager2 restores them from saved state on the way
     * back in, which is where the old session resurrects itself.
     */
    private fun toggleLightMode() {
        val on = !LightMode.enabled(this)
        LightMode.set(this, on)
        Diag.log("ui", "лёгкий режим: " + if (on) "вкл" else "выкл")
        relaunch()
    }

    /**
     * The diagnostics dialog.
     *
     * «Прислать» is the important button: copying the log and pasting it into the chat
     * failed repeatedly — the log simply never arrived, and three versions were spent
     * guessing because of it. Uploading the text as a file through the gateway needs no
     * clipboard, no typing and no session hunting: it lands in the host's attachments
     * directory where it can be read directly.
     */
    private fun showLog() {
        val head = "Hermes " + versionName() + " (" + currentVersion() + ")\n" +
            "Shizuku: " + ShizukuInstall.describe(this) + "\n\n"
        val own = Diag.tail(120).ifBlank { "(журнал пуст — приложение ещё ничего не делало)" }
        // The file keeps several launches, so the interesting run — the one that
        // ended in a crash — is still there after the process died.
        val crash = CrashLog.read(this)
        val footer = "\n\nЖурнал пишется в файл и переживает перезапуск." +
            if (crash.isBlank()) "" else "\n\n— падения приложения —\n" + crash.takeLast(4000)
        val base = head + own + footer

        if (ShizukuInstall.state(this) != ShizukuInstall.State.READY) {
            logDialog(base)
            return
        }

        // -t bounds the output: the crash buffer keeps days of unrelated noise.
        val cmd = "logcat -b crash -d -t 200 2>/dev/null | tail -60"
        ShizukuInstall.runCommand(this, cmd) { crashes ->
            logDialog(base + "\n\n— падения (logcat -b crash) —\n" +
                crashes.ifBlank { "(пусто — падений не было)" })
        }
    }

    private fun logDialog(text: String) {
        AlertDialog.Builder(this, Theme.dialogRes(this@MainActivity))
            .setTitle("Лог")
            .setMessage(text)
            .setPositiveButton("Копировать") { _, _ -> copyToClipboard(text) }
            .setNeutralButton("Прислать") { _, _ -> sendLog(text) }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Uploads the log as a file through the gateway; the host can then read it. */
    private fun sendLog(text: String) {
        Toast.makeText(this, "Отправляю лог…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val sent = withContext(Dispatchers.IO) {
                // The open session — not the first row of the list. `file.attach` is
                // refused for a session this connection has not subscribed to, and
                // picking a row from the list never is (permission_denied, 8.3.4).
                val session = ChatFragment.currentSessionId ?: return@withContext null
                val encoded = android.util.Base64.encodeToString(
                    text.toByteArray(), android.util.Base64.NO_WRAP
                )
                val name = "hermes-log-" + System.currentTimeMillis() / 1000 + ".txt"
                api.attachFile(session, "data:text/plain;base64,$encoded", name)
                    ?.optString("path")?.takeIf { it.isNotEmpty() }
            }
            Toast.makeText(
                this@MainActivity,
                when {
                    sent == null -> "Не удалось отправить лог"
                    sent == "no-session" -> "Откройте любой сеанс и повторите"
                    else -> "Лог отправлен"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun requestShizuku() {
        ShizukuInstall.ensurePermission(this) { granted ->
            val message = if (granted) {
                "Доступ выдан — обновления пойдут без диалогов системы"
            } else {
                "Доступ не выдан. Разрешить можно в самом Shizuku: «Приложения с доступом» → Hermes"
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun askLogout() {
        Sheet.confirm(
            this,
            title = getString(R.string.logout) + "?",
            message = api.base,
            positive = getString(R.string.logout),
            danger = true
        ) {
            api.forget()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    // ── Updates and notifications ────────────────────────────────────────────

    private fun checkForUpdates(manual: Boolean) {
        scope.launch {
            val (info, code) = withContext(Dispatchers.IO) { UpdateChecker.fetch(api) }
            when {
                info != null -> UpdateChecker.offer(this@MainActivity, info, currentVersion())
                !manual -> Unit
                // Say which failure it was. "Не удалось проверить" covered an
                // expired session, a 302 to /login and a dead network alike.
                code == 302 || code == 401 || code == 403 -> AlertDialog.Builder(this@MainActivity, Theme.dialogRes(this@MainActivity))
                    .setTitle("Проверка обновлений")
                    .setMessage("Сервер не пустил: код $code, сеанс истёк.\n\nВыйди и войди заново — тогда проверка заработает.")
                    .setPositiveButton("Выйти") { _, _ -> askLogout() }
                    .setNegativeButton("Закрыть", null)
                    .show()
                code <= 0 -> Toast.makeText(
                    this@MainActivity, "Нет связи с сервером (${api.base})", Toast.LENGTH_LONG
                ).show()
                else -> AlertDialog.Builder(this@MainActivity, Theme.dialogRes(this@MainActivity))
                    .setTitle("Проверка обновлений")
                    .setMessage("Сервер ответил кодом $code, разобрать version.json не удалось.")
                    .setNegativeButton("Закрыть", null)
                    .show()
            }
        }
    }

    private fun currentVersion(): Int = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }

    private fun askNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        requestPermissions(
            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
            NOTIFICATION_PERMISSION_REQUEST
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_PERMISSION_REQUEST = 1002

        /** Kept for the notification tap intent: opening a session from the
         *  shade has to land in the chat, not on the list. */
        const val EXTRA_SESSION_ID = "ru.evgen.hermes.SESSION_ID"
        /** The widget's «Новый» button: open an empty composer, no session. */
        const val EXTRA_NEW_SESSION = "ru.evgen.hermes.NEW_SESSION"
    }
}
