package com.wujie.runtrack

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * 计时页右侧竖向步频微调尺（像旋钮/滚轮）：
 * - 上下滑动 1 档 1 档调 BPM（100–220），白色基线固定在中央，刻度线滚动。
 * - 每变 1 档轻震一下，跑步中不用退出页面就能跟上自己的节奏。
 */
class BpmDialView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var bpm: Int = Metronome.DEFAULT_BPM
        set(value) {
            val v = value.coerceIn(Metronome.MIN_BPM, Metronome.MAX_BPM)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    var beatOn: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var onBpmChanged: ((Int) -> Unit)? = null

    private val bgLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
    }

    private var stepPx = 16f          // 每档像素（8dp）
    private var touchStartY = 0f
    private var touchStartBpm = Metronome.DEFAULT_BPM

    init {
        val d = resources.displayMetrics.density
        bgLinePaint.strokeWidth = 1.2f * d
        tickPaint.strokeWidth = 1.4f * d
        cursorPaint.strokeWidth = 2.4f * d
        numPaint.textSize = 21f * d
        labelPaint.textSize = 11f * d
        stepPx = 8f * d
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartY = event.y
                touchStartBpm = bpm
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val steps = ((touchStartY - event.y) / stepPx).roundToInt()
                val next = (touchStartBpm + steps).coerceIn(Metronome.MIN_BPM, Metronome.MAX_BPM)
                if (next != bpm) {
                    bpm = next
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onBpmChanged?.invoke(next)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val centerY = h / 2f
        val railX = w - 3f * d
        val top = 6f * d
        val bottom = h - 6f * d

        val railColor = if (beatOn) Color.parseColor("#4CD08A") else Color.parseColor("#5E646F")
        val barColor = if (beatOn) Color.parseColor("#3EB87B") else Color.parseColor("#5E646F")
        val numColor = if (beatOn) Color.WHITE else Color.parseColor("#8A909C")
        val labelColor = Color.parseColor("#9BA0AA")

        // 竖轨
        bgLinePaint.color = barColor
        canvas.drawLine(railX, top, railX, bottom, bgLinePaint)

        // 刻度：当前值居中，上下滚动；每 5 档长刻度
        tickPaint.color = railColor
        val span = ((bottom - top) / stepPx).toInt() + 2
        for (k in (bpm - span)..(bpm + span)) {
            val y = centerY + (k - bpm) * stepPx
            if (y < top || y > bottom || k < Metronome.MIN_BPM || k > Metronome.MAX_BPM) continue
            val len = if (k % 5 == 0) 22f * d else 12f * d
            canvas.drawLine(railX - len, y, railX, y, tickPaint)
        }

        // 中央当前值基线（白色高亮）
        cursorPaint.color = if (beatOn) Color.WHITE else Color.parseColor("#A6ACB6")
        canvas.drawLine(railX - 28f * d, centerY, railX + 2f * d, centerY, cursorPaint)

        // 左侧当前步频数字 + 小字标签
        val textRight = railX - 30f * d
        numPaint.color = numColor
        val fm = numPaint.fontMetrics
        val numY = centerY - (fm.ascent + fm.descent) / 2f - 4f * d
        canvas.drawText(bpm.toString(), textRight, numY, numPaint)
        labelPaint.color = labelColor
        val lfm = labelPaint.fontMetrics
        val labelY = centerY + 16f * d - (lfm.ascent + lfm.descent) / 2f
        canvas.drawText("步频", textRight, labelY, labelPaint)
    }
}
