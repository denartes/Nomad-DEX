package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingEvidenceTest {
    @Test
    fun localKeyAloneNeverConfirmsPairing() {
        assertEquals(PairingEvidence.NO_IDENTITY, PairingEvidence.from(false, null, null, false))
        assertEquals(PairingEvidence.UNKNOWN, PairingEvidence.from(true, "key-a", null, false))
        assertEquals(PairingEvidence.UNKNOWN, PairingEvidence.from(true, null, null, false))
        assertEquals(PairingEvidence.IDENTITY_CHANGED, PairingEvidence.from(true, "key-b", "key-a", false))
        assertFalse(PairingEvidence.IDENTITY_CHANGED.canAttemptConnection)
        assertTrue(PairingEvidence.UNKNOWN.canAttemptConnection)
    }

    @Test
    fun failedPairingDoesNotBecomeConfirmedByKeystoreIdentity() {
        assertEquals(PairingEvidence.PAIRING_FAILED, PairingEvidence.from(true, "key-a", "key-a", true))
        assertFalse(PairingEvidence.PAIRING_FAILED.canAttemptConnection)
        assertEquals(PairingEvidence.CONFIRMED, PairingEvidence.from(true, "key-a", "key-a", false))
        assertTrue(PairingEvidence.CONFIRMED.canAttemptConnection)
        assertEquals(PairingEvidence.NO_IDENTITY, PairingEvidence.from(false, null, "key-a", false))
    }

    @Test
    fun diagnosticsIncludeNestedTlsFailureWithoutPairingCode() {
        val failure = IllegalStateException(
            "pairing code 123456",
            javax.net.ssl.SSLHandshakeException("SSLV3_ALERT_CERTIFICATE_UNKNOWN")
        )
        val details = FailureDetails.describe("Pairing", failure, "123456")
        assertTrue(details.contains("IllegalStateException"))
        assertTrue(details.contains("SSLHandshakeException: SSLV3_ALERT_CERTIFICATE_UNKNOWN"))
        assertFalse(details.contains("123456"))
    }
}
