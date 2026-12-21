package com.denartes.nomad.dex

internal object PngScreenshotMetadata {
    const val HEADER_SIZE = 24
    const val MAX_DIMENSION = 8192
    const val MAX_PIXELS = 33_554_432L
    const val MAX_BYTES = 20L * 1024 * 1024
    private val SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
    )

    fun dimensions(header: ByteArray): Pair<Int, Int> {
        require(header.size >= HEADER_SIZE) { "Screenshot PNG header was incomplete." }
        require(header.copyOfRange(0, SIGNATURE.size).contentEquals(SIGNATURE)) {
            "Shell screenshot was not a PNG image."
        }
        val width = readDimension(header, 16)
        val height = readDimension(header, 20)
        require(width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION &&
            width.toLong() * height <= MAX_PIXELS
        ) { "Screenshot image dimensions exceeded the limit." }
        return width to height
    }

    private fun readDimension(header: ByteArray, offset: Int): Int =
        ((header[offset].toInt() and 0xff) shl 24) or
            ((header[offset + 1].toInt() and 0xff) shl 16) or
            ((header[offset + 2].toInt() and 0xff) shl 8) or
            (header[offset + 3].toInt() and 0xff)
}
