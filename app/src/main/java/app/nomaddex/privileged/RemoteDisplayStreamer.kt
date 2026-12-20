package app.nomaddex.privileged

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import android.hardware.display.VirtualDisplay
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Same-device fallback for the shell/app process boundary: the shell-owned mirrored display is
 * hardware encoded and sent over an authenticated loopback socket. The app decodes to its native
 * SurfaceView. No video traffic leaves the device.
 */
internal class RemoteDisplayStreamer(
    private val displayManager: SamsungDisplayManager,
    private val displayId: Int,
    private val width: Int,
    private val height: Int
) {
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val controlServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val port: Int get() = server.localPort
    val inputPort: Int get() = controlServer.localPort
    private val stopped = AtomicBoolean(false)
    @Volatile private var inputSocket: Socket? = null
    private val codec: MediaCodec
    private var inputSurface: Surface? = null
    private var mirror: VirtualDisplay? = null

    init {
        require(displayId > 0 && width > 0 && height > 0)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, maxOf(4_000_000, width * height * 4))
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()
            mirror = displayManager.mirror(displayId, inputSurface!!, width, height)
        } catch (failure: Throwable) {
            runCatching { inputSurface?.release() }
            runCatching { codec.release() }
            server.close()
            controlServer.close()
            throw failure
        }
        Thread(::stream, "NomadDEX-display-stream").apply {
            isDaemon = true
            start()
        }
        Thread(::receiveInput, "NomadDEX-input").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { server.close() }
        runCatching { controlServer.close() }
        runCatching { inputSocket?.close() }
        runCatching { mirror?.release() }
        mirror = null
        runCatching { inputSurface?.release() }
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun receiveInput() {
        try {
            controlServer.accept().use { socket ->
                inputSocket = socket
                socket.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
                val suppliedToken = readBoundedLine(reader, 64)
                if (!MessageDigest.isEqual(
                        token.toByteArray(Charsets.US_ASCII),
                        suppliedToken?.toByteArray(Charsets.US_ASCII) ?: byteArrayOf()
                    )
                ) return
                socket.soTimeout = 0
                val diagnostics = DataOutputStream(socket.getOutputStream())
                fun report(message: String) {
                    System.err.println(message)
                    diagnostics.write(
                        ("INPUT: " + message.replace('\n', ' ').replace('\r', ' ').take(1024) + "\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    diagnostics.flush()
                }
                try {
                    val injector = PrivilegedInputInjector(displayId, ::report)
                    report("Input service ready for display=$displayId")
                    while (!stopped.get()) {
                        val line = readBoundedLine(reader, 128) ?: return
                        runCatching { dispatchInput(injector, line) }
                            .onFailure { report("Input rejected: ${it.cause?.message ?: it.message}") }
                    }
                } catch (failure: Exception) {
                    runCatching {
                        report("Input service stopped: ${failure.cause?.message ?: failure.message}")
                    }
                    throw failure
                }
            }
        } catch (_: SocketException) {
            if (!stopped.get()) System.err.println("NomadDEX input connection ended.")
        } catch (failure: Exception) {
            if (!stopped.get()) System.err.println("NomadDEX input receiver failed: ${failure.message}")
        } finally {
            inputSocket = null
        }
    }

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

    private fun dispatchInput(injector: PrivilegedInputInjector, line: String) {
        val fields = line.split(' ')
        when (fields.firstOrNull()) {
            "D", "M", "U", "C", "R", "H" -> {
                require(fields.size == 3)
                val x = fields[1].toInt()
                val y = fields[2].toInt()
                require(x in 0 until width && y in 0 until height)
                val action = when (fields[0]) {
                    "D" -> MediaMotion.ACTION_DOWN
                    "M" -> MediaMotion.ACTION_MOVE
                    "U", "C" -> MediaMotion.ACTION_UP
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
        try {
            server.soTimeout = 30_000
            server.accept().use { socket ->
                socket.tcpNoDelay = true
                val tokenLine = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)).readLine()
                if (!MessageDigest.isEqual(token.toByteArray(Charsets.US_ASCII), tokenLine?.toByteArray(Charsets.US_ASCII) ?: byteArrayOf())) {
                    return
                }
                socket.soTimeout = 0
                val output = DataOutputStream(socket.getOutputStream())
                encode(output)
            }
        } catch (_: Exception) {
            if (!stopped.get()) System.err.println("NomadDEX video stream ended.")
        } finally {
            stop()
        }
    }

    private fun encode(output: DataOutputStream) {
        val info = MediaCodec.BufferInfo()
        while (!stopped.get()) {
            when (val index = codec.dequeueOutputBuffer(info, 1_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    sendCodecConfig(output, format)
                }
                else -> if (index >= 0) {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        buffer.get(bytes)
                        output.writeInt(0)
                        output.writeInt(info.flags)
                        output.writeLong(info.presentationTimeUs)
                        output.writeInt(bytes.size)
                        output.write(bytes)
                        output.flush()
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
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
