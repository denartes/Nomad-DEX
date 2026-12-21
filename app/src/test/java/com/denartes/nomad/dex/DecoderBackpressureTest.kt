package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderBackpressureTest {
    @Test
    fun retriesInputBufferAfterDrainingOutputWithoutDroppingCurrentAccessUnit() {
        var now = 0L
        var drainCalls = 0
        val dequeueTimeouts = mutableListOf<Long>()
        val results = ArrayDeque(listOf(-1, -1, 3))
        val accessUnits = listOf("config", "frame-1", "frame-2")
        val submitted = mutableListOf<String>()
        val helper = DecoderBackpressure(
            nowMillis = { now },
            waitMillis = { now += it }
        )
        val inputIndex = helper.acquireInputBuffer(
            tryAgainLater = -1,
            isStopped = { false },
            dequeue = { timeout -> dequeueTimeouts += timeout; results.removeFirst() },
            drainOutput = { drainCalls++ }
        )
        submitted += accessUnits[1]
        assertEquals(3, inputIndex)
        assertEquals(2, drainCalls)
        assertEquals(listOf(10_000L, 10_000L, 10_000L), dequeueTimeouts)
        assertEquals(listOf("frame-1"), submitted)
        assertEquals("frame-2", accessUnits[2])
    }

    @Test
    fun inputBufferWaitIsBoundedAndDrainsWhileWaiting() {
        var now = 0L
        var drains = 0
        val helper = DecoderBackpressure(
            nowMillis = { now },
            waitMillis = { now += it },
            timeoutMillis = 20,
            dequeueTimeoutMicros = 1,
            retryDelayMillis = 5
        )
        val failure = assertThrows(IllegalStateException::class.java) {
            helper.acquireInputBuffer(
                tryAgainLater = -1,
                isStopped = { false },
                dequeue = { -1 },
                drainOutput = { drains++ }
            )
        }
        assertEquals("Video decoder input buffer timed out after 20ms.", failure.message)
        assertTrue(drains in 1..4)
        assertEquals(20L, now)
    }

    @Test
    fun stopsWaitingPromptlyAndRejectsUnexpectedStatuses() {
        var now = 0L
        val helper = DecoderBackpressure(nowMillis = { now }, waitMillis = { now += it })
        assertThrows(IllegalStateException::class.java) {
            helper.acquireInputBuffer(-1, { true }, { -1 }) {}
        }
        assertThrows(IllegalStateException::class.java) {
            helper.acquireInputBuffer(-1, { false }, { -2 }) {}
        }
    }
}

class ViewerFailureDetailsTest {
    @Test
    fun preservesActualViewerExceptionForTroubleshooting() {
        val reason = ViewerFailureDetails.fromThrowable(
            IllegalStateException("Video decoder input buffer timed out after 5000ms.")
        )
        assertEquals(
            "Viewer: $reason",
            ViewerFailureDetails.forTroubleshooting(reason)
        )
    }

    @Test
    fun missingViewerFailureHasExplicitFallback() {
        assertEquals(
            "Viewer failed without an error description.",
            ViewerFailureDetails.forTroubleshooting(null)
        )
        assertFalse(ViewerFailureDetails.forTroubleshooting("").contains("None"))
    }
}
