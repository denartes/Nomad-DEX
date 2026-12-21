package com.denartes.nomad.dex

import android.app.Activity
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.content.Intent
import android.hardware.input.InputManager
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.denartes.nomad.dex.InputServiceProtocol.PING
import com.denartes.nomad.dex.InputServiceProtocol.PONG
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ViewerActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var video: SurfaceView
    private var displayId = -1
    private var width = 0
    private var height = 0
    private var port = 0
    private var inputPort = 0
    private var token = ""
    private var sessionId = "unknown"
    private class VideoStream {
        val stopped = AtomicBoolean(false)
        @Volatile var socket: Socket? = null
        var thread: Thread? = null
    }
    private var stream: VideoStream? = null
    private val inputStopped = AtomicBoolean(false)
    private val inputScheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var inputThread: Thread? = null
    private val inputWriter = InputCommandWriter(
        onFailure = { AdbDiagnostics.record(applicationContext, it) },
        onUnavailable = { command ->
            if (command.startsWith("D ") || command.startsWith("U ") || command.startsWith("B ")) {
                AdbDiagnostics.record(applicationContext, "Mouse button not sent: input connection unavailable; $command")
            }
        }
    )
    private lateinit var cursor: CursorView
    private lateinit var trackpad: TrackpadController
    private lateinit var trackpadGestureDetector: GestureDetector
    private var ignoreTouchUntilUp = false
    private var doubleTapCandidate = false
    private var physicalButtons = mutableSetOf<MouseButton>()
    private var touchInputWindow: View? = null
    private lateinit var inputManager: InputManager
    private var inputDeviceListenerRegistered = false
    private var physicalMouseConnected = false
    private var physicalMouseStateKnown = false
    private val observedHardwareMice = mutableSetOf<Int>()
    private var activeMouseBackend: MouseInputBackend? = null
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = updatePhysicalMousePresence("added:$deviceId")
        override fun onInputDeviceChanged(deviceId: Int) = updatePhysicalMousePresence("changed:$deviceId")
        override fun onInputDeviceRemoved(deviceId: Int) = updatePhysicalMousePresence("removed:$deviceId")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayId = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_ID, -1)
        width = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_WIDTH, 0)
        height = intent.getIntExtra(MainActivity.EXTRA_DISPLAY_HEIGHT, 0)
        port = intent.getIntExtra(MainActivity.EXTRA_STREAM_PORT, 0)
        inputPort = intent.getIntExtra(MainActivity.EXTRA_STREAM_INPUT_PORT, 0)
        token = intent.getStringExtra(MainActivity.EXTRA_STREAM_TOKEN).orEmpty()
        sessionId = intent.getStringExtra(MainActivity.EXTRA_SESSION_ID) ?: "unknown"
        AdbDiagnostics.record(this, "Viewer session=$sessionId created videoPort=$port inputPort=$inputPort")
        if (displayId <= 0 || width <= 0 || height <= 0 || port !in 1..65535 ||
            inputPort !in 1..65535 || token.isBlank()
        ) {
            finish()
            return
        }
        inputManager = getSystemService(InputManager::class.java)
        val pointerPreferences = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        AdbDiagnostics.record(
            this,
            "Viewer started mouseBackend=${intent.getStringExtra(MainActivity.EXTRA_MOUSE_INPUT_BACKEND) ?: MouseInputBackend.MOTION.wireValue} " +
                "viewerDisplay=${display?.displayId} dexDisplay=$displayId " +
                "flags=${window.attributes.flags}"
        )
        trackpad = TrackpadController(
            width,
            height,
            pointerPreferences.getFloat(PointerSettings.POINTER_SENSITIVITY, PointerSettings.DEFAULT_SENSITIVITY),
            pointerPreferences.getFloat(PointerSettings.SCROLL_SENSITIVITY, PointerSettings.DEFAULT_SENSITIVITY),
            touchSlop = pointerPreferences.getInt(
                PointerSettings.TOUCH_SLOP,
                PointerSettings.DEFAULT_TOUCH_SLOP.toInt()
            ).toFloat(),
            scrollSlop = pointerPreferences.getInt(
                PointerSettings.SCROLL_SLOP,
                PointerSettings.DEFAULT_SCROLL_SLOP.toInt()
            ).toFloat()
        )
        trackpadGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean {
                logGesture("onDown", event)
                return true
            }

            override fun onShowPress(event: MotionEvent) {
                logGesture("onShowPress", event)
                super.onShowPress(event)
            }

            override fun onSingleTapUp(event: MotionEvent): Boolean {
                logGesture("onSingleTapUp", event)
                return super.onSingleTapUp(event)
            }

            override fun onContextClick(event: MotionEvent): Boolean {
                logGesture("onContextClick", event)
                return super.onContextClick(event)
            }

            override fun onScroll(
                first: MotionEvent?,
                event: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                logGesture("onScroll", event)
                return super.onScroll(first, event, distanceX, distanceY)
            }

            override fun onFling(
                first: MotionEvent?,
                event: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                logGesture("onFling", event)
                return super.onFling(first, event, velocityX, velocityY)
            }

            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                logGesture("onSingleTapConfirmed", event)
                val actions = trackpad.confirmSingleTap()
                AdbDiagnostics.record(
                    this@ViewerActivity,
                    "Android gesture confirmed single tap actions=${actions.map { "${it.type}:${it.button}" }}"
                )
                dispatchPointerActions(actions)
                return true
            }

            override fun onDoubleTap(event: MotionEvent): Boolean {
                logGesture("onDoubleTap", event)
                doubleTapCandidate = true
                AdbDiagnostics.record(
                    this@ViewerActivity,
                    "Android GestureDetector recognized double-tap candidate"
                )
                return true
            }

            override fun onDoubleTapEvent(event: MotionEvent): Boolean {
                logGesture("onDoubleTapEvent", event)
                if (doubleTapCandidate && event.actionMasked == MotionEvent.ACTION_UP) {
                    doubleTapCandidate = false
                    val actions = trackpad.doubleClick()
                    AdbDiagnostics.record(
                        this@ViewerActivity,
                        "Android GestureDetector completed double-tap actions=${actions.map { "${it.type}:${it.button}" }}"
                    )
                    dispatchPointerActions(actions)
                }
                return true
            }

            override fun onLongPress(event: MotionEvent) {
                logGesture("onLongPress", event)
                doubleTapCandidate = false
                val actions = trackpad.beginPrimaryHold()
                AdbDiagnostics.record(
                    this@ViewerActivity,
                    "Android GestureDetector recognized primary-button hold actions=${actions.map { "${it.type}:${it.button}" }}"
                )
                dispatchPointerActions(actions)
            }
        })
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
        cursor = CursorView()
        root.addView(cursor, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
        updatePhysicalMousePresence("viewer-created")
        root.post {
            if (!isFinishing && !isDestroyed && touchInputWindow == null) {
                attachTouchInputWindow()
            }
        }
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.width <= 0 || view.height <= 0) return@addOnLayoutChangeListener
            val scale = minOf(view.width.toFloat() / width, view.height.toFloat() / height)
            video.layoutParams = FrameLayout.LayoutParams(
                (width * scale).toInt(), (height * scale).toInt(), Gravity.CENTER
            )
        }
        inputThread = Thread(::connectInput, "NomadDEX-input-client").apply { isDaemon = true; start() }
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        AdbDiagnostics.record(this, "Viewer session=$sessionId resumed")
        if (!inputDeviceListenerRegistered) {
            inputManager.registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))
            inputDeviceListenerRegistered = true
        }
        updatePhysicalMousePresence("resume")
        hideSystemBars()
    }

    override fun onPause() {
        AdbDiagnostics.record(this, "Viewer session=$sessionId paused")
        if (inputDeviceListenerRegistered) {
            inputManager.unregisterInputDeviceListener(inputDeviceListener)
            inputDeviceListenerRegistered = false
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
        AdbDiagnostics.record(
            this,
            "Viewer window focus=$hasFocus viewerDisplay=${display?.displayId} dexDisplay=$displayId " +
                "uptime=${android.os.SystemClock.uptimeMillis()}"
        )
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        stopStream()
        val next = VideoStream()
        stream = next
        next.thread = Thread({ decodeStream(holder.surface, next) }, "NomadDEX-video-decoder").apply {
            isDaemon = true
            start()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopStream()
    }

    override fun onDestroy() {
        AdbDiagnostics.record(this, "Viewer session=$sessionId destroyed finishing=$isFinishing")
        inputStopped.set(true)
        touchInputWindow?.let { runCatching { windowManager.removeView(it) } }
        touchInputWindow = null
        stopStream()
        inputWriter.close()
        inputThread?.interrupt()
        inputScheduler.shutdownNow()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            event.action in KeyEvent.ACTION_DOWN..KeyEvent.ACTION_UP
        ) {
            sendInput("K ${event.keyCode} ${if (event.action == KeyEvent.ACTION_DOWN) 0 else 1}")
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun connectInput() {
        var retryDelayMs = 500L
        while (!inputStopped.get() && !isFinishing && !isDestroyed) {
            var socket: Socket? = null
            var heartbeat: ScheduledFuture<*>? = null
            try {
                AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId connecting inputPort=$inputPort")
                socket = Socket().apply {
                    connect(
                        java.net.InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), inputPort),
                        3_000
                    )
                    soTimeout = 5_000
                    tcpNoDelay = true
                }
                val output = socket.getOutputStream()
                output.write((token + "\n").toByteArray(Charsets.US_ASCII))
                output.flush()
                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                var startupBackend: MouseInputBackend? = null
                InputServiceProtocol.awaitReady(reader, displayId) { message ->
                    recordInputDiagnostic(message)
                    InputServiceProtocol.reportedBackend(message)?.let { startupBackend = it }
                }
                if (!inputWriter.attach(socket)) return
                startupBackend?.let { backend -> runOnUiThread { setConfirmedMouseBackend(backend) } }
                AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId input service READY for display=$displayId port=$inputPort")
                retryDelayMs = 500L
                runOnUiThread {
                    if (!inputStopped.get()) sendInput("H ${trackpad.cursorX.toInt()} ${trackpad.cursorY.toInt()}")
                }
                heartbeat = inputScheduler.scheduleAtFixedRate({
                    if (!inputStopped.get()) sendInput(PING)
                }, 1, 1, TimeUnit.SECONDS)
                while (!inputStopped.get() && !socket.isClosed) {
                    val message = try {
                        reader.readLine()
                    } catch (_: SocketTimeoutException) {
                        error("Input service heartbeat timed out.")
                    } ?: error("Input service closed the connection.")
                    if (message == PONG) continue
                    recordInputDiagnostic(message)
                    InputServiceProtocol.reportedBackend(message)?.let { backend ->
                        runOnUiThread { setConfirmedMouseBackend(backend) }
                    }
                    if (message.startsWith("INPUT: Input service stopped") ||
                        message.startsWith("INPUT: Input injector initialization failed")
                    ) error(message)
                }
            } catch (failure: Exception) {
                if (!inputStopped.get()) {
                    AdbDiagnostics.record(
                        applicationContext,
                        "Input client disconnected: ${failure.javaClass.simpleName}: ${failure.message}"
                    )
                    socket?.let(inputWriter::detach)
                    runCatching { socket?.close() }
                    runOnUiThread {
                        setConfirmedMouseBackend(null)
                        if (::cursor.isInitialized) cursor.resetAfterDisconnect()
                    }
                    try {
                        Thread.sleep(retryDelayMs)
                    } catch (_: InterruptedException) {
                        if (inputStopped.get()) return
                    }
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(5_000)
                }
            } finally {
                heartbeat?.cancel(true)
                socket?.let(inputWriter::detach)
                runCatching { socket?.close() }
                AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId input socket closed port=$inputPort")
            }
        }
    }

    private fun sendInput(command: String) {
        inputWriter.send(command)
    }

    private fun recordInputDiagnostic(message: String) {
        val detailed = listOf(
            "inventory",
            "viewport",
            "routing ",
            "input device event",
            "CREATE2 structure",
            "CREATE2 write",
            "descriptor=",
            "recognition confirmed",
            "UHID button pressed=",
            "UHID wheel amount=",
            "relative movement report"
        ).any { message.contains(it, ignoreCase = true) }
        val isFailure = listOf("failed", "failure", "error", "unavailable", "denied").any {
            message.contains(it, ignoreCase = true)
        }
        if (detailed && !isFailure) {
            AdbDiagnostics.recordVerbose(applicationContext, message)
        } else {
            AdbDiagnostics.record(applicationContext, message)
        }
    }

    private fun logGesture(name: String, event: MotionEvent) {
        AdbDiagnostics.recordVerbose(
            this,
            "GestureDetector $name action=${event.action} pointers=${event.pointerCount} " +
                "downTime=${event.downTime} eventTime=${event.eventTime}"
        )
    }

    private fun attachTouchInputWindow() {
        val input = object : View(this) {
            override fun onTouchEvent(event: MotionEvent): Boolean = cursor.onTouchEvent(event)
            override fun onHoverEvent(event: MotionEvent): Boolean = cursor.onHoverEvent(event)
            override fun onGenericMotionEvent(event: MotionEvent): Boolean =
                cursor.onGenericMotionEvent(event)

            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                AdbDiagnostics.recordVerbose(
                    this@ViewerActivity,
                    "Touch input window focus=$hasFocus viewerDisplay=${display?.displayId} dexDisplay=$displayId " +
                        "uptime=${android.os.SystemClock.uptimeMillis()}"
                )
            }
        }
        val overlay = FrameLayout(this).apply {
            addView(input, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            token = window.decorView.windowToken
            title = "Nomad DEX touch input"
        }
        try {
            windowManager.addView(overlay, params)
            touchInputWindow = overlay
            AdbDiagnostics.record(
                this,
                "Touch input window attached flags=${params.flags} type=${params.type} " +
                    "viewerWindowFlags=${window.attributes.flags} viewerDisplay=${display?.displayId} dexDisplay=$displayId"
            )
        } catch (failure: Throwable) {
            AdbDiagnostics.record(
                this,
                "Touch input window attach failed ${failure.javaClass.simpleName}: ${failure.message}"
            )
            android.widget.Toast.makeText(
                this,
                R.string.touch_input_unavailable,
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun mapToDesktop(x: Float, y: Float, viewWidth: Float, viewHeight: Float): Pair<Int, Int> {
        val point = DesktopViewport(width, height, viewWidth, viewHeight).map(x, y)
        return point.x to point.y
    }

    private inner class CursorView : View(this@ViewerActivity) {
        private var customCursorVisible = true

        fun setCustomCursorVisible(visible: Boolean) {
            if (customCursorVisible == visible) return
            customCursorVisible = visible
            invalidate()
        }

        fun resetAfterDisconnect() {
            trackpad.cancel()
            physicalButtons.clear()
            ignoreTouchUntilUp = true
        }
        private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val cursorOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!customCursorVisible) return
            val scale = minOf(width.toFloat() / this@ViewerActivity.width, height.toFloat() / this@ViewerActivity.height)
            val left = (width - this@ViewerActivity.width * scale) / 2f
            val top = (height - this@ViewerActivity.height * scale) / 2f
            val cursorX = left + trackpad.cursorX * scale
            val cursorY = top + trackpad.cursorY * scale
            val arrow = Path().apply {
                moveTo(cursorX, cursorY)
                lineTo(cursorX + 2f, cursorY + 23f)
                lineTo(cursorX + 7f, cursorY + 17f)
                lineTo(cursorX + 13f, cursorY + 24f)
                lineTo(cursorX + 17f, cursorY + 21f)
                lineTo(cursorX + 11f, cursorY + 14f)
                lineTo(cursorX + 19f, cursorY + 12f)
                close()
            }
            canvas.drawPath(arrow, cursorOutline)
            canvas.drawPath(arrow, cursorFill)
        }

        override fun onHoverEvent(event: MotionEvent): Boolean {
            notePhysicalMouseEvent(event)
            val (x, y) = mapToDesktop(event.x, event.y, width.toFloat(), height.toFloat())
            trackpad.movePhysicalPointer(x, y)
            invalidate()
            sendInput("H $x $y")
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                notePhysicalMouseEvent(event)
                return handlePhysicalMouse(event)
            }
            AdbDiagnostics.recordVerbose(
                this@ViewerActivity,
                "Trackpad touch action=${event.action} masked=${event.actionMasked} index=${event.actionIndex} " +
                    "pointers=${event.pointerCount} downTime=${event.downTime} eventTime=${event.eventTime} " +
                    "x=${event.x} y=${event.y} ignored=$ignoreTouchUntilUp"
            )
            if (ignoreTouchUntilUp && event.actionMasked != MotionEvent.ACTION_UP &&
                event.actionMasked != MotionEvent.ACTION_CANCEL && event.actionMasked != MotionEvent.ACTION_DOWN
            ) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                doubleTapCandidate = false
                trackpad.onDown(event.x, event.y, event.eventTime)
            }
            trackpadGestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ignoreTouchUntilUp = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 2) {
                    doubleTapCandidate = false
                    val actions = trackpad.onSecondFingerDown(
                        (event.getY(0) + event.getY(1)) / 2f,
                        event.eventTime
                    )
                    dispatchPointerActions(actions)
                }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) {
                    val centerY = (event.getY(0) + event.getY(1)) / 2f
                    dispatchPointerActions(trackpad.onTwoFingerMove(centerY))
                } else {
                    dispatchPointerActions(
                        trackpad.onMove(event.x, event.y, event.eventTime, this.width.toFloat(), this.height.toFloat())
                    )
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val actions = trackpad.onUp(event.eventTime)
                    AdbDiagnostics.record(this@ViewerActivity,
                        "Trackpad multi-finger release recognized=${actions.map { "${it.type}:${it.button}" }} " +
                            "cursor=${trackpad.cursorX},${trackpad.cursorY}")
                    dispatchPointerActions(actions)
                    ignoreTouchUntilUp = true
                }
                MotionEvent.ACTION_UP -> {
                    if (!ignoreTouchUntilUp) {
                        val actions = trackpad.onUp(event.eventTime)
                        AdbDiagnostics.record(this@ViewerActivity,
                            "Trackpad release recognized=${actions.map { "${it.type}:${it.button}" }} " +
                                "cursor=${trackpad.cursorX},${trackpad.cursorY}")
                        dispatchPointerActions(actions)
                    }
                    ignoreTouchUntilUp = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    doubleTapCandidate = false
                    dispatchPointerActions(trackpad.cancel())
                    ignoreTouchUntilUp = false
                }
            }
            invalidate()
            return true
        }

        override fun onGenericMotionEvent(event: MotionEvent): Boolean {
            notePhysicalMouseEvent(event)
            if (event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                event.actionMasked in MotionEvent.ACTION_BUTTON_PRESS..MotionEvent.ACTION_BUTTON_RELEASE
            ) {
                return handlePhysicalMouse(event)
            }
            if (event.action == MotionEvent.ACTION_SCROLL) {
                val (x, y) = mapToDesktop(event.x, event.y, width.toFloat(), height.toFloat())
                trackpad.movePhysicalPointer(x, y)
                val amount = (-event.getAxisValue(MotionEvent.AXIS_VSCROLL) * trackpad.scrollSensitivity).toInt()
                    .coerceIn(-30, 30)
                if (amount != 0) sendInput("S $x $y $amount")
                invalidate()
                return true
            }
            return super.onGenericMotionEvent(event)
        }

        private fun handlePhysicalMouse(event: MotionEvent): Boolean {
            val (x, y) = mapToDesktop(event.x, event.y, width.toFloat(), height.toFloat())
            trackpad.movePhysicalPointer(x, y)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS -> {
                    val button = physicalButtonFor(event, pressed = true)
                    if (physicalButtons.add(button)) dispatchPointerAction(trackpad.physicalButton(true, button))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE -> {
                    val button = physicalButtonFor(event, pressed = false)
                    if (physicalButtons.remove(button)) dispatchPointerAction(trackpad.physicalButton(false, button))
                }
                MotionEvent.ACTION_CANCEL -> {
                    physicalButtons.toList().forEach { button ->
                        dispatchPointerAction(trackpad.physicalButton(false, button))
                    }
                    physicalButtons.clear()
                }
                MotionEvent.ACTION_MOVE -> sendInput("${if (physicalButtons.isEmpty()) "H" else "M"} $x $y")
            }
            invalidate()
            return true
        }

        private fun physicalButtonFor(event: MotionEvent, pressed: Boolean): MouseButton {
            if (event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                event.buttonState and MotionEvent.BUTTON_SECONDARY != 0 && pressed
            ) return MouseButton.SECONDARY
            if (event.actionButton == MotionEvent.BUTTON_PRIMARY ||
                event.buttonState and MotionEvent.BUTTON_PRIMARY != 0 && pressed
            ) return MouseButton.PRIMARY
            if (!pressed && MouseButton.PRIMARY in physicalButtons &&
                event.buttonState and MotionEvent.BUTTON_PRIMARY == 0 &&
                event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
            ) return MouseButton.PRIMARY
            return if (!pressed && MouseButton.SECONDARY in physicalButtons) {
                MouseButton.SECONDARY
            } else MouseButton.PRIMARY
        }
    }

    private fun dispatchPointerActions(actions: List<PointerAction>) = actions.forEach(::dispatchPointerAction)

    private fun updatePhysicalMousePresence(reason: String) {
        val devices = InputDevice.getDeviceIds().asSequence()
            .mapNotNull { InputDevice.getDevice(it) }
            .map(::mouseDeviceInfo)
            .toList()
        val connected = devices.any { it.isHardwareMouse }
        observedHardwareMice.retainAll(devices.filter { it.isHardwareMouse }.map { it.id }.toSet())
        val changed = !physicalMouseStateKnown || physicalMouseConnected != connected
        physicalMouseConnected = connected
        physicalMouseStateKnown = true
        if (changed) AdbDiagnostics.record(this, "Physical mouse connected=$connected reason=$reason")
        getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(PointerSettings.PHYSICAL_MOUSE_CONNECTED, connected)
            .apply()
        devices.forEach { device ->
            AdbDiagnostics.recordVerbose(this, "Input device $device classification=${device.classification}")
        }
        if (changed && !connected && physicalButtons.isNotEmpty()) {
            physicalButtons.toList().forEach { button ->
                dispatchPointerAction(trackpad.physicalButton(false, button))
            }
            physicalButtons.clear()
        }
        updateCustomCursorVisibility()
    }

    private fun mouseDeviceInfo(device: InputDevice) = MouseDeviceInfo(
        id = device.id,
        name = device.name,
        descriptor = device.descriptor,
        vendorId = device.vendorId,
        productId = device.productId,
        sources = device.sources,
        external = device.isExternal,
        virtual = device.isVirtual,
        enabled = device.isEnabled,
        mouseSource = device.supportsSource(InputDevice.SOURCE_MOUSE)
    )

    private fun notePhysicalMouseEvent(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return
        val device = InputDevice.getDevice(event.deviceId)?.let(::mouseDeviceInfo) ?: return
        if (device.isHardwareMouse && observedHardwareMice.add(device.id)) {
            AdbDiagnostics.record(
                this,
                "Hardware mouse input observed device=$device classification=${device.classification}"
            )
            if (!physicalMouseConnected) updatePhysicalMousePresence("hardware-activity:${device.id}")
        }
    }

    private fun setConfirmedMouseBackend(backend: MouseInputBackend?) {
        if (activeMouseBackend != backend) {
            AdbDiagnostics.record(this, "Mouse input backend active=${backend?.wireValue ?: "UNKNOWN"}")
        }
        activeMouseBackend = backend
        getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE).edit()
            .putString(PointerSettings.ACTIVE_MOUSE_BACKEND, backend?.wireValue)
            .apply()
        updateCustomCursorVisibility()
    }

    private fun updateCustomCursorVisibility() {
        if (::cursor.isInitialized) {
            cursor.setCustomCursorVisible(customCursorVisible(physicalMouseConnected, activeMouseBackend))
        }
    }

    private fun dispatchPointerAction(action: PointerAction) {
        val command = when (action.type) {
            PointerAction.Type.HOVER -> "H ${action.x} ${action.y}"
            PointerAction.Type.MOVE -> "M ${action.x} ${action.y}"
            PointerAction.Type.DOWN -> if (action.button == MouseButton.SECONDARY) {
                "B ${action.x} ${action.y} 2 1"
            } else "D ${action.x} ${action.y}"
            PointerAction.Type.UP -> if (action.button == MouseButton.SECONDARY) {
                "B ${action.x} ${action.y} 2 0"
            } else "U ${action.x} ${action.y}"
            PointerAction.Type.SCROLL -> "S ${action.x} ${action.y} ${action.scroll.coerceIn(-30, 30)}"
        }
        if (action.type == PointerAction.Type.DOWN || action.type == PointerAction.Type.UP) {
            AdbDiagnostics.record(this, "Mouse gesture recognized type=${action.type} button=${action.button} " +
                "cursor=${action.x},${action.y} display=$displayId command=$command")
        }
        sendInput(command)
        if (::cursor.isInitialized) cursor.invalidate()
    }

    private fun decodeStream(surface: Surface, stream: VideoStream) {
        var decoder: MediaCodec? = null
        var framesReceived = 0L
        var framesRendered = 0L
        var lastFrameDiagnosticAt = 0L
        val socket = Socket()
        try {
            stream.socket = socket
            if (stream.stopped.get()) return
            AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId connecting videoPort=$port")
            socket.connect(java.net.InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 5_000)
            AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId video connected port=$port")
            socket.tcpNoDelay = true
            DataOutputStream(socket.getOutputStream()).apply {
                write((token + "\n").toByteArray(Charsets.US_ASCII))
                flush()
            }
            val input = DataInputStream(socket.getInputStream())
            val backpressure = DecoderBackpressure(
                nowMillis = android.os.SystemClock::uptimeMillis,
                waitMillis = Thread::sleep
            )
            while (!stream.stopped.get()) {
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
                        val inputIndex = backpressure.acquireInputBuffer(
                            MediaCodec.INFO_TRY_AGAIN_LATER,
                            stream.stopped::get,
                            codec::dequeueInputBuffer
                        ) { framesRendered += drainDecoder(codec) }
                        val buffer = codec.getInputBuffer(inputIndex) ?: error("Decoder input buffer unavailable.")
                        buffer.clear()
                        check(buffer.remaining() >= bytes.size) {
                            "Video access unit (${bytes.size} bytes) exceeds decoder input capacity (${buffer.remaining()} bytes)."
                        }
                        buffer.put(bytes)
                        codec.queueInputBuffer(inputIndex, 0, bytes.size, presentationTimeUs, flags)
                        framesReceived++
                        framesRendered += drainDecoder(codec)
                        val now = android.os.SystemClock.uptimeMillis()
                        if (AdbDiagnostics.verboseEnabled(this@ViewerActivity) &&
                            now - lastFrameDiagnosticAt >= FRAME_DIAGNOSTIC_INTERVAL_MS
                        ) {
                            lastFrameDiagnosticAt = now
                            AdbDiagnostics.record(
                                applicationContext,
                                "Viewer video stream active display=$displayId received=$framesReceived " +
                                "releasedToSurface=$framesRendered ptsUs=$presentationTimeUs"
                            )
                        }
                    }
                    else -> error("Unknown video stream message $type.")
                }
            }
        } catch (failure: Exception) {
            if (!stream.stopped.get()) runOnUiThread {
                if (!stream.stopped.get()) {
                    AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId video failure: ${failure.javaClass.simpleName}: ${failure.message}")
                    val reason = ViewerFailureDetails.fromThrowable(failure)
                    setResult(
                        RESULT_CONNECTION_FAILED,
                        Intent().putExtra(ViewerFailureDetails.EXTRA_FAILURE, reason)
                    )
                    android.widget.Toast.makeText(
                        this,
                        "DeX viewer disconnected: ${failure.message ?: "connection lost"}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            }
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { socket.close() }
            AdbDiagnostics.record(applicationContext, "Viewer session=$sessionId video socket closed")
        }
    }

    private fun drainDecoder(codec: MediaCodec): Long {
        val info = MediaCodec.BufferInfo()
        var rendered = 0L
        repeat(MAX_OUTPUT_BUFFERS_PER_DRAIN) {
            val outputIndex = codec.dequeueOutputBuffer(info, 0)
            when (outputIndex) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return rendered
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    AdbDiagnostics.record(applicationContext, "Video decoder output format changed: ${codec.outputFormat}")
                }
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> if (outputIndex >= 0) {
                    codec.releaseOutputBuffer(outputIndex, true)
                    rendered++
                } else {
                    error("Unexpected decoder output status $outputIndex.")
                }
            }
        }
        AdbDiagnostics.record(applicationContext, "Video decoder output drain yielded after $MAX_OUTPUT_BUFFERS_PER_DRAIN buffers")
        return rendered
    }

    private fun stopStream() {
        val current = stream ?: return
        if (!current.stopped.compareAndSet(false, true)) return
        stream = null
        val socket = current.socket
        current.thread?.interrupt()
        if (socket != null) {
            Thread({ runCatching { socket.close() } }, "NomadDEX-video-close").apply {
                isDaemon = true
                start()
            }
        }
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

    companion object {
        const val RESULT_CONNECTION_FAILED = Activity.RESULT_FIRST_USER
        private const val FRAME_DIAGNOSTIC_INTERVAL_MS = 5_000L
        private const val MAX_OUTPUT_BUFFERS_PER_DRAIN = 64
    }
}
