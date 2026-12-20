package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbEndpointTest {
    @Test
    fun discoveredEndpointTakesPrecedenceOverManualFallback() {
        val endpoint = AdbEndpoint.select(45185, 5555, 1234)

        assertEquals(45185, endpoint?.port)
        assertEquals(1234L, endpoint?.discoveredAtMillis)
        assertFalse(endpoint?.manualFallback ?: true)
    }

    @Test
    fun manualFallbackIsMarkedWhenNoServiceIsAdvertised() {
        val endpoint = AdbEndpoint.select(null, 5555, 1234)

        assertEquals(5555, endpoint?.port)
        assertTrue(endpoint?.manualFallback ?: false)
    }

    @Test
    fun endpointIsAbsentWhenNeitherDiscoveryNorFallbackIsAvailable() {
        assertNull(AdbEndpoint.select(null, null, 1234))
    }
}
