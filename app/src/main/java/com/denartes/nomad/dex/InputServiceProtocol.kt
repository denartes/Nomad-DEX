package com.denartes.nomad.dex

import java.io.BufferedReader

object InputServiceProtocol {
    const val PING = "PING"
    const val PONG = "PONG"

    fun ready(displayId: Int): String {
        require(displayId > 0)
        return "READY:$displayId"
    }

    fun isReady(response: String?, displayId: Int): Boolean =
        response == ready(displayId)

    fun sendStartup(
        displayId: Int,
        status: String,
        diagnostics: List<String>,
        sendReady: (String) -> Unit,
        report: (String) -> Unit
    ) {
        sendReady(ready(displayId))
        report(status)
        diagnostics.forEach(report)
    }

    fun awaitReady(reader: BufferedReader, displayId: Int, onDiagnostic: (String) -> Unit) {
        repeat(128) {
            val line = reader.readLine() ?: error("Input service closed before READY.")
            if (isReady(line, displayId)) return
            check(line.startsWith("INPUT: ") &&
                !line.startsWith("INPUT: Input injector initialization failed") &&
                !line.startsWith("INPUT: Input service stopped")
            ) { "Input service readiness failed: $line" }
            onDiagnostic(line)
        }
        error("Input service sent too many diagnostics before READY.")
    }

    fun reportedBackend(message: String): MouseInputBackend? {
        val status = when {
            message.startsWith("INPUT: Mouse input backend requested=") ->
                message.substringAfter(" active=", "").substringBefore(';').substringBefore(' ')
            message.startsWith("INPUT: Mouse input backend changed active=") ->
                message.substringAfter("active=").substringBefore(' ')
            else -> return null
        }
        return MouseInputBackend.entries.firstOrNull { it.wireValue == status }
    }
}

enum class MouseInputBackend(val wireValue: String) {
    MOTION("MOTION"),
    UHID_AUTO("UHID_AUTO");

    companion object {
        fun sessionDefault(forceMotionFallback: Boolean): MouseInputBackend =
            if (forceMotionFallback) MOTION else UHID_AUTO

        fun fromWire(value: String?): MouseInputBackend =
            entries.firstOrNull { it.wireValue == value }
                ?: error("Unsupported mouse input backend.")
    }
}
