package app.nomaddex.privileged

import java.net.Socket

internal class InputClientRegistry {
    @Volatile
    private var active: Socket? = null

    @Synchronized
    fun replace(socket: Socket) {
        val previous = active
        active = socket
        if (previous != null && previous !== socket) runCatching { previous.close() }
    }

    fun isActive(socket: Socket): Boolean = active === socket

    @Synchronized
    fun release(socket: Socket) {
        if (active === socket) active = null
    }

    @Synchronized
    fun close() {
        val socket = active
        active = null
        runCatching { socket?.close() }
    }
}
