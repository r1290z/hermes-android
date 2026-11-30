package ru.evgen.hermes

import android.app.Activity
import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue

/**
 * The app's palettes.
 *
 * Three, taken from Oma Launcher's own TOML themes — the hex values are theirs:
 * `ristretto`, `tokyo-night`, `catppuccin-latte`. Each is a style in themes.xml that
 * sets fifteen `?attr/…` colours, and every surface in the app draws from those
 * attributes. So a palette is a style swap, not a rewrite of 200 layouts.
 *
 * [apply] must run in every Activity **before** `setContentView`: a theme set after
 * a view is inflated changes nothing, because the colours were already resolved.
 */
object Theme {

    enum class Palette(
        val id: String,
        val label: String,
        val style: Int,
        val dialog: Int,
        val sheet: Int,
        /** Static drawables for RemoteViews: resolved in the launcher's process, so
         *  they cannot use theme attributes and are duplicated per palette. */
        val widgetBg: Int,
        val widgetDot: Int,
        /** For the swatch strip in the picker: background, card, accent, text. */
        val swatch: IntArray
    ) {
        RISTRETTO(
            "ristretto", "Ristretto",
            R.style.Theme_Hermes_Palette_Ristretto,
            R.style.Theme_Hermes_Dialog_Ristretto,
            R.style.Theme_Hermes_Sheet_Ristretto,
            R.drawable.bg_widget_ristretto, R.drawable.dot_widget_ristretto,
            intArrayOf(0xFF211B1B.toInt(), 0xFF2C2525.toInt(), 0xFFF38D70.toInt(), 0xFFE6D9DB.toInt())
        ),
        TOKYO_NIGHT(
            "tokyo", "Tokyo Night",
            R.style.Theme_Hermes_Palette_TokyoNight,
            R.style.Theme_Hermes_Dialog_TokyoNight,
            R.style.Theme_Hermes_Sheet_TokyoNight,
            R.drawable.bg_widget_tokyo, R.drawable.dot_widget_tokyo,
            intArrayOf(0xFF1A1B26.toInt(), 0xFF1F2335.toInt(), 0xFF7AA2F7.toInt(), 0xFFC0CAF5.toInt())
        ),
        LATTE(
            "latte", "Catppuccin Latte",
            R.style.Theme_Hermes_Palette_Latte,
            R.style.Theme_Hermes_Dialog_Latte,
            R.style.Theme_Hermes_Sheet_Latte,
            R.drawable.bg_widget_latte, R.drawable.dot_widget_latte,
            intArrayOf(0xFFE6E9EF.toInt(), 0xFFFFFFFF.toInt(), 0xFF1E66F5.toInt(), 0xFF4C4F69.toInt())
        );

        /** System light/dark picks a palette rather than inventing a fourth. */
        val light: Boolean get() = this == LATTE
    }

    /**
     * How the app draws itself, independently of the colours.
     *
     * Oma keeps these apart too (style.toml vs theme.toml), and it is the right split:
     * «Omarchy ricing» is a look — sharp corners, hairline outlines, monospaced labels —
     * and it should work over any palette, not be a fourth palette.
     */
    enum class Look(
        val id: String,
        val label: String,
        val hint: String,
        val style: Int
    ) {
        CLEAN("clean", "Чистый", "ровные карточки, без рамок", 0),
        RICING("ricing", "Omarchy", "резкие углы, обводка, моноширинный", R.style.Theme_Hermes_Look_Ricing);

        companion object {
            fun of(id: String?): Look = values().firstOrNull { it.id == id } ?: CLEAN
        }
    }

    private const val PREFS = "hermes_theme"
    private const val KEY = "palette"
    private const val KEY_LOOK = "look"

    /** One themed context per palette, so resolving a colour allocates nothing. */
    private val themed = HashMap<Palette, Context>()

    private fun paletteContext(context: Context): Context = synchronized(themed) {
        val palette = current(context)
        themed.getOrPut(palette) {
            android.view.ContextThemeWrapper(context.applicationContext, palette.style)
        }
    }

    /**
     * The chosen palette, or — when the user never chose — the one that matches the
     * system: light → Latte, dark → Ristretto. Following the system by default is the
     * behaviour the previous `values-night` folder gave, kept because a phone set to
     * light should not open a dark app unasked.
     */
    fun current(context: Context): Palette {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
        saved?.let { id -> Palette.values().firstOrNull { it.id == id }?.let { return it } }
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return if (night) Palette.RISTRETTO else Palette.LATTE
    }

