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
    val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    val port: Int get() = server.localPort
    private val stopped = AtomicBoolean(false)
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
            throw failure
        }
        Thread(::stream, "NomadDEX-display-stream").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { server.close() }
        runCatching { mirror?.release() }
        mirror = null
        runCatching { inputSurface?.release() }
        runCatching { codec.stop() }
        runCatching { codec.release() }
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
