package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticRedactionTest {
    @Test
    fun removesTokensFromStreamResponsesAndOtherDiagnostics() {
        val token = "ab".repeat(32)
        assertEquals(
            "NOMADDEX:7:OK:1234|[redacted]|1920|1080|4321",
            redactDiagnosticTokens("NOMADDEX:7:OK:1234|$token|1920|1080|4321")
        )
        assertEquals("token=[redacted]", redactDiagnosticTokens("token=${token.uppercase()}"))
    }
}
