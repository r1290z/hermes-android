package ru.evgen.hermes

import android.content.Context

/**
 * «Лёгкий режим»: only two screens, the session list and the open chat.
 *
 * The widgets page is a dashboard: six tiles over host stats, spend and update
 * state. It is the right first screen for someone who opens the app to look at
 * the machine, and pure noise for someone who opens it to talk. The switch turns
 * the pager into two pages instead of three, so nothing has to be swiped past.
 *
 * Off by default: a layout change nobody asked for is a bug, not a feature.
 */
object LightMode {

    private const val PREFS = "HermesLightMode"
    private const val KEY_ENABLED = "enabled"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, on).apply()
    }

    /** How many pages the shell shows: 2 in light mode, 3 otherwise. */
    fun pageCount(context: Context): Int = if (enabled(context)) 2 else 3

    /** Page index of the session list. */
    fun sessionsPage(context: Context): Int = if (enabled(context)) 0 else 1

    /** Page index of the chat. */
    fun chatPage(context: Context): Int = pageCount(context) - 1
}
