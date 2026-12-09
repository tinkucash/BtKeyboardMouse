package com.example.btkeyboard

/**
 * Tracks Ctrl/Shift/Alt/Win toggles.
 *  - tap        -> "once": applies to the next key press, then clears itself
 *  - long-press -> "locked": stays on until toggled off
 */
class ModifierState {
    companion object {
        const val OFF = 0
        const val ONCE = 1
        const val LOCKED = 2
    }

    private var once = 0
    private var locked = 0

    @Synchronized fun current(): Int = once or locked

    @Synchronized fun state(bit: Int): Int = when {
        locked and bit != 0 -> LOCKED
        once and bit != 0 -> ONCE
        else -> OFF
    }

    @Synchronized fun tap(bit: Int) {
        if (locked and bit != 0) locked = locked and bit.inv() else once = once xor bit
    }

    @Synchronized fun lock(bit: Int) {
        once = once and bit.inv()
        locked = locked xor bit
    }

    /** Clears one-shot modifiers. Returns true if anything changed (UI needs a refresh). */
    @Synchronized fun consumeOnce(): Boolean {
        val had = once != 0
        once = 0
        return had
    }
}
