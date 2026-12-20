package app.nomaddex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadControllerTest {
    @Test
    fun cursorStartsCenteredAndTouchDownOrLiftDoesNotRepositionIt() {
        val trackpad = TrackpadController(1920, 1080)

        trackpad.onDown(20f, 30f, 0)
        assertEquals(2, trackpad.onUp(80).size)

        assertEquals(960f, trackpad.cursorX, 0f)
        assertEquals(540f, trackpad.cursorY, 0f)
    }

    @Test
    fun liftingAndRepositioningFingerDoesNotMoveCursor() {
        val trackpad = TrackpadController(1920, 1080, touchSlop = 1f)
        trackpad.onDown(10f, 20f, 0)
        trackpad.onMove(20f, 20f, 50, 1920f, 1080f)
        trackpad.onUp(100)
        val xAfterMove = trackpad.cursorX
        val yAfterMove = trackpad.cursorY

        trackpad.onDown(900f, 700f, 500)
        trackpad.onUp(550)

        assertEquals(xAfterMove, trackpad.cursorX, 0f)
        assertEquals(yAfterMove, trackpad.cursorY, 0f)
    }

    @Test
    fun relativeMovementAccumulatesFromExistingCursorPosition() {
        val trackpad = TrackpadController(1920, 1080, pointerSensitivity = 1f, touchSlop = 0f)

        trackpad.onDown(100f, 100f, 0)
        val actions = trackpad.onMove(120f, 110f, 50, 1920f, 1080f)

        assertEquals(980f, trackpad.cursorX, 0f)
        assertEquals(550f, trackpad.cursorY, 0f)
        assertEquals(PointerAction.Type.HOVER, actions.single().type)
        assertTrue(trackpad.onUp(100).isEmpty())
    }

    @Test
    fun shortTapFollowedByLongPressStartsDrag() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        val click = trackpad.onUp(100)
        assertEquals(listOf(PointerAction.Type.DOWN, PointerAction.Type.UP), click.map { it.type })
        assertEquals(MouseButton.PRIMARY, click.first().button)

        trackpad.onDown(0f, 0f, 300)
        assertTrue(trackpad.onHold(649).isEmpty())
        assertEquals(PointerAction.Type.DOWN, trackpad.onHold(650).single().type)
        assertEquals(PointerAction.Type.MOVE, trackpad.onMove(20f, 0f, 700, 1920f, 1080f).single().type)
        assertEquals(PointerAction.Type.UP, trackpad.onUp(750).single().type)
    }

    @Test
    fun twoFingerTapRightClicksAndMovementScrolls() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onSecondFingerDown(100f, 20)
        val rightClick = trackpad.onUp(100)
        assertEquals(listOf(PointerAction.Type.DOWN, PointerAction.Type.UP), rightClick.map { it.type })
        assertEquals(MouseButton.SECONDARY, rightClick.first().button)

        trackpad.onDown(0f, 0f, 200)
        trackpad.onSecondFingerDown(100f, 220)
        val scroll = trackpad.onTwoFingerMove(120f).single()
        assertEquals(PointerAction.Type.SCROLL, scroll.type)
        assertTrue(scroll.scroll < 0)
    }

    @Test
    fun physicalPointerAndButtonsUpdateIndependentPointerState() {
        val trackpad = TrackpadController(1920, 1080)
        val move = trackpad.movePhysicalPointer(20, 30)

        assertEquals(20, move.x)
        assertEquals(30, move.y)
        assertEquals(MouseButton.PRIMARY, trackpad.physicalButton(true).button)
        assertEquals(PointerAction.Type.UP, trackpad.physicalButton(false).type)
    }

    @Test
    fun buttonStateTracksPressAndReleaseIndependently() {
        val buttons = MouseButtonState()

        assertEquals(1, buttons.press(MouseButton.PRIMARY))
        assertEquals(3, buttons.press(MouseButton.SECONDARY))
        assertEquals(2, buttons.release(MouseButton.PRIMARY))
        assertEquals(0, buttons.release(MouseButton.SECONDARY))
    }

    @Test
    fun movementThresholdAndSensitivityApplyRelativeDeltas() {
        val trackpad = TrackpadController(1920, 1080, pointerSensitivity = 2f, touchSlop = 8f)
        trackpad.onDown(0f, 0f, 0)
        assertTrue(trackpad.onMove(4f, 0f, 50, 1920f, 1080f).isEmpty())
        trackpad.onMove(10f, 0f, 100, 1920f, 1080f)

        assertEquals(964f, trackpad.cursorX, 0f)
    }

    @Test
    fun quickMovementDoesNotBecomeClickOrDrag() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        val movement = trackpad.onMove(20f, 0f, 100, 1920f, 1080f)

        assertEquals(listOf(PointerAction.Type.HOVER), movement.map { it.type })
        assertTrue(trackpad.onUp(150).isEmpty())
    }

    @Test
    fun scrollSensitivityScalesWheelDelta() {
        val trackpad = TrackpadController(1920, 1080, scrollSensitivity = 2f)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onSecondFingerDown(100f, 10)

        assertEquals(-40, trackpad.onTwoFingerMove(120f).single().scroll)
    }

    @Test
    fun slowMovementAndSingleLongPressNeverPressButton() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        assertTrue(trackpad.onHold(400).isEmpty())
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(20f, 0f, 500, 1920f, 1080f).single().type)
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(30f, 0f, 1000, 1920f, 1080f).single().type)
        assertTrue(trackpad.onUp(1100).isEmpty())
    }

    @Test
    fun movedOrLateSecondTouchCannotStartDrag() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onUp(100)
        trackpad.onDown(0f, 0f, 200)
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(20f, 0f, 220, 1920f, 1080f).single().type)
        assertTrue(trackpad.onHold(600).isEmpty())
        assertTrue(trackpad.onUp(700).isEmpty())
        trackpad.onDown(0f, 0f, 800)
        trackpad.onUp(900)
        trackpad.onDown(0f, 0f, 1201)
        assertTrue(trackpad.onHold(1600).isEmpty())
    }

    @Test
    fun dragReleaseOnCancelAndSecondFinger() {
        val trackpad = TrackpadController(1920, 1080)
        fun beginDrag(start: Long) {
            trackpad.onDown(0f, 0f, start)
            trackpad.onUp(start + 50)
            trackpad.onDown(0f, 0f, start + 100)
            assertEquals(PointerAction.Type.DOWN, trackpad.onHold(start + 450).single().type)
        }
        beginDrag(0)
        assertEquals(PointerAction.Type.UP, trackpad.cancel().single().type)
        assertTrue(trackpad.cancel().isEmpty())
        beginDrag(1000)
        assertEquals(PointerAction.Type.UP, trackpad.onSecondFingerDown(50f, 1500).single().type)
    }
}
