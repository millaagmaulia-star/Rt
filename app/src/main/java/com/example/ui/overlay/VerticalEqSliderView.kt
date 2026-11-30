package com.example.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Custom vertical EQ fader slider (-12 dB to +12 dB) built specifically for WindowManager overlays.
 */
class VerticalEqSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var minDb: Float = -15f
    var maxDb: Float = 15f

    var valueDb: Float = 0f
        set(value) {
            val clamped = value.coerceIn(minDb, maxDb)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var onValueChanged: ((Float) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1D2948.toInt()
    }
    private val boostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00F0FF.toInt()
    }
    private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF2A85.toInt()
    }
    private val centerTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5D6F9B.toInt()
        strokeWidth = 2f
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00F0FF.toInt()
        style = Paint.Style.STROKE
    }

    private val trackRect = RectF()
    private val fillRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val thumbRadius = 8f * density
        val trackHalfWidth = 3f * density
        val topPad = thumbRadius + 2f * density
        val bottomPad = h - thumbRadius - 2f * density
        val usableHeight = (bottomPad - topPad).coerceAtLeast(1f)
        val centerX = w / 2f
        val centerY = topPad + usableHeight / 2f

        // Background track
        trackRect.set(centerX - trackHalfWidth, topPad, centerX + trackHalfWidth, bottomPad)
        canvas.drawRoundRect(trackRect, trackHalfWidth, trackHalfWidth, trackPaint)

        // 0 dB center marker line
        canvas.drawLine(centerX - 10f * density, centerY, centerX + 10f * density, centerY, centerTickPaint)

        val norm = (valueDb - minDb) / (maxDb - minDb) // 0 at bottom (-12dB), 1 at top (+12dB)
        val thumbY = bottomPad - norm * usableHeight

        if (valueDb >= 0f) {
            fillRect.set(centerX - trackHalfWidth, thumbY, centerX + trackHalfWidth, centerY)
            canvas.drawRoundRect(fillRect, trackHalfWidth, trackHalfWidth, boostPaint)
            thumbStrokePaint.color = 0xFF00F0FF.toInt()
        } else {
            fillRect.set(centerX - trackHalfWidth, centerY, centerX + trackHalfWidth, thumbY)
            canvas.drawRoundRect(fillRect, trackHalfWidth, trackHalfWidth, cutPaint)
            thumbStrokePaint.color = 0xFFFF2A85.toInt()
        }

        thumbStrokePaint.strokeWidth = 2.5f * density
        canvas.drawCircle(centerX, thumbY, thumbRadius, thumbFillPaint)
        canvas.drawCircle(centerX, thumbY, thumbRadius, thumbStrokePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val density = resources.displayMetrics.density
                val thumbRadius = 8f * density
                val topPad = thumbRadius + 2f * density
                val bottomPad = height.toFloat() - thumbRadius - 2f * density
                val usableHeight = (bottomPad - topPad).coerceAtLeast(1f)

                val clampedY = event.y.coerceIn(topPad, bottomPad)
                val norm = 1f - (clampedY - topPad) / usableHeight
                val rawDb = minDb + norm * (maxDb - minDb)
                // Snap to 0.5 dB steps for crisp control
                val snappedDb = (rawDb * 2f).roundToInt() / 2f
                if (snappedDb != valueDb) {
                    valueDb = snappedDb
                    onValueChanged?.invoke(snappedDb)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
