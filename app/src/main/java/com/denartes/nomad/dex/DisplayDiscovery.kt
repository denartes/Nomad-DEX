package com.denartes.nomad.dex

data class DisplayCandidate(
    val id: Int,
    val name: String,
    val width: Int,
    val height: Int
)

object DisplayDiscovery {
    fun desktopCandidate(displays: List<DisplayCandidate>): DisplayCandidate? {
        return eligibleDisplays(displays).singleOrNull()
    }

    fun namedDexDesktopCandidate(displays: List<DisplayCandidate>): DisplayCandidate? {
        return eligibleDisplays(displays)
            .filter { it.name.contains("dex", ignoreCase = true) }
            .singleOrNull()
    }

    fun desktopCandidateMatchingReceiver(
        displays: List<DisplayCandidate>,
        receiver: DisplayCandidate
    ): DisplayCandidate? {
        return eligibleDisplays(displays)
            .filter { it.id != receiver.id && it.width == receiver.width && it.height == receiver.height }
            .singleOrNull()
    }

    private fun eligibleDisplays(displays: List<DisplayCandidate>) = displays.filter {
        it.id != 0 &&
            it.width > 0 &&
            it.height > 0 &&
            !it.name.contains("scrcpydex", ignoreCase = true) &&
            !it.name.contains("wireless receiver", ignoreCase = true)
    }
}
