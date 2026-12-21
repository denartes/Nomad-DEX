package com.denartes.nomad.dex.privileged

import java.util.concurrent.TimeUnit

internal object WindowFocusDiagnostics {
    data class CompositionSnapshot(
        val windowDetails: List<String>,
        val layers: List<String>,
        val compositionDetails: List<String>
    )

    fun relevant(line: String): Boolean {
        val text = line.trim()
        return text.startsWith("Display: mDisplayId=") ||
            text.startsWith("DisplayContent{") ||
            text.contains("mCurrentFocus") ||
            text.contains("mFocusedWindow") ||
            text.contains("mFocusedApp") ||
            text.contains("mTopFocusedDisplayId")
    }

    fun snapshot(): List<String> {
        return commandLines(
            listOf("/system/bin/dumpsys", "window", "displays"),
            ::relevant,
            "window"
        )
    }

    fun compositionSnapshot(): CompositionSnapshot {
        val layers = commandLines(
            listOf("/system/bin/dumpsys", "SurfaceFlinger", "--list"),
            { true },
            "SurfaceFlinger"
        )
        val details = commandLines(
            listOf("/system/bin/dumpsys", "SurfaceFlinger"),
            ::relevantComposition,
            "SurfaceFlinger composition"
        )
        return CompositionSnapshot(snapshot(), layers, details)
    }

    fun relevantComposition(line: String): Boolean {
        val text = line.trim()
        return text.startsWith("Display ") ||
            text.startsWith("DisplayDevice") ||
            text.startsWith("Layer ") ||
            text.startsWith("+ Layer") ||
            text.contains("visibleRegion") ||
            text.contains("isVisible") ||
            text.contains("compositionType", ignoreCase = true) ||
            text.contains("mDisplayId") ||
            text.contains("displayId=") ||
            text.contains("activeBuffer") ||
            text.contains("BufferQueue")
    }

    private fun commandLines(command: List<String>, include: (String) -> Boolean, label: String): List<String> {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (failure: Throwable) {
            return listOf("$label unavailable: ${failure.javaClass.simpleName}")
        }
        val lines = mutableListOf<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().useLines { input ->
                    input.forEach { line ->
                        if (include(line)) synchronized(lines) {
                            if (lines.size < 1000) lines.add(line.trim().take(500))
                        }
                    }
                }
            }
        }, "NomadDEX-$label-reader").apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return listOf("$label unavailable: dumpsys timed out")
            }
            reader.join(1000)
            if (reader.isAlive) return listOf("$label unavailable: incomplete dumpsys output")
            if (process.exitValue() != 0) return listOf("$label unavailable: dumpsys exit=${process.exitValue()}")
            return synchronized(lines) {
                lines.toList().ifEmpty { listOf("$label: no matching data") }
            }
        } finally {
            process.destroy()
        }
    }
}
