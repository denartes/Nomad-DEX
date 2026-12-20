package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PngScreenshotMetadataTest {
    @Test
    fun readsPngDimensions() {
        assertEquals(1920 to 1080, header(1920, 1080).let(PngScreenshotMetadata::dimensions))
    }

    @Test
    fun rejectsInvalidSignatureAndOversizedDimensions() {
        val invalidSignature = header(100, 100).apply { this[0] = 0 }
        assertThrows(IllegalArgumentException::class.java) {
            PngScreenshotMetadata.dimensions(invalidSignature)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PngScreenshotMetadata.dimensions(header(PngScreenshotMetadata.MAX_DIMENSION + 1, 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PngScreenshotMetadata.dimensions(header(8192, 8192))
        }
    }

    @Test
    fun rejectsTruncatedPngHeader() {
        assertThrows(IllegalArgumentException::class.java) {
            PngScreenshotMetadata.dimensions(ByteArray(PngScreenshotMetadata.HEADER_SIZE - 1))
        }
    }

    private fun header(width: Int, height: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) +
            byteArrayOf(0, 0, 0, 13) +
            byteArrayOf(0x49, 0x48, 0x44, 0x52) +
            dimension(width) +
            dimension(height)

    private fun dimension(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte()
    )
}
