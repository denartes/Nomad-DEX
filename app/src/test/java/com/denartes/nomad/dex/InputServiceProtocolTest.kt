package com.denartes.nomad.dex

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputServiceProtocolTest {
    @Test
    fun readinessRequiresTheExpectedDisplay() {
        assertTrue(InputServiceProtocol.isReady("READY:2", 2))
        assertFalse(InputServiceProtocol.isReady("READY:3", 2))
        assertFalse(InputServiceProtocol.isReady(null, 2))
        assertFalse(InputServiceProtocol.isReady("INPUT: service ready", 2))
    }
}
