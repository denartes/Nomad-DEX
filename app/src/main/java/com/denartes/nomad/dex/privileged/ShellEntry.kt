package com.denartes.nomad.dex.privileged

import android.os.Build
import com.denartes.nomad.dex.DisplayDiscovery
import com.denartes.nomad.dex.MouseInputBackend
import java.io.BufferedReader
import java.io.PrintWriter
import java.io.StringWriter
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Entry point launched by the user's paired ADB shell with app_process.
 * The line protocol accepts a fixed allowlist; it does not expose a general shell.
 */
object ShellEntry {
    @JvmStatic
    fun main(args: Array<String>) {
        val service = try {
            ShellEnvironment.apply()
            check(Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                "Samsung DeX is available only on supported Samsung firmware."
            }
            check(runCatching { Class.forName("android.hardware.display.SemWifiDisplayConfig\$Builder") }.isSuccess) {
                "Samsung Wireless DeX APIs are not present on this firmware."
            }
            ShellDexService()
        } catch (failure: Throwable) {
            System.err.println(stackTrace(failure))
            respond("READY", "ERROR", diagnostic(failure))
            throw failure
        }
        respond("READY", "OK", "Shell service ready.")
        val input = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
        try {
            while (true) {
                val line = input.readLine() ?: break
                val id = line.substringBefore(':').toLongOrNull() ?: continue
                val operation = line.substringAfter(':', "")
                try {
                    val command = operation.split(':')
                    val started = android.os.SystemClock.uptimeMillis()
                    System.err.println("Nomad DEX shell request id=$id operation=${command.first()} started=$started")
                    val result = when (command.first()) {
                        "START" -> service.start(
                            command.getOrNull(1)?.toIntOrNull() ?: 0,
                            command.getOrNull(2)?.toIntOrNull() ?: 0
                        )
                        "STOP" -> {
                            service.stop()
                            "stopped"
                        }
                        "STREAM" -> service.startStream(
                            MouseInputBackend.fromWire(command.getOrNull(1) ?: MouseInputBackend.MOTION.wireValue)
                        )
                        "LIST" -> service.list()
                        "CAPTURE" -> {
                            require(command.size == 4) { "Invalid display capture request." }
                            val displayId = command[1].toIntOrNull()
                                ?: error("Invalid display capture ID.")
                            val port = command[2].toIntOrNull()
                                ?: error("Invalid display capture port.")
                            val token = command[3]
                            "CAPTURED|${service.captureDisplayScreenshot(displayId, port, token)}"
                        }
                        "QUIT" -> {
                            service.stop()
                            respond(id, "OK", "stopped")
                            return
                        }
                        else -> error("Unsupported privileged operation.")
                    }
                    System.err.println("Nomad DEX shell request id=$id operation=${command.first()} completed elapsedMs=${android.os.SystemClock.uptimeMillis() - started}")
                    respond(id, "OK", result)
                } catch (failure: Throwable) {
                    System.err.println("Nomad DEX request ${operation.substringBefore(':')} failed:\n${stackTrace(failure)}")
                    respond(id, "ERROR", diagnostic(failure))
                }
            }
        } catch (failure: Throwable) {
            System.err.println("Nomad DEX shell protocol failed:\n${stackTrace(failure)}")
            throw failure
        } finally {
            try {
                service.stop()
            } catch (failure: Throwable) {
                System.err.println("Nomad DEX service shutdown failed:\n${stackTrace(failure)}")
                throw failure
            }
        }
    }

    private fun respond(id: Long, status: String, message: String) {
        respond(id.toString(), status, message)
    }

    private fun respond(id: String, status: String, message: String) {
        val safeMessage = message.replace('\n', ' ').replace('\r', ' ').replace(':', ';')
        println("NOMADDEX:$id:$status:$safeMessage")
        System.out.flush()
    }

    private fun diagnostic(failure: Throwable): String =
        generateSequence(failure) { it.cause }
            .mapNotNull { it.message?.takeIf(String::isNotBlank) }
            .joinToString(" <- ")
            .ifBlank { failure.javaClass.name }

    private fun stackTrace(failure: Throwable): String =
        StringWriter().also { writer -> failure.printStackTrace(PrintWriter(writer)) }.toString()

    private class ShellDexService {
        private val displayManager = SamsungDisplayManager()
        private val activator = LoopbackDexActivator(displayManager)
        private var desktopDisplayId = -1
        private var originalResolution: Pair<Int, Int>? = null
        private var streamer: RemoteDisplayStreamer? = null

        @Synchronized
        fun start(requestedWidth: Int, requestedHeight: Int): String {
            if (desktopDisplayId > 0) return desktopInfo(desktopDisplayId)
            val existingIds = displayManager.displays().map { it.id }.toSet()
            activator.activate()
            try {
                val deadline = System.currentTimeMillis() + 15_000
                while (System.currentTimeMillis() < deadline) {
                    val displays = displayManager.displays()
                    val receiver = displays.singleOrNull {
                        it.name.contains("scrcpydex", true) ||
                            it.name.contains("wireless receiver", true)
                    }
                    val newDisplays = displays.filter { it.id !in existingIds }
                    val desktop = if (receiver != null) {
                        DisplayDiscovery.namedDexDesktopCandidate(displays)
                            ?: DisplayDiscovery.desktopCandidateMatchingReceiver(displays, receiver)
                            ?: DisplayDiscovery.desktopCandidate(newDisplays)
                    } else null
                    if (desktop != null) {
                        desktopDisplayId = desktop.id
                        val requested = requestedWidth > 0 && requestedHeight > 0
                        if (requested && (desktop.width != requestedWidth || desktop.height != requestedHeight)) {
                            originalResolution = desktop.width to desktop.height
                            resizeDisplay(desktop.id, requestedWidth, requestedHeight)
                        }
                        val current = displayManager.displays().singleOrNull { it.id == desktop.id }
                            ?: error("The DeX desktop display disappeared after resolution update.")
                        return "${current.id}|${current.width}|${current.height}"
                    }
                    Thread.sleep(250)
                }
                error("DeX activated, but no unique non-primary desktop display was identified.")
            } catch (failure: Throwable) {
                restoreResolution()
                desktopDisplayId = -1
                activator.stop()
                throw failure
            }
        }

