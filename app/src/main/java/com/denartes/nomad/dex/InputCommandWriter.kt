package com.denartes.nomad.dex

import java.io.Closeable
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class InputCommandWriter(
    private val onFailure: (String) -> Unit,
    private val onUnavailable: (String) -> Unit
) : Closeable {
    private val lock = Any()
    private var socket: Socket? = null
    private var closed = false
    private val executor = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1024),
        { task -> Thread(task, "NomadDEX-input-writer").apply { isDaemon = true } }
    )

    fun attach(connection: Socket): Boolean = synchronized(lock) {
        if (closed) return false
        socket = connection
        true
    }

    fun detach(connection: Socket) = synchronized(lock) {
        if (socket === connection) socket = null
    }

    fun send(command: String) {
        synchronized(lock) {
            val connection = socket
            if (connection == null || closed) {
                onUnavailable(command)
                return
            }
            try {
                executor.execute {
                    if (synchronized(lock) { socket !== connection || closed }) return@execute
                    try {
                        val output = connection.getOutputStream()
                        output.write((command + "\n").toByteArray(Charsets.US_ASCII))
                        output.flush()
                    } catch (failure: Exception) {
                        val wasActive = synchronized(lock) {
                            if (socket !== connection || closed) false else {
                                socket = null
                                true
                            }
                        }
                        runCatching { connection.close() }
                        if (wasActive) {
                            onFailure("Input socket write failed: ${failure.javaClass.simpleName}: ${failure.message ?: "no detail"}")
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                socket = null
                executor.queue.clear()
                Thread({
                    runCatching { connection.close() }
                    onFailure("Input socket closed: outgoing command queue overflow.")
                }, "NomadDEX-input-close").apply { isDaemon = true; start() }
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            val connection = socket
            socket = null
            executor.shutdownNow()
            if (connection != null) {
                Thread({ runCatching { connection.close() } }, "NomadDEX-input-close").apply {
                    isDaemon = true
                    start()
                }
            }
        }
    }
}
