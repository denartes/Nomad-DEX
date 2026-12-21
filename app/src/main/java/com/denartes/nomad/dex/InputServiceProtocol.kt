package com.denartes.nomad.dex

object InputServiceProtocol {
    const val PING = "PING"
    const val PONG = "PONG"

    fun ready(displayId: Int): String {
        require(displayId > 0)
        return "READY:$displayId"
    }

    fun isReady(response: String?, displayId: Int): Boolean =
        response == ready(displayId)
}

enum class MouseInputBackend(val wireValue: String) {
    MOTION("MOTION"),
    UHID("UHID");

    companion object {
        fun fromWire(value: String?): MouseInputBackend =
            entries.firstOrNull { it.wireValue == value }
                ?: error("Unsupported mouse input backend.")
    }
}