    /** True when the user picked a palette by hand (the picker shows a tick). */
    fun isChosen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) != null

    fun choose(context: Context, palette: Palette) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, palette.id).apply()
    }

    /** Back to following the system. */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY).apply()
    }

    /**
     * Applies the palette to an Activity. Call before `setContentView`.
     *
     * The dialog theme is applied too: a dialog is a separate window whose `?attr/…`
     * resolves against its own theme, so it needs the matching variant or it falls
     * back to platform Material — exactly the bug that made "the dialogs look foreign"
     * survive one round of fixing.
     */
    fun apply(activity: Activity) {
        // Only the window theme. Applying the DIALOG theme here as an overlay was a
        // bug with a very visible symptom: a dialog theme carries
        // `windowIsFloating=true` and a 78% minimum width, so the activity itself
        // became a floating, inset window — "окно больше не во весь экран". Dialogs
        // get their palette from [dialogRes] at the point they are built.
        val palette = runCatching { current(activity) }.getOrElse {
            Diag.log("theme", "палитра не прочиталась: ${it.javaClass.simpleName}")
            Palette.RISTRETTO
        }
        val look = runCatching { currentLook(activity) }.getOrElse {
            Diag.log("theme", "рисовка не прочиталась: ${it.javaClass.simpleName}")
            Look.CLEAN
        }
        // A theme that fails to apply must never cost the user the app — and it must
        // never be silent. First try the chosen palette + look; on any failure fall
        // back to the plain palette and forget the look, so the next start is clean
        // instead of crashing again in the same place.
        val applied = runCatching {
            activity.setTheme(palette.style)
            if (look.style != 0) activity.theme.applyStyle(look.style, true)
        }
        if (applied.isFailure) {
            val e = applied.exceptionOrNull()
            Diag.log(
                "theme",
                "тема не применилась (${palette.id}/${look.id}): " +
                    "${e?.javaClass?.simpleName}: ${e?.message}"
            )
            runCatching {
                activity.setTheme(Palette.RISTRETTO.style)
                if (look.id != Look.CLEAN.id) clearLook(activity)
            }.onFailure {
                Diag.log("theme", "даже базовая тема не встала: ${it.javaClass.simpleName}")
            }
        }
    }

    /** Forgets the look, keeping the palette: the escape hatch after a bad apply. */
    fun clearLook(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_LOOK).apply()
    }

    /** The chosen look, defaulting to the flat one. */
    fun currentLook(context: Context): Look = Look.of(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LOOK, null)
    )

    fun chooseLook(context: Context, look: Look) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOOK, look.id).apply()
    }

    /**
     * Styles a label built in code: monospaced and lowercase in the ricing look.
     *
     * Call AFTER the text is set — lowercasing is applied to what is there. Layout
     * labels get the same treatment from `android:fontFamily="?attr/labelFont"`; this
     * is the path for rows, chips and headers created at runtime, which would
     * otherwise stay in the sans face while the rest of the screen turned into a HUD.
     */
    fun label(view: android.widget.TextView) {
        val context = view.context
        view.typeface = labelFont(context)
        if (labelsLowercase(context)) view.text = view.text.toString().lowercase()
    }

    /**
     * A label font for views built in code.
     *
     * Layouts get it from `android:fontFamily="?attr/labelFont"`, but rows, chips and
     * panel headers are built in Kotlin — without this they would stay in the sans
     * face while the rest of the screen turned monospaced, which looks like a bug.
     */
    fun labelFont(context: Context): android.graphics.Typeface =
        if (currentLook(context) == Look.RICING) android.graphics.Typeface.MONOSPACE
        else android.graphics.Typeface.DEFAULT

    /** True when labels are meant to read as a console: lowercase, monospaced. */
    fun labelsLowercase(context: Context): Boolean =
        currentLook(context) == Look.RICING

    /** The dialog style for the current palette (for `AlertDialog.Builder(ctx, …)`). */
    fun dialogRes(context: Context): Int = current(context).dialog

    /** The sheet style for the current palette (for `Dialog(ctx, …)` in Sheet). */
    fun sheetRes(context: Context): Int = current(context).sheet

    /**
     * One colour from the current theme.
     *
     * Used where code needs an `Int` (paint, tint, a programmatically built view) —
     * those cannot take `?attr/…` from a layout.
     */
    fun color(context: Context, attr: Int): Int {
        val value = TypedValue()
        // Resolve against the PALETTE's theme, not whatever theme the caller happens
        // to carry. An adapter, a service or a widget holds a plain application
        // context whose theme is the manifest default — resolving there would pin
        // every programmatic colour to Ristretto no matter what the user chose.
        val source = paletteContext(context)
        if (!source.theme.resolveAttribute(attr, value, true)) return 0
        return if (value.resourceId != 0) {
            runCatching { source.resources.getColor(value.resourceId, source.theme) }
                .getOrDefault(value.data)
        } else {
            value.data
        }
    }

    /**
     * The same, as a drawable.
     *
     * A `?attr/` colour is not itself a Drawable, and `resources.getDrawable(R.color.x)`
     * cannot see the theme at all — that call is what made the tab chips on
     * «Возможности» come out platform-transparent.
     */
    fun drawable(context: Context, attr: Int): Drawable =
        android.graphics.drawable.ColorDrawable(color(context, attr))

}
