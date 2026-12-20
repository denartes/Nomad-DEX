package com.denartes.nomad.dex.privileged

import java.net.Socket

internal class InputClientRegistry {
    @Volatile
    private var active: Socket? = null
    private var cleanup: (() -> Unit)? = null
    private var closed = false

    @Synchronized
    fun replace(socket: Socket, onRelease: () -> Unit = {}): Boolean {
        if (closed) return false
        val previous = active
        if (previous != null && previous !== socket) runCatching { previous.close() }
        cleanup?.invoke()
        active = socket
        cleanup = onRelease
        return true
    }

    fun isActive(socket: Socket): Boolean = active === socket

    @Synchronized
    fun withActive(socket: Socket, action: () -> Unit) {
        if (active === socket) action()
    }

    @Synchronized
    fun release(socket: Socket) {
        if (active === socket) {
            active = null
            val onRelease = cleanup
            cleanup = null
            onRelease?.invoke()
        }
    }

    @Synchronized
    fun close() {
        closed = true
        val socket = active
        active = null
        runCatching { socket?.close() }
        val onRelease = cleanup
        cleanup = null
        onRelease?.invoke()
    }
}
