package com.denartes.nomad.dex.privileged

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import com.denartes.nomad.dex.MouseButton
import com.denartes.nomad.dex.MouseClickSequence
import java.net.ServerSocket
import java.net.Socket

class InputClientRegistryTest {
    @Test
    fun disconnectReplacementAndStopReleaseHeldButtonsOnce() {
        val registry = InputClientRegistry()
        val releases = mutableListOf<Int>()
        fun heldSocket(): Socket {
            val socket = Socket()
            val buttons = MouseClickSequence()
            buttons.transition(true, MouseButton.PRIMARY, 3, 4, 2)
            buttons.transition(true, MouseButton.SECONDARY, 3, 4, 2)
            assertTrue(registry.replace(socket) {
                buttons.pressedButtons().forEach { button ->
                    releases.addAll(buttons.transition(false, button, 3, 4, 2).map { it.action })
                }
                assertEquals(0, buttons.buttonState)
            })
            return socket
        }
        val first = heldSocket()
        registry.release(first)
        registry.release(first)
        assertEquals(listOf(12, 12, 1), releases)
        val second = heldSocket()
        val third = heldSocket()
        assertTrue(second.isClosed)
        registry.release(second)
        registry.close()
        registry.release(third)
        assertEquals(listOf(12, 12, 1, 12, 12, 1, 12, 12, 1), releases)
        assertTrue(third.isClosed)
        assertFalse(registry.replace(Socket()))
    }

    @Test
    fun replacedClientCannotDispatchFurtherCommands() {
        val registry = InputClientRegistry()
        val first = Socket()
        val second = Socket()
        val actions = mutableListOf<String>()
        registry.replace(first) { actions.add("released") }
        registry.withActive(first) { actions.add("first") }
        registry.replace(second) { actions.add("second released") }
        registry.withActive(first) { actions.add("stale") }
        registry.withActive(second) { actions.add("second") }
        registry.close()
        assertEquals(listOf("first", "released", "second", "second released"), actions)
    }

    @Test
    fun replacementClientClosesPreviousAndStaleReleaseCannotClearCurrent() {
        ServerSocket(0).use { server ->
            val first = Socket("127.0.0.1", server.localPort)
            server.accept().use { }
            val second = Socket("127.0.0.1", server.localPort)
            server.accept().use { }
            val registry = InputClientRegistry()

            registry.replace(first)
            registry.replace(second)

            assertTrue(first.isClosed)
            assertTrue(registry.isActive(second))
            registry.release(first)
            assertTrue(registry.isActive(second))
            registry.release(second)
            assertFalse(registry.isActive(second))
            second.close()
        }
    }
}
