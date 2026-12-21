package com.denartes.nomad.dex.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UhidMouseProtocolTest {
    @Test
    fun createsCreate2Input2AndDestroyEvents() {
        val create = UhidMouseProtocol.create2("NomadDEX Mouse", "nomaddex:1234", 0x4e44, 0x4445)
        val header = ByteBuffer.wrap(create).order(ByteOrder.nativeOrder())
        assertEquals(UhidMouseProtocol.CREATE2, header.int)
        assertEquals(UhidMouseProtocol.reportDescriptor.size, header.getShort(4 + 256).toInt())
        assertEquals(UhidMouseProtocol.BUS_VIRTUAL, header.getShort(4 + 258).toInt())
        assertEquals(UhidMouseProtocol.reportDescriptor.size + 280, create.size)
        assertTrue(
            create.copyOfRange(4 + 128, 4 + 128 + "nomaddex:1234".length)
                .contentEquals("nomaddex:1234".toByteArray(Charsets.US_ASCII))
        )
        assertTrue(
            create.copyOfRange(280, create.size).contentEquals(UhidMouseProtocol.reportDescriptor)
        )

        val input = UhidMouseProtocol.input2(byteArrayOf(3, 10, -5, 1))
        val inputHeader = ByteBuffer.wrap(input).order(ByteOrder.nativeOrder())
        assertEquals(UhidMouseProtocol.INPUT2, inputHeader.int)
        assertEquals(4, inputHeader.short.toInt())
        assertTrue(input.copyOfRange(6, input.size).contentEquals(byteArrayOf(3, 10, -5, 1)))
        assertEquals(UhidMouseProtocol.DESTROY, ByteBuffer.wrap(UhidMouseProtocol.destroy())
            .order(ByteOrder.nativeOrder()).int)
    }

    @Test
    fun splitsRelativeMovementAndWheelIntoSignedReports() {
        val reports = UhidMouseProtocol.relativeReports(300, -260, buttons = 3, wheel = 130)

        assertEquals(3, reports.size)
        assertTrue(reports[0].contentEquals(byteArrayOf(3, 127, -127, 127)))
        assertTrue(reports[1].contentEquals(byteArrayOf(3, 127, -127, 3)))
        assertTrue(reports[2].contentEquals(byteArrayOf(3, 46, -6, 0)))
    }

    @Test
    fun emitsZeroMovementReportForButtonStateChange() {
        assertTrue(
            UhidMouseProtocol.relativeReports(0, 0, buttons = 2).single()
                .contentEquals(byteArrayOf(2, 0, 0, 0))
        )
    }
}
