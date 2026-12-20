package com.denartes.nomad.dex.privileged

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.denartes.nomad.dex.MouseButton
import com.denartes.nomad.dex.MouseClickSequence
import java.lang.reflect.Method

internal class PrivilegedInputInjector(
    private val displayId: Int,
    private val onDiagnostic: (String) -> Unit = { System.err.println(it) }
) {
    private val inputManager: Any
    private val inject: Method
    private var touchDownTime = 0L
    private val clicks = MouseClickSequence()
    private var lastX = 0
    private var lastY = 0

    init {
        val type = Class.forName("android.hardware.input.InputManagerGlobal")
        inputManager = type.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
            ?: error("Android global input manager is unavailable.")
        inject = type.getDeclaredMethod(
            "injectInputEvent",
            Class.forName("android.view.InputEvent"),
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
    }

    fun pointer(action: Int, x: Int, y: Int, secondary: Boolean = false) {
        require(x >= 0 && y >= 0)
        lastX = x
        lastY = y
        val now = SystemClock.uptimeMillis()
        val down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS
        val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_BUTTON_RELEASE
        if (down || up) {
            if (down && clicks.buttonState == 0) touchDownTime = now
            val button = if (secondary) MouseButton.SECONDARY else MouseButton.PRIMARY
            val beforeTransition = clicks.buttonState
            val sequence = clicks.transition(down, button, x, y, displayId)
            diagnostic(
                "Mouse transition pressed=$down button=$button stateBefore=$beforeTransition " +
                    "stateAfter=${clicks.buttonState} actions=${sequence.map { it.action }}"
            )
            try {
                for (spec in sequence) {
                    val event = motionEvent(touchDownTime, now, spec.action, spec.x, spec.y, spec.buttonState)
                    try {
                        setDisplayId(event)
                        if (spec.actionButton != 0) {
                            MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType)
                                .invoke(event, spec.actionButton)
                        }
                        val actualDisplayId = event.javaClass.getMethod("getDisplayId").invoke(event)
                        check(event.source == spec.source && actualDisplayId == spec.displayId &&
                            event.action == spec.action && event.actionButton == spec.actionButton &&
                            event.buttonState == spec.buttonState &&
                            event.x == spec.x.toFloat() && event.y == spec.y.toFloat()
                        ) { "Mouse button event metadata does not match the requested cursor event." }
                        val accepted = injectMouse(event, 2) == true
                        check(accepted) { "Android rejected mouse button injection on display $displayId." }
                    } finally {
                        event.recycle()
                    }
                }
            } catch (failure: Throwable) {
                if (sequence.isNotEmpty()) clicks.restorePressed(button)
                diagnostic("Mouse transition failed stateAfterRecovery=${clicks.buttonState} error=$failure")
                throw failure
            }
            if (up && clicks.buttonState == 0) touchDownTime = 0
            return
        }
        val movement = clicks.movement(x, y, displayId)
        val event = motionEvent(
            if (touchDownTime == 0L) now else touchDownTime,
            now,
            movement.action,
            x,
            y,
            movement.buttonState
        )
        try {
            setDisplayId(event)
            injectMouse(event, 0)
        } finally {
            event.recycle()
        }
    }

    fun releaseButtons() {
        for (button in clicks.pressedButtons()) {
            try {
                pointer(MotionEvent.ACTION_UP, lastX, lastY, button == MouseButton.SECONDARY)
            } catch (failure: Throwable) {
                System.err.println("Nomad DEX could not release $button after input disconnect: $failure")
                failure.printStackTrace(System.err)
            }
        }
    }

    fun key(keyCode: Int, action: Int) {
        require(keyCode in 0..KeyEvent.getMaxKeyCode())
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, now, action, keyCode, 0)
        setDisplayId(event)
        inject.invoke(inputManager, event, 0)
    }

    fun scroll(x: Int, y: Int, vertical: Float) {
        require(x >= 0 && y >= 0)
        val now = SystemClock.uptimeMillis()
        val coords = pointerCoords(x.toFloat(), y.toFloat()).apply {
            setAxisValue(MotionEvent.AXIS_VSCROLL, vertical)
        }
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1,
            arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }),
            arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
        )
        try {
            setDisplayId(event)
            injectMouse(event, 0)
        } finally {
            event.recycle()
        }
    }

    private fun setDisplayId(event: android.view.InputEvent) {
        event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            .invoke(event, displayId)
    }

    private fun diagnostic(message: String) {
        runCatching { onDiagnostic(message) }
    }

    private fun injectMouse(event: MotionEvent, mode: Int): Any? {
        val before = clicks.buttonState
        val actualDisplay = runCatching { event.javaClass.getMethod("getDisplayId").invoke(event) }.getOrNull()
        val details = "action=${event.action} actionButton=${event.actionButton} " +
            "buttonState=${event.buttonState} source=${event.source} display=$actualDisplay requestedDisplay=$displayId " +
            "downTime=${event.downTime} eventTime=${event.eventTime} x=${event.x} y=${event.y} mode=$mode"
        return try {
            val result = inject.invoke(inputManager, event, mode)
            diagnostic(
                "Mouse injection $details accepted=$result " +
                    "internalBefore=$before internalAfter=${clicks.buttonState}"
            )
            result
        } catch (failure: Throwable) {
            diagnostic(
                "Mouse injection $details failed=$failure " +
                    "internalBefore=$before internalAfter=${clicks.buttonState}"
            )
            throw failure
        }
    }

    private fun motionEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Int,
        y: Int,
        buttonState: Int
    ): MotionEvent = MotionEvent.obtain(
        downTime,
        eventTime,
        action,
        1,
        arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }),
        arrayOf(pointerCoords(x.toFloat(), y.toFloat()).apply {
            pressure = if (buttonState == 0) 0f else 1f
        }),
        0,
        buttonState,
        1f,
        1f,
        0,
        0,
        InputDevice.SOURCE_MOUSE,
        0
    )

    private fun pointerCoords(x: Float, y: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
        pressure = 1f
        size = 1f
    }
}
