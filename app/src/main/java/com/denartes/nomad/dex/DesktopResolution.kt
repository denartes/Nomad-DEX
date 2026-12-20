package com.denartes.nomad.dex

data class DesktopResolution(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0)
    }

    fun landscape(): DesktopResolution =
        if (width >= height) this else DesktopResolution(height, width)

    companion object {
        fun matchingLandscape(width: Int, height: Int): DesktopResolution =
            DesktopResolution(width, height).landscape()
    }
}
