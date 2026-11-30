package ru.evgen.hermes

import android.app.Activity
import android.content.Context
import android.content.res.Resources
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

    private const val PREFS = "hermes_theme"
    private const val KEY = "palette"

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
        activity.setTheme(current(activity).style)
    }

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

    /** Kept for the call sites that only need resources-independent picking. */
    fun colorOrDefault(context: Context, attr: Int, fallback: Int): Int {
        val c = color(context, attr)
        return if (c == 0) fallback else c
    }

    @Suppress("unused")
    private fun unusedResources(context: Context): Resources = context.resources
}
