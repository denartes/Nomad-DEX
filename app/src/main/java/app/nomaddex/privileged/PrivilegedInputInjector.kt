package app.nomaddex.privileged

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.Method

internal class PrivilegedInputInjector(private val displayId: Int) {
    private val inputManager: Any
    private val inject: Method
    private var touchDownTime = 0L
    private var primaryMouseButtonDown = false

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

    fun pointer(action: Int, x: Int, y: Int, secondary: Boolean = false, mouse: Boolean = false) {
        require(x >= 0 && y >= 0)
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = now
        val event = MotionEvent.obtain(
            if (touchDownTime == 0L) now else touchDownTime,
            now,
            action,
            x.toFloat(),
            y.toFloat(),
            0
        )
        try {
            event.source = if (secondary || mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN
            setDisplayId(event)
            if (mouse && action == MotionEvent.ACTION_DOWN) primaryMouseButtonDown = true
            if (mouse && action == MotionEvent.ACTION_UP) primaryMouseButtonDown = false
            val buttonState = when {
                secondary && action == MotionEvent.ACTION_DOWN -> MotionEvent.BUTTON_SECONDARY
                mouse && primaryMouseButtonDown -> MotionEvent.BUTTON_PRIMARY
                else -> 0
            }
            if (buttonState != 0) {
                runCatching {
                    MotionEvent::class.java.getDeclaredMethod("setButtonState", Int::class.javaPrimitiveType)
                        .apply { isAccessible = true }
                        .invoke(event, buttonState)
                }
            }
            inject.invoke(inputManager, event, 0)
        } finally {
            event.recycle()
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touchDownTime = 0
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
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, x.toFloat(), y.toFloat(), 0)
        try {
            event.source = InputDevice.SOURCE_MOUSE
            setDisplayId(event)
            MotionEvent::class.java.getDeclaredMethod(
                "setAxisValue",
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(event, MotionEvent.AXIS_VSCROLL, vertical)
            inject.invoke(inputManager, event, 0)
        } finally {
            event.recycle()
        }
    }

    private fun setDisplayId(event: android.view.InputEvent) {
        event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            .invoke(event, displayId)
    }
}
