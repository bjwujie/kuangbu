package com.wujie.runtrack

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 按钮外圈的环形进度。按住时从正上方顺时针走一圈，松手取消。
 * 本身不接收点击，直接盖在 ImageButton 上即可。
 */
class RingProgressView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(55, 255, 255, 255)
        strokeCap = Paint.Cap.ROUND
    }
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    var active = false
        set(value) { field = value; invalidate() }

    /** 0..1 */
    var progress = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val sw = 7f * resources.displayMetrics.density
        bgPaint.strokeWidth = sw
        fgPaint.strokeWidth = sw
        val pad = sw + 3f * resources.displayMetrics.density
        rect.set(pad, pad, w - pad, h - pad)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active) return
        canvas.drawArc(rect, 0f, 360f, false, bgPaint)
        if (progress > 0f) {
            canvas.drawArc(rect, -90f, 360f * progress, false, fgPaint)
        }
    }
}
