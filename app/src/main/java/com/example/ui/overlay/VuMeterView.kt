package com.example.ui.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Segmented Green-Yellow-Red studio LED VU meter view for real-time microphone input monitoring.
 */
class VuMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var level = 0f
    private var peakHold = 0f
    private var lastUpdateMs = 0L

    private val segmentCount = 24
    private val rect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A2340.toInt()
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E676.toInt()
    }
    private val yellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD600.toInt()
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF2E54.toInt()
    }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
    }

    fun setLevel(normalizedLevel: Float) {
        val clamped = normalizedLevel.coerceIn(0f, 1f)
        val now = System.currentTimeMillis()
        if (clamped >= peakHold) {
            peakHold = clamped
            lastUpdateMs = now
        } else if (now - lastUpdateMs > 350L) {
            peakHold = max(clamped, peakHold - 0.03f)
        }
        level = clamped
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = 3f * resources.displayMetrics.density
        val totalGap = gap * (segmentCount - 1)
        val segWidth = (w - totalGap) / segmentCount
        val radius = 2.5f * resources.displayMetrics.density

        val activeSegments = (level * segmentCount).toInt()
        val peakIndex = (peakHold * (segmentCount - 1)).toInt().coerceIn(0, segmentCount - 1)

        for (i in 0 until segmentCount) {
            val left = i * (segWidth + gap)
            rect.set(left, 0f, left + segWidth, h)

            val ratio = i.toFloat() / segmentCount
            val isActive = i < activeSegments
            val paint = when {
                !isActive && !(peakHold > 0.02f && i == peakIndex) -> bgPaint
                peakHold > 0.02f && i == peakIndex -> peakPaint
                ratio < 0.60f -> greenPaint
                ratio < 0.84f -> yellowPaint
                else -> redPaint
            }
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
