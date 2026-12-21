package com.denartes.nomad.dex.privileged

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import android.hardware.display.VirtualDisplay
import com.denartes.nomad.dex.InputServiceProtocol
import com.denartes.nomad.dex.MouseInputBackend
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val MAX_STARTUP_BACKEND_DIAGNOSTICS = 64

/**
 * Same-device fallback for the shell/app process boundary: the shell-owned mirrored display is
 * hardware encoded and sent over an authenticated loopback socket. The app decodes to its native
 * SurfaceView. No video traffic leaves the device.
 */
internal class RemoteDisplayStreamer(
    private val displayManager: SamsungDisplayManager,
    private val displayId: Int,
    private val width: Int,
    private val height: Int,
    private val requestedMouseBackend: MouseInputBackend = MouseInputBackend.MOTION
) {
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val controlServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val port: Int get() = server.localPort
    val inputPort: Int get() = controlServer.localPort
    private val stopped = AtomicBoolean(false)
    private val inputClients = InputClientRegistry()
    private val backendDiagnostics = mutableListOf<String>()
    @Volatile private var backendStartupComplete = false
    @Volatile private var uhidMouse: UhidMouseBackend? = null
    @Volatile private var activeMouseBackend = MouseInputBackend.MOTION
    private var previousSurfaceLayers: Set<String>? = null
    private var previousCompositionDetails: Set<String>? = null
    private val codec: MediaCodec
    private var inputSurface: Surface? = null
    private var mirror: VirtualDisplay? = null
    @Volatile private var outputFormat: MediaFormat? = null

    init {
        require(displayId > 0 && width > 0 && height > 0)
        System.err.println("Nomad DEX stream creating display=$displayId videoPort=$port inputPort=$inputPort")
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, maxOf(4_000_000, width * height * 4))
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (failure: Throwable) {
            server.close()
            controlServer.close()
            throw failure
        }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()
            mirror = displayManager.mirror(displayId, inputSurface!!, width, height)
        } catch (failure: Throwable) {
            runCatching { mirror?.release() }
            runCatching { inputSurface?.release() }
            runCatching { codec.release() }
            server.close()
            controlServer.close()
            throw failure
        }
        if (requestedMouseBackend != MouseInputBackend.MOTION) {
            runCatching {
                val uniqueId = displayManager.uniqueId(displayId)
                    ?: if (requestedMouseBackend == MouseInputBackend.UHID) {
                        error("The active DeX display unique ID is unavailable.")
                    } else "unavailable"
                UhidMouseBackend(
                    displayId, uniqueId, width, height,
                    requestedMouseBackend == MouseInputBackend.UHID,
                    ::recordBackendDiagnostic
                )
            }.onSuccess {
                uhidMouse = it
                activeMouseBackend = MouseInputBackend.UHID
            }.onFailure {
                recordBackendDiagnostic(
                    "UHID initialization failed; falling back to MotionEvent mouse input: " +
                        "${it.javaClass.simpleName}: ${it.message}"
                )
            }
        }
        backendStartupComplete = true
        Thread(::stream, "NomadDEX-display-stream").apply {
            isDaemon = true
            start()
        }
        Thread(::receiveInput, "NomadDEX-input").apply {
            isDaemon = true
            start()
        }
        System.err.println("Nomad DEX stream listeners bound display=$displayId videoPort=$port inputPort=$inputPort")
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        System.err.println("Nomad DEX stream closing display=$displayId videoPort=$port inputPort=$inputPort reason=session-stop")
        runCatching { server.close() }
        runCatching { controlServer.close() }
        runCatching { inputClients.close() }
            .onFailure { recordBackendDiagnostic("Mouse button release during stream shutdown failed: ${it.message}") }
        runCatching { uhidMouse?.close() }
            .onFailure { recordBackendDiagnostic("UHID cleanup during stream shutdown failed: ${it.message}") }
        uhidMouse = null
        runCatching { mirror?.release() }
        mirror = null
        runCatching { inputSurface?.release() }
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun receiveInput() {
        try {
            while (!stopped.get()) {
                val socket = try {
                    controlServer.accept()
                } catch (failure: SocketException) {
                    if (!stopped.get()) throw failure
                    return
                }
                Thread({
                    handleInputClient(socket)
                }, "NomadDEX-input-client").apply {
                    isDaemon = true
                    start()
                }
            }
        } catch (failure: SocketException) {
            if (!stopped.get()) {
                System.err.println(
                    "Nomad DEX input listener socket exception: ${failure.message}\n${failure.stackTraceString()}"
                )
            }
        } catch (failure: Throwable) {
            if (!stopped.get()) System.err.println("Nomad DEX input listener failed:\n${failure.stackTraceString()}")
        }
    }

    private fun handleInputClient(socket: Socket) {
        val clientId = "${socket.inetAddress.hostAddress}:${socket.port}"
        val focusWorker = ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
            { task -> Thread(task, "NomadDEX-focus-diagnostics").apply { isDaemon = true } }
        )
        try {
            socket.use {
                socket.tcpNoDelay = true
                socket.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
                val suppliedToken = readBoundedLine(reader, 64)
                if (!MessageDigest.isEqual(
                        token.toByteArray(Charsets.US_ASCII),
                        suppliedToken?.toByteArray(Charsets.US_ASCII) ?: byteArrayOf()
                    )
                ) {
                    System.err.println("Nomad DEX input rejected unauthenticated client $clientId.")
                    return
                }
                val output = DataOutputStream(socket.getOutputStream())
                fun report(message: String) {
                    message.lines().forEach { detail ->
                        val line = "INPUT: " + detail.replace('\r', ' ')
                        System.err.println(line)
                        runCatching {
                            synchronized(output) {
                                output.write((line + "\n").toByteArray(Charsets.UTF_8))
                                output.flush()
                            }
                        }
                    }
                }
                val injector = try {
                    PrivilegedInputInjector(displayId, ::report)
                } catch (failure: Throwable) {
                    report("Input injector initialization failed: ${failure.stackTraceString()}")
                    return
                }
                if (!inputClients.replace(socket) { releaseMouseButtons(injector, ::report) }) return
                val startupDiagnostics = synchronized(backendDiagnostics) {
                    backendDiagnostics.toList().also { backendDiagnostics.clear() }
                }
                InputServiceProtocol.sendStartup(
                    displayId,
                    "Mouse input backend requested=${requestedMouseBackend.wireValue} " +
                        "active=${activeMouseBackend.wireValue}; keyboard forwarding uses MotionEvent input.",
                    startupDiagnostics,
                    { ready ->
                        synchronized(output) {
                            output.write("$ready\n".toByteArray(Charsets.US_ASCII))
                            output.flush()
                        }
                    },
                    ::report
                )
                socket.soTimeout = 10_000
                System.err.println("Nomad DEX input client ready id=$clientId display=$displayId.")
                while (!stopped.get() && !socket.isClosed && inputClients.isActive(socket)) {
                    val line = try {
                        readBoundedLine(reader, 128)
                    } catch (_: SocketTimeoutException) {
                        report("Input health timeout for $clientId; closing idle client.")
                        return
                    }
                    if (line == null) {
                        System.err.println("Nomad DEX input client $clientId disconnected cleanly (EOF).")
                        return
                    }
                    if (line == InputServiceProtocol.PING) {
                        synchronized(output) {
                            output.write("${InputServiceProtocol.PONG}\n".toByteArray(Charsets.US_ASCII))
                            output.flush()
                        }
                    } else if (line == "MOTION_FALLBACK") {
                        inputClients.withActive(socket) {
                            runCatching { uhidMouse?.close() }
                                .onFailure { report("UHID fallback cleanup failed: ${it.message}") }
                            uhidMouse = null
                            activeMouseBackend = MouseInputBackend.MOTION
                            report("Mouse input backend changed active=MOTION by user request.")
                        }
                    } else if (line.startsWith("F ")) {
                        val fields = line.split(' ')
                        if (fields.size != 3 || fields[1] !in listOf("TOUCH", "SECONDARY", "HOVER") ||
                            fields[2].toLongOrNull() == null
                        ) {
                            report("Window focus request rejected")
                            continue
                        }
                        try {
                            focusWorker.execute {
                                val started = android.os.SystemClock.uptimeMillis()
                                val snapshot = runCatching { WindowFocusDiagnostics.compositionSnapshot() }
                                    .getOrElse {
                                        WindowFocusDiagnostics.CompositionSnapshot(
                                            listOf("Window focus unavailable: ${it.javaClass.simpleName}"),
                                            emptyList(),
                                            emptyList()
                                        )
                                    }
                                report("Window focus snapshot reason=${fields[1]} requested=${fields[2]} " +
                                    "started=$started completed=${android.os.SystemClock.uptimeMillis()} " +
                                    "dexDisplay=$displayId")
                                snapshot.windowDetails.forEach { report("Window focus $it") }
                                val currentLayers = snapshot.layers.filterNot {
                                    it.startsWith("SurfaceFlinger unavailable:") || it == "SurfaceFlinger: no matching data"
                                }.toSet()
                                if (currentLayers.isEmpty()) {
                                    snapshot.layers.forEach { report(it) }
                                } else {
                                    val previous = previousSurfaceLayers
                                    previousSurfaceLayers = currentLayers
                                    report("SurfaceFlinger layer snapshot reason=${fields[1]} count=${currentLayers.size} " +
                                        "baseline=${previous == null}")
                                    if (previous == null) {
                                        currentLayers.take(40).forEach { report("SurfaceFlinger layer $it") }
                                    } else {
                                        (currentLayers - previous).take(100)
                                            .forEach { report("SurfaceFlinger layer added $it") }
                                        (previous - currentLayers).take(100)
                                            .forEach { report("SurfaceFlinger layer removed $it") }
                                        if (currentLayers == previous) report("SurfaceFlinger layer names unchanged")
                                    }
                                }
                                val compositionDetails = snapshot.compositionDetails.filterNot {
                                    it.startsWith("SurfaceFlinger composition unavailable:") ||
                                        it == "SurfaceFlinger composition: no matching data"
                                }.toSet()
                                if (compositionDetails.isEmpty()) {
                                    snapshot.compositionDetails.forEach { report(it) }
                                } else {
                                    val previousDetails = previousCompositionDetails
                                    previousCompositionDetails = compositionDetails
                                    report("SurfaceFlinger composition snapshot reason=${fields[1]} " +
                                        "details=${compositionDetails.size} baseline=${previousDetails == null}")
                                    if (previousDetails == null) {
                                        compositionDetails.take(40)
                                            .forEach { report("SurfaceFlinger composition $it") }
                                    } else {
                                        (compositionDetails - previousDetails).take(100)
                                            .forEach { report("SurfaceFlinger composition changed+ $it") }
                                        (previousDetails - compositionDetails).take(100)
                                            .forEach { report("SurfaceFlinger composition changed- $it") }
                                        if (compositionDetails == previousDetails) {
                                            report("SurfaceFlinger composition details unchanged")
                                        }
                                    }
                                }
                            }
                        } catch (_: RejectedExecutionException) {
                            report("Window focus snapshot skipped: diagnostic queue full")
                        }
                    } else {
                        try {
                            inputClients.withActive(socket) { dispatchInput(injector, line, ::report) }
                        } catch (failure: Throwable) {
                            report("Input command '$line' failed: ${failure.stackTraceString()}")
                            throw failure
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            if (!stopped.get()) System.err.println("Nomad DEX input client $clientId failed:\n${failure.stackTraceString()}")
        } finally {
            focusWorker.shutdownNow()
            inputClients.release(socket)
        }
    }

    private fun Throwable.stackTraceString(): String =
        java.io.StringWriter().also { printStackTrace(java.io.PrintWriter(it)) }.toString()

    private fun readBoundedLine(reader: BufferedReader, maxLength: Int): String? {
        val line = StringBuilder()
        while (true) {
            when (val character = reader.read()) {
                -1 -> return line.takeIf { it.isNotEmpty() }?.toString()
                '\n'.code -> return line.toString()
                '\r'.code -> Unit
                else -> {
                    require(line.length < maxLength) { "Input message exceeded its size limit." }
                    line.append(character.toChar())
                }
            }
        }
    }

    val mouseBackendName: String
        get() = activeMouseBackend.wireValue

    private fun recordBackendDiagnostic(message: String) {
        if (!backendStartupComplete) {
            synchronized(backendDiagnostics) {
                if (backendDiagnostics.size < MAX_STARTUP_BACKEND_DIAGNOSTICS) {
                    backendDiagnostics += message
                }
            }
        }
        System.err.println("Nomad DEX $message.")
    }

    private fun releaseMouseButtons(injector: PrivilegedInputInjector, report: (String) -> Unit) {
        val backend = uhidMouse
        if (backend == null) {
            injector.releaseButtons()
            return
        }
        try {
            backend.releaseButtons()
        } catch (failure: Throwable) {
            report("UHID button release failed; disabling UHID backend: ${failure.message}")
            runCatching { backend.close() }
            uhidMouse = null
            activeMouseBackend = MouseInputBackend.MOTION
            report("Mouse input backend changed active=MOTION after UHID button-release failure.")
            injector.releaseButtons()
        }
    }

    private fun dispatchInput(
        injector: PrivilegedInputInjector,
        line: String,
        report: (String) -> Unit
    ) {
        if (line.startsWith("K ")) {
            dispatchMotionInput(injector, line)
            return
        }
        val backend = uhidMouse
        if (backend != null) {
            try {
                dispatchUhidInput(backend, line)
                return
            } catch (failure: Throwable) {
                if (failure !is IOException && failure !is IllegalStateException &&
                    failure !is SecurityException
                ) throw failure
                report(
                    "UHID mouse input failed; switching future events to MotionEvent fallback " +
                        "(current event not replayed to avoid duplicates): " +
                        "${failure.javaClass.simpleName}: ${failure.message}"
                )
                if (uhidMouse === backend) {
                    runCatching { backend.close() }
                    uhidMouse = null
                    activeMouseBackend = MouseInputBackend.MOTION
                    report("Mouse input backend changed active=MOTION after UHID runtime failure.")
                }
                return
            }
        }
        dispatchMotionInput(injector, line)
    }

    private fun dispatchUhidInput(backend: UhidMouseBackend, line: String) {
        val fields = line.split(' ')
        when (fields.firstOrNull()) {
            "D", "M", "U", "C", "R", "H" -> {
                require(fields.size == 3)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                require(x in 0 until width && y in 0 until height)
                if (fields[0] == "C") {
                    backend.releaseButtons()
                    return
                }
                backend.moveTo(x, y)
                when (fields[0]) {
                    "D" -> backend.button(true, 1)
                    "U" -> backend.button(false, 1)
                    "R" -> {
                        backend.button(true, 2)
                        backend.button(false, 2)
                    }
                }
            }
            "B" -> {
                require(fields.size == 5)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                val button = fields[3].toInt()
                val pressed = fields[4].toInt()
                require(x in 0 until width && y in 0 until height)
                require(button == 1 || button == 2)
                require(pressed == 0 || pressed == 1)
                backend.moveTo(x, y)
                backend.button(pressed == 1, button)
            }
            "S" -> {
                require(fields.size == 4)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                val amount = fields[3].toInt()
                require(x in 0 until width && y in 0 until height && amount in -30..30 && amount != 0)
                backend.moveTo(x, y)
                backend.scroll(amount)
            }
            else -> throw IllegalArgumentException("Unsupported input event.")
        }
    }

    private fun dispatchMotionInput(injector: PrivilegedInputInjector, line: String) {
        val fields = line.split(' ')
        when (fields.firstOrNull()) {
            "D", "M", "U", "C", "R", "H" -> {
                require(fields.size == 3)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                require(x in 0 until width && y in 0 until height)
                if (fields[0] == "C") {
                    injector.releaseButtons()
                    return
                }
                val action = when (fields[0]) {
                    "D" -> MediaMotion.ACTION_DOWN
                    "M" -> MediaMotion.ACTION_MOVE
                    "U" -> MediaMotion.ACTION_UP
                    "H" -> MediaMotion.ACTION_HOVER_MOVE
                    else -> MediaMotion.ACTION_DOWN
                }
                if (fields[0] == "R") {
                    injector.pointer(action, x, y, secondary = true)
                    injector.pointer(MediaMotion.ACTION_UP, x, y, secondary = true)
                } else {
                    injector.pointer(action, x, y)
                }
            }
            "B" -> {
                require(fields.size == 5)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                val button = fields[3].toInt()
                val pressed = fields[4].toInt()
                require(x in 0 until width && y in 0 until height)
                require(button == 1 || button == 2)
                require(pressed == 0 || pressed == 1)
                injector.pointer(
                    if (pressed == 1) MediaMotion.ACTION_BUTTON_PRESS else MediaMotion.ACTION_BUTTON_RELEASE,
                    x,
                    y,
                    secondary = button == 2
                )
            }
            "K" -> {
                require(fields.size == 3)
                val keyCode = fields[1].toInt()
                val action = fields[2].toInt()
                require(action == 0 || action == 1)
                injector.key(keyCode, action)
            }
            "S" -> {
                require(fields.size == 4)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                val amount = fields[3].toInt()
                require(x in 0 until width && y in 0 until height && amount in -30..30 && amount != 0)
                injector.scroll(x, y, amount.toFloat())
            }
            else -> error("Unsupported input event.")
        }
    }

    private object MediaMotion {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_HOVER_MOVE = 7
        const val ACTION_BUTTON_PRESS = 11
        const val ACTION_BUTTON_RELEASE = 12
    }

    private fun stream() {
        while (!stopped.get()) {
            try {
                server.soTimeout = 30_000
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    socket.tcpNoDelay = true
                    val tokenLine = readBoundedLine(
                        BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)),
                        64
                    )
                    if (!MessageDigest.isEqual(
                            token.toByteArray(Charsets.US_ASCII),
                            tokenLine?.toByteArray(Charsets.US_ASCII) ?: byteArrayOf()
                        )
                    ) {
                        System.err.println("Nomad DEX rejected unauthenticated video client.")
                        return@use
                    }
                    socket.soTimeout = 0
                    val output = DataOutputStream(socket.getOutputStream())
                    outputFormat?.let { sendCodecConfig(output, it) }
                    encode(output)
                }
            } catch (_: SocketTimeoutException) {
                if (!stopped.get()) System.err.println("Nomad DEX video stream idle; still accepting clients.")
            } catch (failure: SocketException) {
                if (!stopped.get()) {
                    System.err.println("Nomad DEX video client disconnected: ${failure.message}")
                }
            } catch (failure: Throwable) {
                if (!stopped.get()) {
                    System.err.println("Nomad DEX video client failed:\n${failure.stackTraceString()}")
                }
            }
        }
    }

    private fun encode(output: DataOutputStream) {
        val info = MediaCodec.BufferInfo()
        while (!stopped.get()) {
            when (val index = codec.dequeueOutputBuffer(info, 1_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    outputFormat = format
                    sendCodecConfig(output, format)
                }
                else -> if (index >= 0) {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        buffer.get(bytes)
                        codec.releaseOutputBuffer(index, false)
                        output.writeInt(0)
                        output.writeInt(info.flags)
                        output.writeLong(info.presentationTimeUs)
                        output.writeInt(bytes.size)
                        output.write(bytes)
                        output.flush()
                    } else {
                        codec.releaseOutputBuffer(index, false)
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (end) return
                }
            }
        }
    }

    private fun sendCodecConfig(output: DataOutputStream, format: MediaFormat) {
        val config = listOf("csd-0", "csd-1").mapNotNull { key ->
            if (!format.containsKey(key)) null else format.getByteBuffer(key)?.let { source ->
                val buffer = source.duplicate()
                ByteArray(buffer.remaining()).also(buffer::get)
            }
        }
        output.writeInt(1)
        output.writeInt(width)
        output.writeInt(height)
        output.writeInt(config.size)
        config.forEach { bytes -> output.writeInt(bytes.size); output.write(bytes) }
        output.flush()
    }

}
