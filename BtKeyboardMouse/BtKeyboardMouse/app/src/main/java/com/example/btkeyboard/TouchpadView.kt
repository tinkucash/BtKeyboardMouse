package com.example.btkeyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Touch surface:
 *  - 1-finger drag      -> relative pointer movement
 *  - 1-finger tap       -> left click
 *  - 2-finger tap       -> right click
 *  - 2-finger vertical  -> scroll
 */
class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onMove(dx: Int, dy: Int)
        fun onScroll(ticks: Int)
        fun onTap()
        fun onTwoFingerTap()
    }

    var listener: Listener? = null
    var sensitivity = 1.7f
    /** true: content follows fingers (phone-style). false: classic wheel direction. */
    var naturalScroll = true

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val tapTimeoutMs = 250L
    private val scrollStepPx = 16f * density

    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var accX = 0f
    private var accY = 0f

    private var multi = false
    private var multiStart = 0L
    private var scrolled = false
    private var startMidY = 0f
    private var lastMidY = 0f
    private var scrollAcc = 0f

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55888888
        textAlign = Paint.Align.CENTER
        textSize = 16f * density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawText("Touchpad", cx, cy - 8f * density, hintPaint)
        canvas.drawText("tap = click · 2-finger tap = right click · 2-finger drag = scroll", cx, cy + 16f * density,
            hintPaint.apply { textSize = 11f * density })
        hintPaint.textSize = 16f * density
    }

    private fun midY(e: MotionEvent): Float = (e.getY(0) + e.getY(1)) / 2f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = e.eventTime
                downX = e.x; downY = e.y
                lastX = e.x; lastY = e.y
                moved = false
                multi = false
                scrolled = false
                accX = 0f; accY = 0f; scrollAcc = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!multi && e.pointerCount == 2) {
                    multi = true
                    multiStart = e.eventTime
                    scrolled = false
                    scrollAcc = 0f
                    startMidY = midY(e)
                    lastMidY = startMidY
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (multi) {
                    if (e.pointerCount >= 2) {
                        val my = midY(e)
                        val dy = my - lastMidY
                        lastMidY = my
                        if (!scrolled && abs(my - startMidY) > slop) scrolled = true
                        if (scrolled) {
                            scrollAcc += dy
                            val ticks = (scrollAcc / scrollStepPx).toInt()
                            if (ticks != 0) {
                                scrollAcc -= ticks * scrollStepPx
                                listener?.onScroll(if (naturalScroll) ticks else -ticks)
                            }
                        }
                    }
                } else {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    lastX = e.x; lastY = e.y
                    if (!moved && hypot(e.x - downX, e.y - downY) > slop) moved = true
                    if (moved) emitMove(dx, dy)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (multi && e.pointerCount == 2 && !scrolled &&
                    e.eventTime - multiStart < tapTimeoutMs
                ) {
                    listener?.onTwoFingerTap()
                    scrolled = true // prevents a second trigger / stray scroll
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!multi && !moved && e.eventTime - downTime < tapTimeoutMs) {
                    listener?.onTap()
                    performClick()
                }
                multi = false
            }

            MotionEvent.ACTION_CANCEL -> {
                multi = false
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun emitMove(dx: Float, dy: Float) {
        val norm = density / 2.6f
        val speed = hypot(dx, dy) / norm
        val gain = sensitivity * (1f + min(speed / 20f, 1.5f)) / norm
        accX += dx * gain
        accY += dy * gain
        val ix = accX.toInt()
        val iy = accY.toInt()
        if (ix != 0 || iy != 0) {
            accX -= ix
            accY -= iy
            listener?.onMove(ix, iy)
        }
    }
}
