package app.nomaddex

enum class MouseButton { PRIMARY, SECONDARY }

class MouseButtonState {
    var mask: Int = 0
        private set

    fun press(button: MouseButton): Int {
        mask = mask or button.mask
        return mask
    }

    fun release(button: MouseButton): Int {
        mask = mask and button.mask.inv()
        return mask
    }

    private val MouseButton.mask: Int
        get() = when (this) {
            MouseButton.PRIMARY -> 1
            MouseButton.SECONDARY -> 2
        }
}

data class PointerAction(
    val type: Type,
    val x: Int,
    val y: Int,
    val button: MouseButton? = null,
    val scroll: Int = 0
) {
    enum class Type { HOVER, MOVE, DOWN, UP, SCROLL }
}

class TrackpadController(
    private val desktopWidth: Int,
    private val desktopHeight: Int,
    pointerSensitivity: Float = 1f,
    scrollSensitivity: Float = 1f,
    private val touchSlop: Float = PointerSettings.DEFAULT_TOUCH_SLOP,
    private val tapTimeoutMs: Long = PointerSettings.DEFAULT_TAP_TIMEOUT_MS,
    private val longPressTimeoutMs: Long = PointerSettings.DEFAULT_HOLD_TIMEOUT_MS,
    private val scrollSlop: Float = PointerSettings.DEFAULT_SCROLL_SLOP,
    private val doubleTapTimeoutMs: Long = PointerSettings.DEFAULT_DOUBLE_TAP_TIMEOUT_MS
) {
    var pointerSensitivity: Float = pointerSensitivity.coerceIn(0.25f, 3f)
    var scrollSensitivity: Float = scrollSensitivity.coerceIn(0.25f, 3f)
    var cursorX: Float = desktopWidth / 2f
        private set
    var cursorY: Float = desktopHeight / 2f
        private set

    private var touching = false
    private var multiTouch = false
    private var dragging = false
    private var heldButton: MouseButton? = null
    private var moved = false
    private var downTime = 0L
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var accumulatedX = 0f
    private var accumulatedY = 0f
    private var multiTouchStartTime = 0L
    private var multiTouchStartY = 0f
    private var lastCentroidY = 0f
    private var accumulatedScroll = 0f
    private var scrollRemainder = 0f
    private var lastTapUpTime: Long? = null
    private var dragCandidate = false

    val holdDelayMs: Long get() = longPressTimeoutMs

    init {
        require(desktopWidth > 0 && desktopHeight > 0)
    }

    fun onDown(x: Float, y: Float, timeMs: Long) {
        touching = true
        multiTouch = false
        dragging = false
        heldButton = null
        moved = false
        dragCandidate = lastTapUpTime?.let { timeMs >= it && timeMs - it <= doubleTapTimeoutMs } == true
        lastTapUpTime = null
        downTime = timeMs
        lastTouchX = x
        lastTouchY = y
        accumulatedX = 0f
        accumulatedY = 0f
    }

    fun onMove(x: Float, y: Float, timeMs: Long, viewWidth: Float, viewHeight: Float): List<PointerAction> {
        if (!touching || multiTouch) return emptyList()
        val actions = onHold(timeMs).toMutableList()
        val deltaX = x - lastTouchX
        val deltaY = y - lastTouchY
        lastTouchX = x
        lastTouchY = y
        var movementX = deltaX
        var movementY = deltaY
        if (!moved) {
            accumulatedX += deltaX
            accumulatedY += deltaY
            val distance = kotlin.math.hypot(accumulatedX, accumulatedY)
            if (distance == 0f || distance < touchSlop) return actions
            val beyondSlop = (distance - touchSlop) / distance
            movementX = accumulatedX * beyondSlop
            movementY = accumulatedY * beyondSlop
            moved = true
        }

        dragCandidate = false
        val scale = minOf(viewWidth / desktopWidth, viewHeight / desktopHeight)
        if (scale > 0f) {
            moveCursor(movementX * pointerSensitivity / scale, movementY * pointerSensitivity / scale)
            actions += action(if (dragging) PointerAction.Type.MOVE else PointerAction.Type.HOVER)
        }
        return actions
    }

    fun onUp(timeMs: Long): List<PointerAction> {
        if (!touching) return emptyList()
        val holdActions = onHold(timeMs).toMutableList()
        touching = false
        if (multiTouch) {
            multiTouch = false
            return if (accumulatedScroll < scrollSlop && timeMs - multiTouchStartTime <= tapTimeoutMs) {
                holdActions + click(MouseButton.SECONDARY)
            } else holdActions
        }
        if (dragging) {
            dragging = false
            val button = heldButton
            heldButton = null
            return holdActions + action(PointerAction.Type.UP, button)
        }
        return holdActions + if (!moved && timeMs - downTime in 0..tapTimeoutMs) {
            lastTapUpTime = timeMs
            click(MouseButton.PRIMARY)
        } else emptyList()
    }

    fun onHold(timeMs: Long): List<PointerAction> {
        if (!touching || multiTouch || moved || dragging || timeMs - downTime < longPressTimeoutMs) {
            return emptyList()
        }
        val button = if (dragCandidate) MouseButton.PRIMARY else MouseButton.SECONDARY
        dragCandidate = false
        dragging = true
        heldButton = button
        return listOf(action(PointerAction.Type.DOWN, button))
    }

    fun onSecondFingerDown(centroidY: Float, timeMs: Long): List<PointerAction> {
        val actions = if (dragging) listOf(action(PointerAction.Type.UP, heldButton)) else emptyList()
        dragging = false
        heldButton = null
        dragCandidate = false
        lastTapUpTime = null
        touching = true
        multiTouch = true
        moved = false
        multiTouchStartTime = timeMs
        multiTouchStartY = centroidY
        lastCentroidY = centroidY
        accumulatedScroll = 0f
        scrollRemainder = 0f
        return actions
    }

    fun onTwoFingerMove(centroidY: Float): List<PointerAction> {
        if (!multiTouch) return emptyList()
        val delta = centroidY - lastCentroidY
        lastCentroidY = centroidY
        accumulatedScroll += kotlin.math.abs(delta)
        if (kotlin.math.abs(centroidY - multiTouchStartY) < scrollSlop) return emptyList()
        scrollRemainder += -delta * scrollSensitivity
        val amount = scrollRemainder.toInt()
        if (amount == 0) return emptyList()
        scrollRemainder -= amount
        return listOf(PointerAction(PointerAction.Type.SCROLL, cursorX.toInt(), cursorY.toInt(), scroll = amount))
    }

    fun cancel(): List<PointerAction> {
        val actions = if (dragging) listOf(action(PointerAction.Type.UP, heldButton)) else emptyList()
        touching = false
        multiTouch = false
        dragging = false
        heldButton = null
        dragCandidate = false
        lastTapUpTime = null
        return actions
    }

    fun movePhysicalPointer(x: Int, y: Int): PointerAction {
        cursorX = x.coerceIn(0, desktopWidth - 1).toFloat()
        cursorY = y.coerceIn(0, desktopHeight - 1).toFloat()
        return action(PointerAction.Type.MOVE)
    }

    fun physicalButton(down: Boolean, button: MouseButton = MouseButton.PRIMARY): PointerAction =
        action(if (down) PointerAction.Type.DOWN else PointerAction.Type.UP, button)

    private fun moveCursor(deltaX: Float, deltaY: Float) {
        cursorX = (cursorX + deltaX).coerceIn(0f, (desktopWidth - 1).toFloat())
        cursorY = (cursorY + deltaY).coerceIn(0f, (desktopHeight - 1).toFloat())
    }

    private fun click(button: MouseButton): List<PointerAction> = listOf(
        action(PointerAction.Type.DOWN, button),
        action(PointerAction.Type.UP, button)
    )

    private fun action(type: PointerAction.Type, button: MouseButton? = null) =
        PointerAction(type, cursorX.toInt(), cursorY.toInt(), button)
}

object PointerSettings {
    const val PREFERENCES = "pointer_settings"
    const val POINTER_SENSITIVITY = "pointer_sensitivity"
    const val SCROLL_SENSITIVITY = "scroll_sensitivity"
    const val DEFAULT_SENSITIVITY = 1f
    const val TOUCH_SLOP = "touch_slop"
    const val TAP_TIMEOUT = "tap_timeout"
    const val HOLD_TIMEOUT = "hold_timeout"
    const val DOUBLE_TAP_TIMEOUT = "double_tap_timeout"
    const val SCROLL_SLOP = "scroll_slop"
    const val DEFAULT_TOUCH_SLOP = 8f
    const val DEFAULT_TAP_TIMEOUT_MS = 250L
    const val DEFAULT_HOLD_TIMEOUT_MS = 350L
    const val DEFAULT_DOUBLE_TAP_TIMEOUT_MS = 300L
    const val DEFAULT_SCROLL_SLOP = 10f
}
