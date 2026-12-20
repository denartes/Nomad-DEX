package app.nomaddex.privileged

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import app.nomaddex.MouseButton
import app.nomaddex.MouseButtonState
import java.lang.reflect.Method

internal class PrivilegedInputInjector(private val displayId: Int) {
    private val inputManager: Any
    private val inject: Method
    private var touchDownTime = 0L
    private val mouseButtonState = MouseButtonState()

    init {
        val type = Class.forName("android.hardware.input.InputManager")
        inputManager = type.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
            ?: error("Android input manager is unavailable.")
        inject = type.getDeclaredMethod(
            "injectInputEvent",
            Class.forName("android.view.InputEvent"),
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
    }

    fun pointer(action: Int, x: Int, y: Int, secondary: Boolean = false) {
        require(x >= 0 && y >= 0)
        val now = SystemClock.uptimeMillis()
        val down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS
        val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_BUTTON_RELEASE
        if (down && touchDownTime == 0L) touchDownTime = now
        val button = if (secondary) MouseButton.SECONDARY else MouseButton.PRIMARY
        if (down) mouseButtonState.press(button)
        if (up) mouseButtonState.release(button)
        val event = motionEvent(
            if (touchDownTime == 0L) now else touchDownTime,
            now,
            action,
            x,
            y,
            mouseButtonState.mask
        )
        try {
            setDisplayId(event)
            inject.invoke(inputManager, event, 0)
        } finally {
            event.recycle()
            if (up && mouseButtonState.mask == 0) touchDownTime = 0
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
            inject.invoke(inputManager, event, 0)
        } finally {
            event.recycle()
        }
    }

    private fun setDisplayId(event: android.view.InputEvent) {
        event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            .invoke(event, displayId)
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
        arrayOf(pointerCoords(x.toFloat(), y.toFloat())),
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
