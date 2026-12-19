package app.nomaddex

import android.app.Activity
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class ViewerActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var video: SurfaceView
    private var displayId = -1
    private var width = 0
    private var height = 0
    private var port = 0
    private var token = ""
    private var streamThread: Thread? = null
    private var streamSocket: Socket? = null
    private val stopped = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayId = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_ID, -1)
        width = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_WIDTH, 0)
        height = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_HEIGHT, 0)
        port = intent.getIntExtra(MainActivity.EXTRA_STREAM_PORT, 0)
        token = intent.getStringExtra(MainActivity.EXTRA_STREAM_TOKEN).orEmpty()
        if (displayId <= 0 || width <= 0 || height <= 0 || port !in 1..65535 || token.isBlank()) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        video = SurfaceView(this)
        video.holder.addCallback(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(video)
        }
        setContentView(root)
        root.post {
            val scale = minOf(root.width.toFloat() / width, root.height.toFloat() / height)
            video.layoutParams = FrameLayout.LayoutParams(
                (width * scale).toInt(),
                (height * scale).toInt(),
                Gravity.CENTER
            )
        }
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        stopped.set(false)
        streamThread = Thread({ decodeStream(holder.surface) }, "NomadDEX-video-decoder").apply {
            isDaemon = true
            start()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopStream()
    }

    override fun onDestroy() {
        stopStream()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    private fun decodeStream(surface: Surface) {
        var decoder: MediaCodec? = null
        try {
            val socket = Socket()
            streamSocket = socket
            socket.connect(java.net.InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 5_000)
            socket.tcpNoDelay = true
            DataOutputStream(socket.getOutputStream()).apply {
                write((token + "\n").toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = DataInputStream(socket.getInputStream())
            while (!stopped.get()) {
                when (val type = input.readInt()) {
                    1 -> {
                        val streamWidth = input.readInt()
                        val streamHeight = input.readInt()
                        val configCount = input.readInt()
                        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, streamWidth, streamHeight)
                        repeat(configCount) { index ->
                            val size = input.readInt()
                            require(size in 1..1_048_576) { "Invalid video codec configuration." }
                            val bytes = ByteArray(size)
                            input.readFully(bytes)
                            format.setByteBuffer("csd-$index", ByteBuffer.wrap(bytes))
                        }
                        decoder?.stop()
                        decoder?.release()
                        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                            configure(format, surface, null, 0)
                            start()
                        }
                    }
                    0 -> {
                        val flags = input.readInt()
                        val presentationTimeUs = input.readLong()
                        val size = input.readInt()
                        require(size in 1..4_194_304) { "Invalid video frame size." }
                        val bytes = ByteArray(size)
                        input.readFully(bytes)
                        val codec = decoder ?: error("Video stream did not send codec configuration.")
                        val inputIndex = codec.dequeueInputBuffer(10_000)
                        check(inputIndex >= 0) { "Video decoder input queue is busy." }
                        val buffer = codec.getInputBuffer(inputIndex) ?: error("Decoder input buffer unavailable.")
                        buffer.clear()
                        buffer.put(bytes)
                        codec.queueInputBuffer(inputIndex, 0, bytes.size, presentationTimeUs, flags)
                        drainDecoder(codec)
                    }
                    else -> error("Unknown video stream message $type.")
                }
            }
        } catch (failure: Exception) {
            if (!stopped.get()) runOnUiThread {
                android.widget.Toast.makeText(
                    this,
                    "DeX viewer disconnected: ${failure.message ?: "connection lost"}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                finish()
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { streamSocket?.close() }
        }
    }

    private fun drainDecoder(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(info, 0)
            if (outputIndex < 0) return
            codec.releaseOutputBuffer(outputIndex, true)
        }
    }

    private fun stopStream() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { streamSocket?.close() }
        streamThread?.interrupt()
        streamThread = null
        streamSocket = null
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }
}
