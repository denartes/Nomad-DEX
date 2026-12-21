package com.denartes.nomad.dex

import android.content.Context
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object AdbDiagnostics {
    private const val PREFERENCES = "adb_diagnostics"
    private const val SETTINGS = "diagnostic_settings"
    private const val VERBOSE = "verbose"
    private const val MAX_EVENTS = 500
    private const val MAX_CHARS = 60_000
    private const val MAX_EVENT_CHARS = 8_000
    private const val OLD_MAX_EVENTS = 200
    private const val MAX_STORED_EVENTS = 5_000
    private val writer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "NomadDEX-diagnostics").apply { isDaemon = true }
    }
    private var events: ArrayDeque<String>? = null
    private var totalChars = 0
    private var writeScheduled = false

    private fun history(context: Context): ArrayDeque<String> {
        events?.let { return it }
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val capacity = preferences.getInt("capacity", OLD_MAX_EVENTS).coerceIn(1, MAX_STORED_EVENTS)
        val count = preferences.getInt("count", 0).coerceIn(0, capacity)
        val next = preferences.getInt("next", 0).coerceIn(0, capacity - 1)
        val first = if (count == capacity) next else 0
        return ArrayDeque<String>().also { history ->
            for (offset in 0 until count) {
                preferences.getString("event_${(first + offset) % capacity}", null)?.let {
                    val sanitized = redactDiagnosticTokens(it)
                    history.addLast(sanitized)
                    totalChars += sanitized.length
                }
            }
            while (history.size > MAX_EVENTS || totalChars > MAX_CHARS) {
                totalChars -= history.removeFirst().length
            }
            events = history
        }
    }

    @Synchronized
    fun record(context: Context, message: String) {
        val appContext = context.applicationContext
        val history = history(appContext)
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val entry = "$timestamp ${redactDiagnosticTokens(message).take(MAX_EVENT_CHARS)}"
        while (history.size >= MAX_EVENTS || totalChars + entry.length > MAX_CHARS) {
            totalChars -= history.removeFirst().length
        }
        history.addLast(entry)
        totalChars += entry.length
        if (!writeScheduled) {
            writeScheduled = true
            writer.schedule({ persist(appContext) }, 1, TimeUnit.SECONDS)
        }
    }

    fun recordVerbose(context: Context, message: String) {
        if (verboseEnabled(context)) record(context, message)
    }

    fun verboseEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
            .getBoolean(VERBOSE, false)

    fun setVerboseEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean(VERBOSE, enabled).apply()
    }

    @Synchronized
    fun clear(context: Context) {
        events = ArrayDeque()
        totalChars = 0
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().clear().apply()
        writeScheduled = false
    }

    @Synchronized
    private fun persist(context: Context) {
        val history = history(context)
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        history.forEachIndexed { index, event -> editor.putString("event_$index", event) }
        editor.putInt("next", history.size % MAX_EVENTS)
            .putInt("count", history.size)
            .putInt("capacity", MAX_EVENTS)
            .apply()
        writeScheduled = false
    }

    @Synchronized
    fun read(context: Context): List<String> = history(context).toList()
}
