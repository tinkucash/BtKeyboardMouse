package com.example.btkeyboard

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View

/** Fires [action] on press, then repeats while held (like a real keyboard). */
class RepeatTouchListener(
    private val initialDelayMs: Long = 400,
    private val intervalMs: Long = 45,
    private val action: () -> Unit
) : View.OnTouchListener {

    private val handler = Handler(Looper.getMainLooper())
    private val repeater = object : Runnable {
        override fun run() {
            action()
            handler.postDelayed(this, intervalMs)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.isPressed = true
                action()
                handler.postDelayed(repeater, initialDelayMs)
            }
            MotionEvent.ACTION_UP -> {
                v.isPressed = false
                handler.removeCallbacks(repeater)
                v.performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                handler.removeCallbacks(repeater)
            }
        }
        return true
    }
}
