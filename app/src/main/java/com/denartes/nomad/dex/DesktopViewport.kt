package com.denartes.nomad.dex

data class DesktopPoint(val x: Int, val y: Int)

class DesktopViewport(
    private val desktopWidth: Int,
    private val desktopHeight: Int,
    private val viewWidth: Float,
    private val viewHeight: Float
) {
    init {
        require(desktopWidth > 0 && desktopHeight > 0 && viewWidth > 0 && viewHeight > 0)
    }

    fun map(x: Float, y: Float): DesktopPoint {
        val scale = minOf(viewWidth / desktopWidth, viewHeight / desktopHeight)
        val left = (viewWidth - desktopWidth * scale) / 2f
        val top = (viewHeight - desktopHeight * scale) / 2f
        return DesktopPoint(
            ((x - left) / scale).toInt().coerceIn(0, desktopWidth - 1),
            ((y - top) / scale).toInt().coerceIn(0, desktopHeight - 1)
        )
    }
}
