package com.example.btkeyboard

import android.content.Context
import android.text.InputType
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.appcompat.widget.AppCompatEditText

/**
 * An EditText that never stores text. It sits between the phone's IME (Gboard etc.) and our
 * listener, turning commits / composing updates / deletions / key events into live callbacks.
 */
class KeyCaptureEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    interface Listener {
        fun onText(text: String)
        fun onBackspace(count: Int)
        fun onKeyCode(androidKeyCode: Int)
    }

    var listener: Listener? = null

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        return CaptureConnection(base)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (AsciiToHid.fromAndroidKeyCode(keyCode) != null) {
            listener?.onKeyCode(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private inner class CaptureConnection(target: InputConnection) : InputConnectionWrapper(target, false) {

        private var composing = ""

        /** Streams the difference between the previous composing text and [newText]. */
        private fun applyComposing(newText: String) {
            var p = 0
            val max = minOf(composing.length, newText.length)
            while (p < max && composing[p] == newText[p]) p++
            val back = composing.length - p
            if (back > 0) listener?.onBackspace(back)
            if (p < newText.length) listener?.onText(newText.substring(p))
            composing = newText
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            applyComposing(text?.toString().orEmpty())
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            applyComposing(text?.toString().orEmpty())
            composing = ""
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean = true

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (beforeLength > 0) {
                listener?.onBackspace(beforeLength)
                composing = composing.dropLast(beforeLength)
            }
            repeat(afterLength) { listener?.onKeyCode(KeyEvent.KEYCODE_FORWARD_DEL) }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
            deleteSurroundingText(beforeLength, afterLength)

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) {
                composing = ""
                if (AsciiToHid.fromAndroidKeyCode(event.keyCode) != null) {
                    listener?.onKeyCode(event.keyCode)
                } else {
                    val u = event.unicodeChar
                    if (u > 0) listener?.onText(String(Character.toChars(u)))
                }
            }
            return true
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            listener?.onKeyCode(KeyEvent.KEYCODE_ENTER)
            return true
        }
    }
}
