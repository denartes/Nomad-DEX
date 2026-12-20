package app.nomaddex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadControllerTest {
    @Test
    fun cursorStartsCenteredAndTouchDownOrLiftDoesNotRepositionIt() {
        val trackpad = TrackpadController(1920, 1080)

        trackpad.onDown(20f, 30f, 0)
        assertTrue(trackpad.onUp(80).isEmpty())
        assertEquals(2, trackpad.confirmSingleTap().size)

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
    fun confirmedSingleTapAndDoubleTapDragAreSeparateGestures() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        assertTrue(trackpad.onUp(100).isEmpty())
        val click = trackpad.confirmSingleTap()
        assertEquals(listOf(PointerAction.Type.DOWN, PointerAction.Type.UP), click.map { it.type })
        assertEquals(MouseButton.PRIMARY, click.first().button)

        trackpad.onDown(0f, 0f, 300)
        val down = trackpad.beginPrimaryDrag().single()
        assertEquals(PointerAction.Type.DOWN, down.type)
        assertEquals(MouseButton.PRIMARY, down.button)
        assertEquals(PointerAction.Type.MOVE, trackpad.onMove(20f, 0f, 700, 1920f, 1080f).single().type)
        assertEquals(PointerAction.Type.UP, trackpad.onUp(750).single().type)
        assertTrue(trackpad.confirmSingleTap().isEmpty())
    }

    @Test
    fun stationaryLongPressProducesSecondaryButtonDownAndUp() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(500f, 300f, 100)
        val down = trackpad.beginSecondaryHold().single()
        assertEquals(PointerAction.Type.DOWN, down.type)
        assertEquals(MouseButton.SECONDARY, down.button)
        val up = trackpad.onUp(900).single()
        assertEquals(PointerAction.Type.UP, up.type)
        assertEquals(MouseButton.SECONDARY, up.button)
    }

    @Test
    fun rightAndLeftHoldGesturesRemainHeldWhileMovingAndRelease() {
        val trackpad = TrackpadController(1920, 1080, touchSlop = 1f)
        trackpad.onDown(0f, 0f, 0)
        val rightDown = trackpad.beginSecondaryHold().single()
        assertEquals(MouseButton.SECONDARY, rightDown.button)
        assertEquals(PointerAction.Type.MOVE, trackpad.onMove(20f, 0f, 400, 1920f, 1080f).single().type)
        assertEquals(MouseButton.SECONDARY, trackpad.onUp(450).single().button)

        trackpad.onDown(0f, 0f, 1000)
        trackpad.onUp(1050)
        trackpad.onDown(0f, 0f, 1100)
        val leftDown = trackpad.beginPrimaryDrag().single()
        assertEquals(MouseButton.PRIMARY, leftDown.button)
        assertEquals(PointerAction.Type.MOVE, trackpad.onMove(20f, 0f, 1500, 1920f, 1080f).single().type)
        assertEquals(MouseButton.PRIMARY, trackpad.onUp(1550).single().button)
    }

    @Test
    fun secondGestureHoldNeverAlsoRecognizesSecondaryLongPress() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onUp(100)
        trackpad.onDown(0f, 0f, 200)
        val actions = trackpad.beginPrimaryDrag()
        assertEquals(1, actions.size)
        assertEquals(MouseButton.PRIMARY, actions.single().button)
        assertEquals(MouseButton.PRIMARY, trackpad.onUp(600).single().button)
    }

    @Test
    fun secondTapPressIsHeldUntilReleaseWithoutAnExtraClick() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(20f, 20f, 0)
        assertTrue(trackpad.onUp(100).isEmpty())
        trackpad.onDown(500f, 500f, 150)
        val secondDown = trackpad.beginPrimaryDrag()
        assertEquals(PointerAction.Type.DOWN, secondDown.single().type)
        assertEquals(MouseButton.PRIMARY, secondDown.single().button)
        assertEquals(960, secondDown.single().x)
        assertEquals(540, secondDown.single().y)
        val up = trackpad.onUp(1000).single()
        assertEquals(PointerAction.Type.UP, up.type)
        assertEquals(MouseButton.PRIMARY, up.button)
        assertTrue(trackpad.confirmSingleTap().isEmpty())
    }

    @Test
    fun secondTapReleaseEmitsOnlyHeldButtonUp() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onUp(100)
        trackpad.onDown(0f, 0f, 200)
        assertTrue(trackpad.beginPrimaryDrag().single().type == PointerAction.Type.DOWN)
        val release = trackpad.onUp(220)
        assertEquals(listOf(PointerAction.Type.UP), release.map { it.type })
        assertTrue(release.all { it.button == MouseButton.PRIMARY })
    }

    @Test
    fun movementPreventsTapAndSecondaryHoldRecognition() {
        val trackpad = TrackpadController(1920, 1080, touchSlop = 1f)
        trackpad.onDown(0f, 0f, 0)
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(10f, 0f, 100, 1920f, 1080f).single().type)
        assertTrue(trackpad.beginSecondaryHold().isEmpty())
        assertTrue(trackpad.onUp(500).isEmpty())
    }

    @Test
    fun trackpadMovementThresholdIsConfigurable() {
        val trackpad = TrackpadController(
            1920,
            1080,
            touchSlop = 2f,
            tapTimeoutMs = 100,
            scrollSlop = 5f
        )
        trackpad.onDown(0f, 0f, 0)
        assertTrue(trackpad.onMove(1f, 0f, 10, 1920f, 1080f).isEmpty())
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(3f, 0f, 20, 1920f, 1080f).single().type)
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
    fun stationarySingleLongPressIsASecondaryClickAndMovementBeforeItIsHover() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        assertEquals(PointerAction.Type.DOWN, trackpad.beginSecondaryHold().single().type)
        assertEquals(MouseButton.SECONDARY, trackpad.onUp(400).single().button)

        trackpad.onDown(0f, 0f, 500)
        assertEquals(PointerAction.Type.HOVER, trackpad.onMove(20f, 0f, 600, 1920f, 1080f).single().type)
        assertTrue(trackpad.beginSecondaryHold().isEmpty())
        assertTrue(trackpad.onUp(1000).isEmpty())
    }

    @Test
    fun secondTouchMovementContinuesDragAndLateTouchStartsOrdinaryHold() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(0f, 0f, 0)
        trackpad.onUp(100)
        trackpad.onDown(0f, 0f, 200)
        assertEquals(MouseButton.PRIMARY, trackpad.beginPrimaryDrag().single().button)
        assertEquals(PointerAction.Type.MOVE, trackpad.onMove(20f, 0f, 220, 1920f, 1080f).single().type)
        assertTrue(trackpad.beginSecondaryHold().isEmpty())
        assertEquals(MouseButton.PRIMARY, trackpad.onUp(700).single().button)
        trackpad.onDown(0f, 0f, 800)
        trackpad.onUp(900)
        trackpad.onDown(0f, 0f, 1201)
        assertEquals(MouseButton.SECONDARY, trackpad.beginSecondaryHold().single().button)
    }

    @Test
    fun dragReleaseOnCancelAndSecondFinger() {
        val trackpad = TrackpadController(1920, 1080)
        fun beginDrag(start: Long) {
            trackpad.onDown(0f, 0f, start)
            trackpad.onUp(start + 50)
            trackpad.onDown(0f, 0f, start + 100)
            assertEquals(PointerAction.Type.DOWN, trackpad.beginPrimaryDrag().single().type)
        }
        beginDrag(0)
        assertEquals(PointerAction.Type.UP, trackpad.cancel().single().type)
        assertTrue(trackpad.cancel().isEmpty())
        beginDrag(1000)
        assertEquals(PointerAction.Type.UP, trackpad.onSecondFingerDown(50f, 1500).single().type)
    }
}
