package com.wujie.runtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 背景选区视图：
 * 显示整张图，用户可单指拖动、双指缩放；中央固定一个取景框（比例=屏幕比例）。
 * 确认时把取景框覆盖的源图区域裁出来。
 */
class CropImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val matrix = Matrix()
    private var scale = 1f
    private var transX = 0f
    private var transY = 0f
    private var minScale = 1f
    private var frameAspect = 0.46f   // 宽/高，默认竖屏比例

    // 取景框（view 坐标）
    private var frame = RectF()
    private val darkPaint = Paint().apply { color = Color.parseColor("#B3000000") }
    private val borderPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val cornerPaint = Paint().apply {
        color = Color.parseColor("#FFC107")
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val old = scale
                scale = (scale * detector.scaleFactor).coerceIn(minScale, minScale * 8f)
                // 以焦点为中心缩放
                val fx = detector.focusX
                val fy = detector.focusY
                transX = fx - (fx - transX) * (scale / old)
                transY = fy - (fy - transY) * (scale / old)
                clampTranslate()
                invalidate()
                return true
            }
        })

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    fun setBitmap(bmp: Bitmap, aspect: Float) {
        bitmap = bmp
        frameAspect = aspect
        scale = 1f
        transX = 0f
        transY = 0f
        computeFrame()
        resetToCover()
        invalidate()
    }

    private fun computeFrame() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        // 取景框宽度为 view 宽的 82%，高度按屏幕比例
        val fw = w * 0.82f
        val fh = fw / frameAspect
        // 若超高，则按高度反推
        val finalFw: Float
        val finalFh: Float
        if (fh <= h * 0.82f) {
            finalFw = fw; finalFh = fh
        } else {
            finalFh = h * 0.82f
            finalFw = finalFh * frameAspect
        }
        frame.set((w - finalFw) / 2f, (h - finalFh) / 2f,
            (w + finalFw) / 2f, (h + finalFh) / 2f)
    }

    /** 初始：让图片恰好覆盖取景框 */
    private fun resetToCover() {
        val bmp = bitmap ?: return
        val fw = frame.width()
        val fh = frame.height()
        if (fw <= 0 || fh <= 0) return
        minScale = max(fw / bmp.width, fh / bmp.height)
        scale = minScale
        transX = frame.centerX() - bmp.width * scale / 2f
        transY = frame.centerY() - bmp.height * scale / 2f
    }

    private fun clampTranslate() {
        val bmp = bitmap ?: return
        val bw = bmp.width * scale
        val bh = bmp.height * scale
        // 图必须盖住取景框：左边缘<=框左，右边缘>=框右
        transX = if (bw <= frame.width()) frame.centerX() - bw / 2f
                 else transX.coerceIn(frame.right - bw, frame.left)
        transY = if (bh <= frame.height()) frame.centerY() - bh / 2f
                 else transY.coerceIn(frame.bottom - bh, frame.top)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeFrame()
        if (bitmap != null && scale == 1f) resetToCover()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        // 画整图
        canvas.save()
        canvas.translate(transX, transY)
        canvas.scale(scale, scale)
        canvas.drawBitmap(bmp, 0f, 0f, null)
        canvas.restore()

        // 取景框外压暗
        canvas.drawRect(0f, 0f, width.toFloat(), frame.top, darkPaint)
        canvas.drawRect(0f, frame.bottom, width.toFloat(), height.toFloat(), darkPaint)
        canvas.drawRect(0f, frame.top, frame.left, frame.bottom, darkPaint)
        canvas.drawRect(frame.right, frame.top, width.toFloat(), frame.bottom, darkPaint)

        // 取景框白边 + 四角橙标
        canvas.drawRect(frame, borderPaint)
        val c = 22f
        canvas.drawLine(frame.left, frame.top, frame.left + c, frame.top, cornerPaint)
        canvas.drawLine(frame.left, frame.top, frame.left, frame.top + c, cornerPaint)
        canvas.drawLine(frame.right, frame.top, frame.right - c, frame.top, cornerPaint)
        canvas.drawLine(frame.right, frame.top, frame.right, frame.top + c, cornerPaint)
        canvas.drawLine(frame.left, frame.bottom, frame.left + c, frame.bottom, cornerPaint)
        canvas.drawLine(frame.left, frame.bottom, frame.left, frame.bottom - c, cornerPaint)
        canvas.drawLine(frame.right, frame.bottom, frame.right - c, frame.bottom, cornerPaint)
        canvas.drawLine(frame.right, frame.bottom, frame.right, frame.bottom - c, cornerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && dragging) {
                    transX += event.x - lastX
                    transY += event.y - lastY
                    lastX = event.x; lastY = event.y
                    clampTranslate()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    /** 按取景框裁出图，输出宽固定 1080，高按比例 */
    fun crop(): Bitmap? {
        val bmp = bitmap ?: return null
        // 取景框 view 坐标 → 源图坐标
        val srcLeft = (frame.left - transX) / scale
        val srcTop = (frame.top - transY) / scale
        val srcW = frame.width() / scale
        val srcH = frame.height() / scale
        val x = srcLeft.coerceIn(0f, bmp.width.toFloat())
        val y = srcTop.coerceIn(0f, bmp.height.toFloat())
        val w = min(srcW, bmp.width - x).toInt().coerceAtLeast(1)
        val h = min(srcH, bmp.height - y).toInt().coerceAtLeast(1)
        val outW = 1080
        val outH = (outW.toFloat() / frameAspect).toInt()
        return try {
            val region = Bitmap.createBitmap(bmp, x.toInt(), y.toInt(), w, h)
            val out = Bitmap.createScaledBitmap(region, outW, outH, true)
            if (region !== bmp) region.recycle()
            out
        } catch (e: Exception) {
            null
        }
    }
}
