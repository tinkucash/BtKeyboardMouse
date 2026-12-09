package com.example.btkeyboard

import android.view.KeyEvent

/** USB HID modifier bits (byte 0 of the keyboard report). */
object HidMod {
    const val CTRL = 0x01
    const val SHIFT = 0x02
    const val ALT = 0x04
    const val GUI = 0x08   // Windows key
}

/** USB HID Usage IDs, Usage Page 0x07 (Keyboard/Keypad). */
object HidKeys {
    const val ENTER = 0x28
    const val ESCAPE = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val SPACE = 0x2C
    const val PAGE_UP = 0x4B
    const val DELETE = 0x4C
    const val HOME = 0x4A
    const val END = 0x4D
    const val PAGE_DOWN = 0x4E
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52
}

data class HidKey(val modifier: Int, val usage: Int)

/**
 * Character -> HID usage lookup for a US-English keyboard layout.
 * (Windows interprets HID usages through its own active layout, so keep the PC on "US" for exact results.)
 */
object AsciiToHid {

    private val table = arrayOfNulls<HidKey>(128)

    init {
        // a-z / A-Z
        for (i in 0 until 26) {
            table['a'.code + i] = HidKey(0, 0x04 + i)
            table['A'.code + i] = HidKey(HidMod.SHIFT, 0x04 + i)
        }
        // 1-9, 0
        for (i in 0 until 9) table['1'.code + i] = HidKey(0, 0x1E + i)
        table['0'.code] = HidKey(0, 0x27)

        // Shifted number row: ! @ # $ % ^ & * ( )
        val shiftedNumbers = "!@#\$%^&*()"
        for (i in shiftedNumbers.indices) {
            table[shiftedNumbers[i].code] = HidKey(HidMod.SHIFT, 0x1E + i)
        }

        // Punctuation pairs (unshifted / shifted share the same usage)
        val plain = "-=[]\\;'`,./"
        val shifted = "_+{}|:\"~<>?"
        val usages = intArrayOf(0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38)
        for (i in plain.indices) {
            table[plain[i].code] = HidKey(0, usages[i])
            table[shifted[i].code] = HidKey(HidMod.SHIFT, usages[i])
        }

        // Whitespace / control characters
        table[' '.code] = HidKey(0, HidKeys.SPACE)
        table['\n'.code] = HidKey(0, HidKeys.ENTER)
        table['\r'.code] = HidKey(0, HidKeys.ENTER)
        table['\t'.code] = HidKey(0, HidKeys.TAB)
        table['\b'.code] = HidKey(0, HidKeys.BACKSPACE)
        table[0x1B] = HidKey(0, HidKeys.ESCAPE)
        table[0x7F] = HidKey(0, HidKeys.DELETE)
    }

    /** Returns the HID key (modifier + usage) for [c], or null if it has no US-layout key. */
    fun lookup(c: Char): HidKey? = if (c.code < 128) table[c.code] else null

    /** Maps an Android KeyEvent.KEYCODE_* to a HID usage for non-character keys. */
    fun fromAndroidKeyCode(code: Int): Int? = when (code) {
        KeyEvent.KEYCODE_DEL -> HidKeys.BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> HidKeys.DELETE
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> HidKeys.ENTER
        KeyEvent.KEYCODE_TAB -> HidKeys.TAB
        KeyEvent.KEYCODE_ESCAPE -> HidKeys.ESCAPE
        KeyEvent.KEYCODE_SPACE -> HidKeys.SPACE
        KeyEvent.KEYCODE_DPAD_UP -> HidKeys.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> HidKeys.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> HidKeys.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> HidKeys.RIGHT
        KeyEvent.KEYCODE_MOVE_HOME -> HidKeys.HOME
        KeyEvent.KEYCODE_MOVE_END -> HidKeys.END
        KeyEvent.KEYCODE_PAGE_UP -> HidKeys.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> HidKeys.PAGE_DOWN
        else -> null
    }
}
