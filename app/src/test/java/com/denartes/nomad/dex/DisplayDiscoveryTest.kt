package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayDiscoveryTest {
    @Test
    fun selectsOnlyNonPrimaryNonReceiverDisplay() {
        val desktop = DisplayCandidate(2, "Built-in Screen", 1920, 1080)
        val displays = listOf(
            DisplayCandidate(0, "Built-in Screen", 1080, 2340),
            desktop,
            DisplayCandidate(7, "ScrcpyDeX wireless receiver", 1920, 1080)
        )

        assertEquals(desktop, DisplayDiscovery.desktopCandidate(displays))
    }

    @Test
    fun refusesAmbiguousOrPrimaryOnlyDisplayLists() {
        assertNull(
            DisplayDiscovery.desktopCandidate(
                listOf(
                    DisplayCandidate(0, "Phone", 1080, 2340),
                    DisplayCandidate(2, "External", 1920, 1080),
                    DisplayCandidate(3, "Presentation", 1920, 1080)
                )
            )
        )
        assertNull(DisplayDiscovery.desktopCandidate(listOf(DisplayCandidate(0, "Phone", 1080, 2340))))
    }

    @Test
    fun identifiesAnExistingDesktopOnlyByItsDexName() {
        val displays = listOf(
            DisplayCandidate(0, "Phone", 1080, 2340),
            DisplayCandidate(2, "Samsung DeX", 1920, 1080),
            DisplayCandidate(7, "ScrcpyDeX wireless receiver", 1920, 1080)
        )

        assertEquals(DisplayCandidate(2, "Samsung DeX", 1920, 1080), DisplayDiscovery.namedDexDesktopCandidate(displays))
        assertNull(DisplayDiscovery.namedDexDesktopCandidate(displays + DisplayCandidate(3, "Another DeX", 1920, 1080)))
    }

    @Test
    fun identifiesStableDesktopByReceiverDimensionsWithoutHardcodedId() {
        val displays = listOf(
            DisplayCandidate(0, "Phone", 1080, 2340),
            DisplayCandidate(2, "Secondary display", 1920, 1080),
            DisplayCandidate(11, "ScrcpyDeX wireless receiver", 1920, 1080)
        )
        val receiver = displays.last()

        assertEquals(
            displays[1],
            DisplayDiscovery.desktopCandidateMatchingReceiver(displays, receiver)
        )
        assertNull(
            DisplayDiscovery.desktopCandidateMatchingReceiver(
                displays + DisplayCandidate(4, "External monitor", 1920, 1080),
                receiver
            )
        )
    }
}
