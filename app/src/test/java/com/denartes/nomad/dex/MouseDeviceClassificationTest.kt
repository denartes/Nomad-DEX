package com.denartes.nomad.dex

import com.denartes.nomad.dex.privileged.UhidMouseProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseDeviceClassificationTest {
    private val mouse = MouseDeviceInfo(
        id = 4,
        name = "External mouse",
        descriptor = "external",
        vendorId = 123,
        productId = 456,
        sources = 0x2002,
        external = true,
        virtual = false,
        enabled = true,
        mouseSource = true
    )

    @Test
    fun internalMouseAndTouchpadCompositeIsNotPhysicalMouse() {
        val device = mouse.copy(id = 2, sources = 0x0010210b, external = false)
        assertEquals("internal", device.classification)
        assertFalse(device.isHardwareMouse)
        assertTrue(customCursorVisible(device.isHardwareMouse, MouseInputBackend.MOTION))
    }

    @Test
    fun onlyEnabledExternalNonVirtualMouseIsCounted() {
        assertTrue(mouse.isHardwareMouse)
        assertEquals("disabled", mouse.copy(enabled = false).classification)
        assertEquals("virtual", mouse.copy(virtual = true).classification)
        assertEquals("not-mouse", mouse.copy(mouseSource = false).classification)
        assertEquals("nomaddex-uhid", mouse.copy(name = UhidMouseProtocol.DEVICE_NAME).classification)
        assertFalse(mouse.copy(name = UhidMouseProtocol.DEVICE_NAME).isHardwareMouse)
    }

    @Test
    fun cursorVisibilityTracksConfirmedBackendAndHardwarePresence() {
        assertTrue(customCursorVisible(false, null))
        assertTrue(customCursorVisible(false, MouseInputBackend.MOTION))
        assertTrue(customCursorVisible(false, MouseInputBackend.UHID))
        assertFalse(customCursorVisible(false, MouseInputBackend.UHID, nativePointerVerified = true))
        assertTrue(customCursorVisible(false, MouseInputBackend.MOTION))
        assertFalse(customCursorVisible(true, MouseInputBackend.MOTION))
        assertTrue(customCursorVisible(false, MouseInputBackend.MOTION))
    }
}
