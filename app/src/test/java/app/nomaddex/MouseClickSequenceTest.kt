package app.nomaddex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseClickSequenceTest {
    @Test
    fun primaryClickHasCompleteOrderedMouseSequenceAtCursor() {
        val sequence = MouseClickSequence()
        val events = sequence.transition(true, MouseButton.PRIMARY, 980, 550, 7) +
            sequence.transition(false, MouseButton.PRIMARY, 980, 550, 7)

        assertEquals(listOf(0, 11, 12, 1), events.map { it.action })
        assertEquals(listOf(0, 1, 1, 0), events.map { it.actionButton })
        assertEquals(listOf(1, 1, 0, 0), events.map { it.buttonState })
        events.forEach {
            assertEquals(980, it.x)
            assertEquals(550, it.y)
            assertEquals(7, it.displayId)
            assertEquals(0x2002, it.source)
        }
        assertEquals(0, sequence.buttonState)
    }

    @Test
    fun secondaryClickCarriesSecondaryActionButtonAndReleasesIt() {
        val sequence = MouseClickSequence()
        val down = sequence.transition(true, MouseButton.SECONDARY, 960, 540, 2)
        val up = sequence.transition(false, MouseButton.SECONDARY, 960, 540, 2)

        assertEquals(listOf(0, 11), down.map { it.action })
        assertEquals(2, down.last().actionButton)
        assertEquals(listOf(2, 2), down.map { it.buttonState })
        assertEquals(listOf(12, 1), up.map { it.action })
        assertEquals(2, up.first().actionButton)
        assertTrue(up.all { it.buttonState == 0 })
    }

    @Test
    fun simultaneousButtonsDoNotPrematurelyEndMouseGesture() {
        val sequence = MouseClickSequence()
        sequence.transition(true, MouseButton.PRIMARY, 10, 20, 2)
        assertEquals(listOf(11), sequence.transition(true, MouseButton.SECONDARY, 10, 20, 2).map { it.action })
        val primaryRelease = sequence.transition(false, MouseButton.PRIMARY, 10, 20, 2)
        assertEquals(listOf(12), primaryRelease.map { it.action })
        assertEquals(2, primaryRelease.single().buttonState)
        assertEquals(listOf(12, 1), sequence.transition(false, MouseButton.SECONDARY, 10, 20, 2).map { it.action })
    }

    @Test
    fun duplicatePhysicalButtonEventsAreIgnored() {
        val sequence = MouseClickSequence()
        sequence.transition(true, MouseButton.PRIMARY, 10, 20, 2)
        assertTrue(sequence.transition(true, MouseButton.PRIMARY, 10, 20, 2).isEmpty())
        sequence.transition(false, MouseButton.PRIMARY, 10, 20, 2)
        assertTrue(sequence.transition(false, MouseButton.PRIMARY, 10, 20, 2).isEmpty())
    }

    @Test
    fun recognisedTapTargetsIndependentCursorInsteadOfFinger() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.movePhysicalPointer(1100, 600)
        trackpad.onDown(30f, 50f, 0)
        val actions = trackpad.onUp(100)
        val sequence = MouseClickSequence()
        val events = actions.flatMap {
            sequence.transition(it.type == PointerAction.Type.DOWN, it.button!!, it.x, it.y, 2)
        }

        assertEquals(4, events.size)
        assertTrue(events.all { it.x == 1100 && it.y == 600 })
    }

    @Test
    fun tapTimingAndJitterDoNotSuppressAValidClick() {
        val trackpad = TrackpadController(1920, 1080)
        trackpad.onDown(20f, 30f, 0)
        assertTrue(trackpad.onMove(22f, 31f, 40, 1920f, 1080f).isEmpty())
        assertEquals(listOf(PointerAction.Type.DOWN, PointerAction.Type.UP), trackpad.onUp(250).map { it.type })
        trackpad.onDown(20f, 30f, 500)
        assertTrue(trackpad.onUp(751).isEmpty())
    }
}
