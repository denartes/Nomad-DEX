package com.denartes.nomad.dex.privileged

import java.util.concurrent.TimeUnit

internal object WindowFocusDiagnostics {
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
        val process = ProcessBuilder("/system/bin/dumpsys", "window", "displays")
            .redirectErrorStream(true).start()
        val lines = mutableListOf<String>()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().useLines { input ->
                    input.forEach { line ->
                        if (relevant(line)) synchronized(lines) {
                            if (lines.size < 100) lines.add(line.trim().take(500))
                        }
                    }
                }
            }
        }, "NomadDEX-focus-reader").apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return listOf("Window focus unavailable: dumpsys timed out")
            }
            reader.join(1000)
            if (reader.isAlive) return listOf("Window focus unavailable: incomplete dumpsys output")
            if (process.exitValue() != 0) return listOf("Window focus unavailable: dumpsys exit=${process.exitValue()}")
            return synchronized(lines) {
                lines.toList().ifEmpty { listOf("Window focus unavailable: no recognizable focus fields") }
            }
        } finally {
            process.destroy()
        }
    }
}
