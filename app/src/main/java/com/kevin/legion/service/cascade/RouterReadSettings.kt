package com.kevin.legion.service.cascade

import android.content.Context

/**
 * The switch for router-run reads on the phone loop ([RouterReads]): on by default, read at each turn.
 * Settings > Assistant has its row; the adb door (`TestTurnProvider`, shell or root only) sets the same one:
 *
 * `adb shell content call --uri content://com.kevin.legion.testturn --method router_reads --arg on|off|status`
 */
object RouterReadSettings {
    private const val PREFS = "router_reads"
    private const val KEY_ON = "on"
    const val ADB_METHOD = "router_reads"

    fun on(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    fun setOn(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ON, on).apply()
    }

    /** The door's `router_reads` method: `on` and `off` set it, anything else reads it. */
    fun fromAdb(context: Context, arg: String?): Map<String, Any> {
        when (arg?.trim()?.lowercase()) {
            "on" -> setOn(context, true)
            "off" -> setOn(context, false)
        }
        return mapOf("ok" to true, "router_reads" to on(context))
    }
}
