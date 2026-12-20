package com.denartes.nomad.dex

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AdbDiagnostics {
    private const val PREFERENCES = "adb_diagnostics"
    private const val MAX_EVENTS = 200

    @Synchronized
    fun record(context: Context, message: String) {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val index = preferences.getInt("next", 0)
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        preferences.edit()
            .putString("event_$index", "$timestamp $message")
            .putInt("next", (index + 1) % MAX_EVENTS)
            .putInt("count", (preferences.getInt("count", 0) + 1).coerceAtMost(MAX_EVENTS))
            .apply()
    }

    fun read(context: Context): List<String> {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val count = preferences.getInt("count", 0)
        val next = preferences.getInt("next", 0)
        val first = if (count == MAX_EVENTS) next else 0
        return (0 until count).mapNotNull { offset ->
            preferences.getString("event_${(first + offset) % MAX_EVENTS}", null)
        }
    }
}
