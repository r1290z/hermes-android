package ru.evgen.hermes

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * The emoji picker for the composer.
 *
 * Built in code, not in a layout: the grid and the group strip are both fed from
 * [Emoji], and a layout would only repeat that data in XML. It hangs off the
 * composer as a collapsible panel — the way Telegram does it — so the keyboard
 * and the grid never fight for the screen: opening one closes the other.
 *
 * The panel is a plain [LinearLayout] that the chat fragment inserts above the
 * input row. It is created once per view and toggled by visibility, because
 * rebuilding 1906 TextViews on every tap would be visible.
 */
class EmojiPanel(
    private val context: Context,
    private val onPick: (String) -> Unit
) : LinearLayout(context) {

    private val grid: RecyclerView
    private val gridAdapter: EmojiAdapter

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.color(context, R.attr.cardBg))
        val pad = (8 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)

        // Group strip first: it decides what the grid shows, so it reads as the
        // header of this panel rather than a footer under a wall of emoji.
        val strip = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        val scroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(
                strip,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        addView(scroll)

        gridAdapter = EmojiAdapter { emoji -> onPick(emoji) }
        grid = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, 8)
            adapter = gridAdapter
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply {
                weight = 1f
                topMargin = pad
            }
            setPadding(0, 0, 0, 0)
            clipToPadding = false
        }
        addView(grid)

        val groups = EmojiGroups(strip) { group -> gridAdapter.submit(group.emojis) }
        groups.build()
        gridAdapter.submit(groups.current().emojis)
    }

    companion object {
        /** The panel's fixed height: about half a screen of emoji, so the
         *  transcript above it still shows the last message. */
        const val HEIGHT_DP = 260
    }
}
