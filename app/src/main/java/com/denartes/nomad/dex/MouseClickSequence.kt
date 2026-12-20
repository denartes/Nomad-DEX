package com.denartes.nomad.dex

data class MouseClickEvent(
    val action: Int,
    val actionButton: Int,
    val buttonState: Int,
    val x: Int,
    val y: Int,
    val displayId: Int,
    val source: Int = 0x2002
)

class MouseClickSequence {
    private val buttons = MouseButtonState()
    val buttonState: Int get() = buttons.mask

    fun movement(x: Int, y: Int, displayId: Int): MouseClickEvent {
        require(x >= 0 && y >= 0 && displayId > 0)
        return MouseClickEvent(if (buttonState == 0) 7 else 2, 0, buttonState, x, y, displayId)
    }

    fun pressedButtons(): List<MouseButton> =
        MouseButton.entries.filter { buttonState and (if (it == MouseButton.PRIMARY) 1 else 2) != 0 }

    fun restorePressed(button: MouseButton) {
        buttons.press(button)
    }

    fun transition(pressed: Boolean, button: MouseButton, x: Int, y: Int, displayId: Int): List<MouseClickEvent> {
        require(x >= 0 && y >= 0 && displayId > 0)
        val mask = if (button == MouseButton.PRIMARY) 1 else 2
        if ((buttons.mask and mask != 0) == pressed) return emptyList()
        val previousState = buttons.mask
        val state = if (pressed) buttons.press(button) else buttons.release(button)
        fun event(action: Int, actionButton: Int = 0) =
            MouseClickEvent(action, actionButton, state, x, y, displayId)
        return if (pressed) {
            buildList {
                if (previousState == 0) add(event(0))
                add(event(11, mask))
            }
        } else {
            buildList {
                add(event(12, mask))
                if (state == 0) add(event(1))
            }
        }
    }
}