        @Synchronized
        fun stop() {
            System.err.println("Nomad DEX session cleanup requested display=$desktopDisplayId")
            streamer?.stop()
            streamer = null
            restoreResolution()
            desktopDisplayId = -1
            activator.stop()
        }

        @Synchronized
        fun startStream(mouseBackend: MouseInputBackend): String {
            check(desktopDisplayId > 0) { "Start the DeX session before opening its viewer." }
            val display = displayManager.displays().singleOrNull { it.id == desktopDisplayId }
                ?: error("The active DeX desktop display disappeared.")
            val next = streamer ?: RemoteDisplayStreamer(
                displayManager, display.id, display.width, display.height, mouseBackend
            ).also { streamer = it }
            System.err.println(
                "Nomad DEX stream endpoints display=${display.id} videoPort=${next.port} " +
                    "inputPort=${next.inputPort} requested=$mouseBackend active=${next.mouseBackendName}"
            )
            val response = "${next.port}|${next.token}|${display.width}|${display.height}|${next.inputPort}"
            return if (next.mouseBackendName == MouseInputBackend.MOTION.wireValue) {
                response
            } else {
                "$response|${next.mouseBackendName}"
            }
        }

        fun list(): String = displayManager.displays().joinToString(";") {
            "${it.id},${it.name.replace(';', ' ')},${it.width}x${it.height}"
        }

        fun captureDisplayScreenshot(displayId: Int, port: Int, token: String): Long {
            check(desktopDisplayId == displayId && desktopDisplayId > 0) {
                "The requested DeX display is not the active session display."
            }
            require(port in 1..65535 && token.matches(Regex("[a-f0-9]{64}"))) {
                "Invalid screenshot receiver."
            }
            val screenshot = ProcessBuilder(
                "/system/bin/screencap",
                "-d",
                displayId.toString(),
                "-p"
            ).start()
            val errors = StringBuilder()
            val errorReader = Thread({
                runCatching {
                    screenshot.errorStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(errors) {
                                if (errors.length < 2048) errors.append(line.take(512)).append('\n')
                            }
                        }
                    }
                }
            }, "NomadDEX-screenshot-errors").apply { isDaemon = true; start() }
            var bytes = 0L
            try {
                Socket().use { socket ->
                    socket.connect(
                        java.net.InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port),
                        5_000
                    )
                    socket.soTimeout = SCREENSHOT_TIMEOUT_MS
                    val output = socket.getOutputStream()
                    output.write((token + "\n").toByteArray(Charsets.US_ASCII))
                    val buffer = ByteArray(32 * 1024)
                    screenshot.inputStream.use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            check(bytes <= MAX_SCREENSHOT_BYTES) {
                                "DeX screenshot exceeded the $MAX_SCREENSHOT_BYTES-byte limit."
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                    output.flush()
                    check(screenshot.waitFor(SCREENSHOT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)) {
                        "Timed out capturing the DeX display."
                    }
                    errorReader.join(1_000)
                    check(screenshot.exitValue() == 0) {
                        "Could not capture DeX display: ${synchronized(errors) { errors.toString().trim() }}"
                    }
                }
            } catch (failure: Throwable) {
                screenshot.destroyForcibly()
                throw failure
            } finally {
                if (screenshot.isAlive) screenshot.destroyForcibly()
            }
            check(bytes >= 24) { "DeX screenshot was empty." }
            return bytes
        }

        private fun desktopInfo(id: Int): String {
            val display = displayManager.displays().singleOrNull { it.id == id }
                ?: error("The active DeX desktop display disappeared.")
            return "${display.id}|${display.width}|${display.height}"
        }

        private fun resizeDisplay(id: Int, width: Int, height: Int) {
            val applied = DisplayResolutionApplier().apply(
                isApplied = {
                    val display = displayManager.displays().singleOrNull { it.id == id }
                    display?.width == width && display.height == height
                },
                request = {
                    val process = ProcessBuilder("wm", "size", "${width}x$height", "-d", id.toString())
                        .redirectErrorStream(true)
                        .start()
                    if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                        process.destroyForcibly()
                        error("Timed out changing the DeX display resolution.")
                    }
                    check(process.exitValue() == 0) {
                        "Android could not change the DeX display resolution."
                    }
                }
            )
            check(applied) {
                val current = displayManager.displays().singleOrNull { it.id == id }
                "The DeX display $id did not adopt ${width}x$height; " +
                    "current size is ${current?.width}x${current?.height}."
            }
        }

        private fun restoreResolution() {
            val old = originalResolution ?: return
            val id = desktopDisplayId
            originalResolution = null
            if (id > 0) runCatching {
                val process = ProcessBuilder("wm", "size", "${old.first}x${old.second}", "-d", id.toString())
                    .redirectErrorStream(true)
                    .start()
                if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                }

            }
        }

        companion object {
            private const val SCREENSHOT_TIMEOUT_MS = 25_000
            private const val MAX_SCREENSHOT_BYTES = 20L * 1024 * 1024
        }
    }
}
