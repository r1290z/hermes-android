package ru.evgen.hermes

import android.content.Context
import java.util.UUID

/**
 * Local state of the phone-side bridge.
 *
 * Off by default, for the same reason the background watch is: a foreground
 * service that misbehaves takes the process down with it, and nobody who never
 * asked for a remote shell should be exposed to that. The device id is created
 * once and kept — the host keys the whole queue on it, so a new id would look
 * like a new phone and strand commands queued for the old one.
 *
 * The deadline is the "на время" mode: 0 means "until switched off", anything
 * else is an absolute wall-clock stop the service enforces itself, because a
 * timer that only lives in the UI stops working the moment the UI is gone.
 */
object BridgePrefs {

    private const val PREFS = "HermesBridge"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEADLINE = "deadline_ms"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, on).apply()
    }

    /** Turns the bridge on with an optional time limit in minutes (0 = no limit). */
    fun enable(context: Context, minutes: Int) {
        val deadline = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, true)
            .putLong(KEY_DEADLINE, deadline)
            .apply()
    }

    fun deadline(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_DEADLINE, 0L)

    fun clearDeadline(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_DEADLINE).apply()
    }

    fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (existing != null) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }
}
