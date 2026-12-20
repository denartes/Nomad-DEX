package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseClickSequenceTest {
    @Test
    fun twoFingerClickFollowedBySingleFingerMovementIsButtonFreeHover() {
        val trackpad = TrackpadController(1920, 1080, touchSlop = 1f)
        val sequence = MouseClickSequence()
        trackpad.onDown(0f, 0f, 0)
        assertTrue(trackpad.onSecondFingerDown(0f, 10).isEmpty())
        val click = trackpad.onUp(50).flatMap {
            sequence.transition(it.type == PointerAction.Type.DOWN, it.button!!, it.x, it.y, 2)
        }
        assertEquals(listOf(0, 11, 12, 1), click.map { it.action })
        assertEquals(listOf(2, 2, 0, 0), click.map { it.buttonState })
        assertEquals(0, sequence.buttonState)

        trackpad.onDown(10f, 10f, 100)
        assertTrue(trackpad.onMove(10.5f, 10f, 110, 1920f, 1080f).isEmpty())
        val move = trackpad.onMove(20f, 10f, 120, 1920f, 1080f).single()
        assertEquals(PointerAction.Type.HOVER, move.type)
        val event = sequence.movement(move.x, move.y, 2)
        assertEquals(7, event.action)
        assertEquals(0, event.actionButton)
        assertEquals(0, event.buttonState)
        assertTrue(trackpad.onUp(150).isEmpty())
        assertTrue(trackpad.confirmSingleTap().isEmpty())
    }

    @Test
    fun trackpadMovementAndLongPressProduceExpectedMouseStates() {
        val trackpad = TrackpadController(1920, 1080)
        val sequence = MouseClickSequence()
        fun events(actions: List<PointerAction>): List<MouseClickEvent> = actions.flatMap {
            when (it.type) {
                PointerAction.Type.HOVER, PointerAction.Type.MOVE -> listOf(sequence.movement(it.x, it.y, 2))
                PointerAction.Type.DOWN, PointerAction.Type.UP ->
                    sequence.transition(it.type == PointerAction.Type.DOWN, it.button!!, it.x, it.y, 2)
                PointerAction.Type.SCROLL -> emptyList()
            }
        }
        trackpad.onDown(0f, 0f, 0)
        val hover = events(trackpad.onMove(20f, 0f, 100, 1920f, 1080f))
        assertEquals(listOf(7), hover.map { it.action })
        assertEquals(listOf(0), hover.map { it.buttonState })
        assertTrue(trackpad.onUp(150).isEmpty())

        trackpad.onDown(0f, 0f, 700)
        assertTrue(trackpad.onUp(750).isEmpty())
        trackpad.onDown(0f, 0f, 800)
        val drag = events(trackpad.beginPrimaryHold()) +
            events(trackpad.onMove(20f, 0f, 1200, 1920f, 1080f)) +
            events(trackpad.onUp(1250))
        assertEquals(listOf(0, 11, 2, 12, 1), drag.map { it.action })
        assertEquals(listOf(1, 1, 1, 0, 0), drag.map { it.buttonState })
        assertEquals(0, sequence.buttonState)
    }

    @Test
    fun stationaryLongPressProducesPrimaryMouseDownAndUpSequence() {
        val trackpad = TrackpadController(1920, 1080)
        val sequence = MouseClickSequence()
        trackpad.onDown(0f, 0f, 0)
        val actions = trackpad.beginPrimaryHold() + trackpad.onUp(400)
        val events = actions.flatMap {
            sequence.transition(it.type == PointerAction.Type.DOWN, it.button!!, it.x, it.y, 2)
        }
        assertEquals(listOf(0, 11, 12, 1), events.map { it.action })
        assertEquals(listOf(1, 1, 0, 0), events.map { it.buttonState })
        assertEquals(0, sequence.buttonState)
    }

    @Test
    fun doubleTapProducesExactlyTwoCompletePrimaryClicks() {
        val trackpad = TrackpadController(1920, 1080)
        val sequence = MouseClickSequence()
        trackpad.onDown(0f, 0f, 0)
        trackpad.onUp(100)
        trackpad.onDown(0f, 0f, 150)
        val actions = trackpad.doubleClick() + trackpad.onUp(200) + trackpad.confirmSingleTap()
        val events = actions.flatMap {
            sequence.transition(it.type == PointerAction.Type.DOWN, it.button!!, it.x, it.y, 2)
        }

        assertEquals(listOf(0, 11, 12, 1, 0, 11, 12, 1), events.map { it.action })
        assertEquals(listOf(1, 1, 0, 0, 1, 1, 0, 0), events.map { it.buttonState })
        assertEquals(0, sequence.buttonState)
    }

    @Test
    fun movementIsHoverUnlessAButtonIsPressed() {
        val sequence = MouseClickSequence()
        val hover = sequence.movement(10, 20, 2)
        assertEquals(7, hover.action)
        assertEquals(0, hover.buttonState)
        sequence.transition(true, MouseButton.PRIMARY, 10, 20, 2)
        assertEquals(2, sequence.movement(11, 21, 2).action)
        assertEquals(1, sequence.movement(11, 21, 2).buttonState)
        sequence.transition(false, MouseButton.PRIMARY, 11, 21, 2)
        assertEquals(7, sequence.movement(12, 22, 2).action)
        assertEquals(0, sequence.movement(12, 22, 2).buttonState)
    }

    @Test
    fun allHeldButtonsCanBeReleasedOnDisconnect() {
        val sequence = MouseClickSequence()
        sequence.transition(true, MouseButton.PRIMARY, 10, 20, 2)
        sequence.transition(true, MouseButton.SECONDARY, 10, 20, 2)
        val releases = sequence.pressedButtons().flatMap {
            sequence.transition(false, it, 10, 20, 2)
        }
        assertEquals(listOf(12, 12, 1), releases.map { it.action })
        assertEquals(0, sequence.buttonState)
        assertTrue(sequence.pressedButtons().isEmpty())
    }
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
        trackpad.onUp(100)
        val actions = trackpad.confirmSingleTap()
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
        assertTrue(trackpad.onUp(250).isEmpty())
        assertEquals(listOf(PointerAction.Type.DOWN, PointerAction.Type.UP),
            trackpad.confirmSingleTap().map { it.type })
        trackpad.onDown(20f, 30f, 600)
        assertTrue(trackpad.onUp(851).isEmpty())
    }
}
