package ru.evgen.hermes

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * The emoji grid: one flat list of the chosen group's emoji, eight columns.
 *
 * The catalog lives in [Emoji] as data; this class only draws it. Cells are
 * plain TextViews — emoji are text, and a bitmap set would be a font away from
 * being wrong on the next Android release.
 */
class EmojiAdapter(private val onPick: (String) -> Unit) :
    RecyclerView.Adapter<EmojiAdapter.Cell>() {

    private var items: List<String> = emptyList()

    fun submit(next: List<String>) {
        items = next
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell {
        val side = (parent.resources.displayMetrics.density * 44).toInt()
        val view = TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(side, side)
            gravity = Gravity.CENTER
            textSize = 22f
            isClickable = true
            // A ripple needs a background; the app's own chip is the one that
            // respects every palette (bg_chip reads ?attr/cardBg).
            setBackgroundResource(R.drawable.bg_chip)
        }
        return Cell(view)
    }

    override fun onBindViewHolder(holder: Cell, position: Int) {
        val emoji = items[position]
        holder.text.text = emoji
        holder.text.setOnClickListener { onPick(emoji) }
    }

    class Cell(val text: TextView) : RecyclerView.ViewHolder(text)
}

/**
 * The group strip above the grid: «Смайлы», «Люди», … as tappable labels.
 *
 * Built in code from the same [Emoji] data the grid uses — one source, so a chip
 * cannot name a group that does not exist.
 */
class EmojiGroups(
    private val container: android.widget.LinearLayout,
    private val onGroup: (Emoji.Group) -> Unit
) {
    private var selected = 0

    fun build() {
        container.removeAllViews()
        val gap = (4 * container.resources.displayMetrics.density).toInt()
        Emoji.groups.forEachIndexed { index, group ->
            val chip = TextView(container.context).apply {
                text = group.label
                textSize = 12f
                setPadding(20, 8, 20, 8)
                isClickable = true
                setOnClickListener {
                    select(index)
                    onGroup(group)
                }
            }
            chip.layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap }
            container.addView(chip)
        }
        select(0)
    }

    private fun select(index: Int) {
        selected = index
        for (i in 0 until container.childCount) {
            val chip = container.getChildAt(i) as? TextView ?: continue
            val active = i == index
            chip.setTextColor(
                Theme.color(
                    container.context,
                    if (active) R.attr.accentColor else R.attr.textSecondary
                )
            )
            chip.setBackgroundResource(if (active) R.drawable.bg_tab_selected else 0)
            if (!active) chip.background = null
        }
    }

    fun current(): Emoji.Group = Emoji.groups[selected.coerceIn(0, Emoji.groups.size - 1)]
}
