package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class InputCommandWriterTest {
    @Test
    fun sendsUiCommandsOverLoopbackSocket() {
        ServerSocket(0).use { server ->
            Socket("127.0.0.1", server.localPort).use { client ->
                server.accept().use { peer ->
                    peer.soTimeout = 3_000
                    val writer = InputCommandWriter({ error(it) }, { error(it) })
                    try {
                        writer.attach(client)
                        writer.send("D 25 30")
                        writer.send("U 25 30")
                        val reader = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
                        assertEquals("D 25 30", reader.readLine())
                        assertEquals("U 25 30", reader.readLine())
                    } finally {
                        writer.close()
                    }
                }
            }
        }
    }

    @Test
    fun uiEventsAreWrittenInOrderOnBackgroundThread() {
        val writes = Collections.synchronizedList(mutableListOf<String>())
        val threads = Collections.synchronizedList(mutableListOf<Thread>())
        val done = CountDownLatch(3)
        val socket = TestSocket(object : OutputStream() {
            override fun write(value: Int) = error("Unexpected single-byte write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                writes.add(String(bytes, offset, length, Charsets.US_ASCII))
                threads.add(Thread.currentThread())
                done.countDown()
            }
        })
        val writer = InputCommandWriter({ error(it) }, { error(it) })
        try {
            assertTrue(writer.attach(socket))
            val uiThread = Thread.currentThread()
            writer.send("H 10 20")
            writer.send("D 10 20")
            writer.send("U 10 20")
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("H 10 20\n", "D 10 20\n", "U 10 20\n"), writes)
            assertTrue(threads.all { it !== uiThread && it.name == "NomadDEX-input-writer" })
        } finally {
            writer.close()
        }
    }

    @Test
    fun pendingCommandsAreNotSentToReplacementConnection() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replacementWritten = CountDownLatch(1)
        val oldWrites = Collections.synchronizedList(mutableListOf<String>())
        val newWrites = Collections.synchronizedList(mutableListOf<String>())
        val old = TestSocket(object : OutputStream() {
            override fun write(value: Int) = error("Unexpected single-byte write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                oldWrites.add(String(bytes, offset, length, Charsets.US_ASCII))
                started.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
            }
        })
        val replacement = TestSocket(object : OutputStream() {
            override fun write(value: Int) = error("Unexpected single-byte write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                newWrites.add(String(bytes, offset, length, Charsets.US_ASCII))
                replacementWritten.countDown()
            }
        })
        val writer = InputCommandWriter({ error(it) }, { error(it) })
        try {
            writer.attach(old)
            writer.send("D 1 1")
            assertTrue(started.await(3, TimeUnit.SECONDS))
            writer.send("U 1 1")
            writer.detach(old)
            writer.attach(replacement)
            writer.send("H 2 2")
            release.countDown()
            assertTrue(replacementWritten.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("D 1 1\n"), oldWrites)
            assertEquals(listOf("H 2 2\n"), newWrites)
        } finally {
            release.countDown()
            writer.close()
        }
    }

    @Test
    fun queueOverflowDisconnectsAndDropsPendingCommands() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val message = AtomicReference<String>()
        val socket = TestSocket(object : OutputStream() {
            override fun write(value: Int) = error("Unexpected single-byte write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                started.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
            }
        })
        val writer = InputCommandWriter({ message.set(it); failed.countDown() }, {})
        try {
            writer.attach(socket)
            writer.send("H 1 1")
            assertTrue(started.await(3, TimeUnit.SECONDS))
            repeat(1025) { writer.send("M 1 1") }
            release.countDown()
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            assertTrue(socket.closed)
            assertTrue(message.get().contains("overflow"))
        } finally {
            release.countDown()
            writer.close()
        }
    }

    @Test
    fun closeInterruptsBlockedWriteWithoutSocketOperationsOnCaller() {
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeThread = AtomicReference<Thread>()
        val socket = object : Socket() {
            override fun getOutputStream(): OutputStream = object : OutputStream() {
                override fun write(value: Int) = error("Unexpected single-byte write")
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    started.countDown()
                    while (closed.count > 0) {
                        try {
                            closed.await()
                        } catch (_: InterruptedException) {
                        }
                    }
                }
            }
            override fun close() {
                closeThread.set(Thread.currentThread())
                closed.countDown()
            }
        }
        val writer = InputCommandWriter({ error(it) }, { error(it) })
        try {
            writer.attach(socket)
            writer.send("H 1 1")
            assertTrue(started.await(3, TimeUnit.SECONDS))
            val caller = Thread.currentThread()
            writer.close()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertTrue(closeThread.get() !== caller)
        } finally {
            writer.close()
        }
    }

    @Test
    fun failedWriteClosesConnectionAndSubsequentCommandsAreUnavailable() {
        val failed = CountDownLatch(1)
        val message = AtomicReference<String>()
        val unavailable = mutableListOf<String>()
        val socket = TestSocket(object : OutputStream() {
            override fun write(value: Int) = throw IOException("broken pipe")
            override fun write(bytes: ByteArray, offset: Int, length: Int) = throw IOException("broken pipe")
        })
        val writer = InputCommandWriter({ message.set(it); failed.countDown() }, { unavailable.add(it) })
        try {
            writer.attach(socket)
            writer.send("D 1 1")
            assertTrue(failed.await(3, TimeUnit.SECONDS))
            assertTrue(socket.closed)
            assertTrue(message.get().contains("broken pipe"))
            writer.send("U 1 1")
            assertEquals(listOf("U 1 1"), unavailable)
            writer.close()
            assertFalse(writer.attach(TestSocket(object : OutputStream() {
                override fun write(value: Int) = Unit
            })))
        } finally {
            writer.close()
        }
    }

    private class TestSocket(private val output: OutputStream) : Socket() {
        @Volatile var closed = false
        override fun getOutputStream(): OutputStream = output
        override fun close() { closed = true }
    }
}
