package com.denartes.nomad.dex

import com.denartes.nomad.dex.privileged.UhidMouseProtocol

internal data class MouseDeviceInfo(
    val id: Int,
    val name: String,
    val descriptor: String,
    val vendorId: Int,
    val productId: Int,
    val sources: Int,
    val external: Boolean,
    val virtual: Boolean,
    val enabled: Boolean,
    val mouseSource: Boolean
) {
    val classification: String
        get() = when {
            name == UhidMouseProtocol.DEVICE_NAME -> "nomaddex-uhid"
            virtual -> "virtual"
            !enabled -> "disabled"
            !external -> "internal"
            !mouseSource -> "not-mouse"
            else -> "external-mouse"
        }

    val isHardwareMouse: Boolean get() = classification == "external-mouse"
}

internal fun customCursorVisible(
    hardwareMousePresent: Boolean,
    confirmedBackend: MouseInputBackend?,
    nativePointerVerified: Boolean = false
): Boolean =
    !hardwareMousePresent && !(confirmedBackend == MouseInputBackend.UHID && nativePointerVerified)
