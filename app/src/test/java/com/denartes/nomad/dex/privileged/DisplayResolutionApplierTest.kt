package com.denartes.nomad.dex.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayResolutionApplierTest {
    private var time = 0L
    private val applier = DisplayResolutionApplier({ time }, { time += it })

    @Test
    fun retriesWhenFirstRequestIsIgnoredDuringDisplayInitialization() {
        var attempts = 0
        val applied = applier.apply(
            isApplied = { attempts >= 2 },
            request = { attempts++ }
        )

        assertTrue(applied)
        assertEquals(2, attempts)
        assertEquals(1_000L, time)
    }

    @Test
    fun waitsForAnAsynchronousResolutionChangeWithoutUnnecessaryRetries() {
        var attempts = 0
        val applied = applier.apply(
            isApplied = { time >= 300 },
            request = { attempts++ }
        )

        assertTrue(applied)
        assertEquals(1, attempts)
        assertEquals(300L, time)
    }

    @Test
    fun failsRatherThanAcceptingAnUnchangedResolution() {
        var attempts = 0
        val applied = applier.apply(
            isApplied = { false },
            request = { attempts++ }
        )

        assertFalse(applied)
        assertEquals(15, attempts)
        assertEquals(15_000L, time)
    }

    @Test
    fun doesNotRequestAnAlreadyAppliedResolution() {
        var attempts = 0
        assertTrue(applier.apply(isApplied = { true }, request = { attempts++ }))
        assertEquals(0, attempts)
    }

    @Test
    fun propagatesCommandFailures() {
        assertThrows(IllegalStateException::class.java) {
            applier.apply(isApplied = { false }, request = { error("wm failed") })
        }
    }

    @Test
    fun includesCommandTimeInTheRetryDeadline() {
        var attempts = 0
        val applied = applier.apply(
            isApplied = { false },
            request = {
                attempts++
                time += 15_000
            }
        )

        assertFalse(applied)
        assertEquals(1, attempts)
    }
}
