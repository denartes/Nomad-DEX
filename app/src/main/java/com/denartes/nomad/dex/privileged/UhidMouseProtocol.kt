package com.denartes.nomad.dex.privileged

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object UhidMouseProtocol {
    const val CREATE2 = 11
    const val DESTROY = 1
    const val INPUT2 = 12
    const val BUS_VIRTUAL = 0x06
    const val DEVICE_NAME = "NomadDEX Virtual Mouse"

    val reportDescriptor = byteArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xa1.toByte(), 0x01, 0x09, 0x01, 0xa1.toByte(), 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03,
        0x75, 0x01, 0x81.toByte(), 0x02, 0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x81.toByte(), 0x25, 0x7f, 0x75, 0x08,
        0x95.toByte(), 0x02, 0x81.toByte(), 0x06, 0x09, 0x38, 0x15, 0x81.toByte(), 0x25,
        0x7f, 0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x06, 0xc0.toByte(), 0xc0.toByte()
    )

    fun create2(name: String, inputPort: String, vendorId: Int, productId: Int): ByteArray {
        require(name.toByteArray(Charsets.UTF_8).size <= 127)
        require(inputPort.toByteArray(Charsets.US_ASCII).size <= 63)
        require(reportDescriptor.size <= 4096)
        return ByteBuffer.allocate(4 + 276 + reportDescriptor.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                putInt(CREATE2)
                put(name.toByteArray(Charsets.UTF_8))
                position(4 + 128)
                put(inputPort.toByteArray(Charsets.US_ASCII))
                position(4 + 256)
                putShort(reportDescriptor.size.toShort())
                putShort(BUS_VIRTUAL.toShort())
                putInt(vendorId)
                putInt(productId)
                putInt(1)
                putInt(0)
                put(reportDescriptor)
            }.array()
    }

    fun destroy(): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(DESTROY).array()

    fun input2(report: ByteArray): ByteArray {
        require(report.size in 1..8)
        return ByteBuffer.allocate(6 + report.size)
            .order(ByteOrder.nativeOrder())
            .putInt(INPUT2)
            .putShort(report.size.toShort())
            .put(report)
            .array()
    }

    fun relativeReports(deltaX: Int, deltaY: Int, buttons: Int, wheel: Int = 0): List<ByteArray> {
        require(buttons in 0..7)
        val reports = mutableListOf<ByteArray>()
        var x = deltaX
        var y = deltaY
        var scroll = wheel
        do {
            val stepX = x.coerceIn(-127, 127)
            val stepY = y.coerceIn(-127, 127)
            val stepWheel = scroll.coerceIn(-127, 127)
            reports += byteArrayOf(
                buttons.toByte(),
                stepX.toByte(),
                stepY.toByte(),
                stepWheel.toByte()
            )
            x -= stepX
            y -= stepY
            scroll -= stepWheel
        } while (x != 0 || y != 0 || scroll != 0)
        return reports
    }
}
