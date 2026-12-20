package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopResolutionTest {
    @Test
    fun landscapeResolutionUsesAvailablePixelsWithoutChangingAspectRatio() {
        assertEquals(DesktopResolution(2400, 1080), DesktopResolution.matchingLandscape(1080, 2400))
        assertEquals(DesktopResolution(2400, 1080), DesktopResolution.matchingLandscape(2400, 1080))
    }

    @Test
    fun pointerCoordinatesMapThroughCenteredViewportAndClampLetterbox() {
        val viewport = DesktopViewport(1920, 1080, 2400f, 1080f)

        assertEquals(DesktopPoint(0, 0), viewport.map(120f, 0f))
        assertEquals(DesktopPoint(1919, 1079), viewport.map(2280f, 1080f))
        assertEquals(DesktopPoint(0, 540), viewport.map(0f, 540f))
    }
}
