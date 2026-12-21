package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class InputServiceProtocolTest {
    @Test
    fun readinessRequiresTheExpectedDisplay() {
        assertTrue(InputServiceProtocol.isReady("READY:2", 2))
        assertFalse(InputServiceProtocol.isReady("READY:3", 2))
        assertFalse(InputServiceProtocol.isReady(null, 2))
        assertFalse(InputServiceProtocol.isReady("INPUT: service ready", 2))
    }

    @Test
    fun backendSelectionAcceptsOnlyKnownValues() {
        assertEquals(MouseInputBackend.MOTION, MouseInputBackend.fromWire("MOTION"))
        assertEquals(MouseInputBackend.UHID_AUTO, MouseInputBackend.fromWire("UHID_AUTO"))
        assertThrows(IllegalStateException::class.java) {
            MouseInputBackend.fromWire("UHID")
        }
        assertThrows(IllegalStateException::class.java) {
            MouseInputBackend.fromWire("UNKNOWN")
        }
    }

    @Test
    fun sessionDefaultsToSamsungManagedUhidUnlessMotionFallbackIsForced() {
        assertEquals(MouseInputBackend.UHID_AUTO, MouseInputBackend.sessionDefault(false))
        assertEquals(MouseInputBackend.MOTION, MouseInputBackend.sessionDefault(true))
    }

    @Test
    fun startupSendsReadyBeforeBackendStatusAndDiagnosticsOnEveryConnection() {
        repeat(2) {
            val lines = mutableListOf<String>()
            InputServiceProtocol.sendStartup(
                2,
                "Mouse input backend requested=UHID_AUTO active=MOTION; keyboard forwarding uses MotionEvent input.",
                listOf("UHID initialization failed"),
                { lines += it },
                { lines += "INPUT: $it" }
            )
            assertEquals("READY:2", lines.first())
            val reader = StringReader(lines.joinToString("\n", postfix = "\n")).buffered()
            InputServiceProtocol.awaitReady(reader, 2) { error("Unexpected pre-ready diagnostic") }
            assertEquals(MouseInputBackend.MOTION, InputServiceProtocol.reportedBackend(reader.readLine()))
            assertEquals("INPUT: UHID initialization failed", reader.readLine())
        }
    }

    @Test
    fun acceptsEarlierServerDiagnosticsButRequiresMatchingReady() {
        val diagnostics = mutableListOf<String>()
        val reader = StringReader(
            "INPUT: Mouse input backend requested=UHID_AUTO active=UHID_AUTO; keyboard forwarding uses MotionEvent input.\n" +
                "INPUT: virtual mouse recognized\nREADY:2\nINPUT: subsequent message\n"
        ).buffered()
        InputServiceProtocol.awaitReady(reader, 2, diagnostics::add)
        assertEquals(2, diagnostics.size)
        assertEquals(MouseInputBackend.UHID_AUTO, InputServiceProtocol.reportedBackend(diagnostics.first()))
        assertEquals("INPUT: subsequent message", reader.readLine())
        assertThrows(IllegalStateException::class.java) {
            InputServiceProtocol.awaitReady(StringReader("INPUT: diagnostic\nREADY:3\n").buffered(), 2) {}
        }
        assertThrows(IllegalStateException::class.java) {
            InputServiceProtocol.awaitReady(StringReader("INPUT: Input injector initialization failed: denied\n").buffered(), 2) {}
        }
        assertThrows(IllegalStateException::class.java) {
            InputServiceProtocol.awaitReady(StringReader("INPUT: diagnostic\n".repeat(129)).buffered(), 2) {}
        }
    }

    @Test
    fun backendReportsDistinguishRequestConfirmationAndFallback() {
        assertEquals(null, InputServiceProtocol.reportedBackend("UHID requested"))
        assertEquals(null, InputServiceProtocol.reportedBackend("INPUT: unrelated active=UHID"))
        assertEquals(MouseInputBackend.MOTION, InputServiceProtocol.reportedBackend(
            "INPUT: Mouse input backend requested=UHID_AUTO active=MOTION; keyboard forwarding uses MotionEvent input."
        ))
        assertEquals(MouseInputBackend.UHID_AUTO, InputServiceProtocol.reportedBackend(
            "INPUT: Mouse input backend requested=UHID_AUTO active=UHID_AUTO; keyboard forwarding uses MotionEvent input."
        ))
        assertEquals(MouseInputBackend.MOTION, InputServiceProtocol.reportedBackend(
            "INPUT: Mouse input backend changed active=MOTION after UHID runtime failure."
        ))
    }

    @Test
    fun socketHandshakeAndCommandsWorkAfterReconnectAndFallback() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0).use { server ->
                val commands = executor.submit<List<String>> {
                    val received = mutableListOf<String>()
                    repeat(2) { connection ->
                        server.accept().use { socket ->
                            socket.soTimeout = 2_000
                            val reader = socket.getInputStream().bufferedReader()
                            val writer = socket.getOutputStream().bufferedWriter()
                            assertEquals("token", reader.readLine())
                            fun send(line: String) {
                                writer.write("$line\n")
                                writer.flush()
                            }
                            InputServiceProtocol.sendStartup(
                                2,
                                "Mouse input backend requested=UHID_AUTO active=" +
                                    if (connection == 0) "UHID_AUTO;" else "MOTION;",
                                emptyList(),
                                ::send,
                                { send("INPUT: $it") }
                            )
                            received += reader.readLine()
                            if (connection == 0) {
                                send("INPUT: Mouse input backend changed active=MOTION after UHID runtime failure.")
                            }
                            assertEquals("PING", reader.readLine())
                            send("PONG")
                        }
                    }
                    received
                }
                repeat(2) { connection ->
                    Socket("127.0.0.1", server.localPort).use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader()
                        val writer = socket.getOutputStream().bufferedWriter()
                        writer.write("token\n")
                        writer.flush()
                        InputServiceProtocol.awaitReady(reader, 2) { error("Unexpected diagnostic") }
                        assertEquals(
                            if (connection == 0) MouseInputBackend.UHID_AUTO else MouseInputBackend.MOTION,
                            InputServiceProtocol.reportedBackend(reader.readLine())
                        )
                        writer.write("D 4 5\n")
                        writer.flush()
                        if (connection == 0) {
                            assertEquals(MouseInputBackend.MOTION, InputServiceProtocol.reportedBackend(reader.readLine()))
                        }
                        writer.write("PING\n")
                        writer.flush()
                        assertEquals("PONG", reader.readLine())
                    }
                }
                assertEquals(listOf("D 4 5", "D 4 5"), commands.get(3, TimeUnit.SECONDS))
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
