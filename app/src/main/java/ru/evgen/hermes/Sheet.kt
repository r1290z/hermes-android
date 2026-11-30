package ru.evgen.hermes

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A bottom sheet that belongs to this app.
 *
 * Why not AlertDialog: the «…» menu has twelve entries and a plugin has a description
 * plus four actions. As a platform dialog that is a near-full-screen white slab with
 * stock spacing and stock typography — the one place in the app that stopped looking
 * like the app. A sheet is also the shape people expect on a phone: it comes from the
 * bottom, it has a grabber, and dismissing it is obvious.
 *
 * Rows are built in code rather than from a menu resource because each one may carry a
 * subtitle (a version, a state) and a destructive tint, and those vary per caller.
 */
object Sheet {

    /**
     * One row.
     *
     * @param subtitle small second line; empty hides it
     * @param danger tints the label with the app's error colour (delete, logout)
     * @param enabled false greys the row and ignores taps — a status row, not an action
     */
    data class Item(
        val label: String,
        val subtitle: String = "",
        val danger: Boolean = false,
        val enabled: Boolean = true,
        /** Four colours as a preview strip — how a theme row shows itself. */
        val swatch: IntArray? = null,
        val onClick: (() -> Unit)? = null
    )

    fun show(
        context: Context,
        title: String,
        items: List<Item>,
        subtitle: String = "",
        note: String = ""
    ) {
        val dialog = Dialog(context, Theme.sheetRes(context))
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_sheet, null, false)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.sheetTitle).text = title
        val subtitleView = view.findViewById<TextView>(R.id.sheetSubtitle)
        subtitleView.text = subtitle
        subtitleView.visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE

        val noteView = view.findViewById<TextView>(R.id.sheetNote)
        noteView.text = note
        noteView.visibility = if (note.isBlank()) View.GONE else View.VISIBLE

        val container = view.findViewById<LinearLayout>(R.id.sheetItems)
        for (item in items) container.addView(row(context, item) { dialog.dismiss() })

        view.findViewById<TextView>(R.id.sheetCancel).setOnClickListener { dialog.dismiss() }

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.setOnShowListener {
            // A twelve-entry menu must scroll, not grow past the screen. Measured after
            // layout, because before it the content has no height yet.
            val scroll = view.findViewById<ScrollView>(R.id.sheetScroll)
            view.post {
                val max = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
                if (scroll.height > max) {
                    scroll.layoutParams = scroll.layoutParams.apply { height = max }
                }
            }
        }
        dialog.show()
    }

    private fun row(context: Context, item: Item, dismiss: () -> Unit): View {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.VERTICAL
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        row.setBackgroundResource(R.drawable.bg_row)
        val padH = dp(context, 14)
        row.setPadding(padH, dp(context, 13), padH, dp(context, 13))

        // Swatch strip first, when the row represents a palette: a colour choice
        // shown as a name alone is a guess.
        item.swatch?.let { colours ->
            val strip = LinearLayout(context)
            strip.orientation = LinearLayout.HORIZONTAL
            strip.setPadding(0, 0, 0, dp(context, 7))
            for (colour in colours) {
                val chip = View(context)
                val lp = LinearLayout.LayoutParams(dp(context, 22), dp(context, 12))
                lp.marginEnd = dp(context, 4)
                chip.layoutParams = lp
                chip.setBackgroundColor(colour)
                strip.addView(chip)
            }
            row.addView(strip)
        }

        val label = TextView(context)
        label.text = item.label
        Theme.label(label)
        label.textSize = 16f
        label.setTextColor(
            Theme.color(context, 
                when {
                    !item.enabled -> R.attr.textSecondary
                    item.danger -> R.attr.errorColor
                    else -> R.attr.textPrimary
                }
            )
        )
        row.addView(label)

        if (item.subtitle.isNotBlank()) {
            val sub = TextView(context)
            sub.text = item.subtitle
            Theme.label(sub)
            sub.textSize = 12f
            sub.setTextColor(Theme.color(context, R.attr.textSecondary))
            sub.setPadding(0, dp(context, 2), 0, 0)
            row.addView(sub)
        }

        // A row without a handler is information, not an action: it must not look
        // pressable or dismiss the sheet on a stray tap.
        val action = item.onClick
        if (item.enabled && action != null) {
            row.isClickable = true
            row.setOnClickListener {
                dismiss()
                action()
            }
        }
        return row
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /**
     * A confirmation, in the same panel as everything else.
     *
     * AlertDialog could be themed, but the platform draws its own panel and its own
     * button bar — which is why the dialogs still looked foreign after the theme was
     * applied. Building it from the sheet gives the same surface, typography and
     * spacing as the rest of the app, with no platform styling left to fight.
     */
    fun confirm(
        context: Context,
        title: String,
        message: String = "",
        positive: String,
        negative: String = "Отмена",
        danger: Boolean = false,
        onYes: () -> Unit
    ) {
        show(
            context,
            title = title,
            note = message,
            items = listOf(
                Item(positive, danger = danger, onClick = onYes),
                Item(negative)
            )
        )
    }

    /** Information with one way out — a status panel, not a question. */
    fun info(context: Context, title: String, message: String) {
        show(context, title = title, note = message, items = listOf(Item("Закрыть")))
    }
}
