package com.wujie.runtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 头像裁剪视图：图片可双指缩放、单指拖动，中央固定一个圆形裁剪框。
 * 确认时按裁剪框映射回源图坐标，裁出正方形再裁成圆形头像。
 */
class AvatarCropView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val matrix = Matrix()
    private val inverse = Matrix()
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private var cropRadius = 0f      // 裁剪圆半径（屏幕像素）
    private var minScale = 1f
    private var frame = RectF()      // 圆形裁剪框的外接正方形（view 坐标）

    private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val darkPaint = Paint().apply { color = Color.parseColor("#B3000000") }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cur = getScale()
                val target = (cur * detector.scaleFactor).coerceIn(minScale, minScale * 10f)
                val s = target / cur
                matrix.postScale(s, s, detector.focusX, detector.focusY)
                clampTranslate()
                invalidate()
                return true
            }
        })

    fun setBitmap(bmp: Bitmap) {
        bitmap = bmp
        computeFrame()
        resetToCover()
        invalidate()
    }

    private fun computeFrame() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val diameter = min(w, h) * 0.78f
        cropRadius = diameter / 2f
        frame.set(
            (w - diameter) / 2f, (h - diameter) / 2f,
            (w + diameter) / 2f, (h + diameter) / 2f
        )
    }

    /** 初始：让图片恰好盖满裁剪圆 */
    private fun resetToCover() {
        val bmp = bitmap ?: return
        val d = cropRadius * 2f
        if (d <= 0f) return
        minScale = max(d / bmp.width, d / bmp.height)
        matrix.reset()
        matrix.postScale(minScale, minScale)
        matrix.postTranslate(
            frame.centerX() - bmp.width * minScale / 2f,
            frame.centerY() - bmp.height * minScale / 2f
        )
    }

    private fun getScale(): Float {
        val v = FloatArray(9)
        matrix.getValues(v)
        return v[Matrix.MSCALE_X]
    }

    /** 约束平移：图片显示区域必须始终盖住裁剪圆，避免圆内出现空白 */
    private fun clampTranslate() {
        val bmp = bitmap ?: return
        val rect = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        matrix.mapRect(rect)
        var dx = 0f
        var dy = 0f
        if (rect.left > frame.left) dx = frame.left - rect.left
        if (rect.right < frame.right) dx = frame.right - rect.right
        if (rect.top > frame.top) dy = frame.top - rect.top
        if (rect.bottom < frame.bottom) dy = frame.bottom - rect.bottom
        matrix.postTranslate(dx, dy)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeFrame()
        if (bitmap != null && getScale() == 1f) resetToCover()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return

        canvas.save()
        canvas.concat(matrix)
        canvas.drawBitmap(bmp, 0f, 0f, imgPaint)
        canvas.restore()

        // 圆外压暗：整屏矩形挖掉中间的圆
        val path = Path().apply {
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            addCircle(frame.centerX(), frame.centerY(), cropRadius, Path.Direction.CCW)
        }
        canvas.drawPath(path, darkPaint)

        val cx = frame.centerX()
        val cy = frame.centerY()
        val r = cropRadius
        canvas.drawCircle(cx, cy, r, circlePaint)
        // 九宫格辅助线
        val t = r * 2f / 3f
        canvas.drawLine(cx - r, cy - t, cx + r, cy - t, gridPaint)
        canvas.drawLine(cx - r, cy + t, cx + r, cy + t, gridPaint)
        canvas.drawLine(cx - t, cy - r, cx - t, cy + r, gridPaint)
        canvas.drawLine(cx + t, cy - r, cx + t, cy + r, gridPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && dragging) {
                    matrix.postTranslate(event.x - lastX, event.y - lastY)
                    lastX = event.x; lastY = event.y
                    clampTranslate()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    /** 按当前裁剪圆位置把选中区域裁成圆形头像 */
    fun cropCircle(): Bitmap? {
        val bmp = bitmap ?: return null
        matrix.invert(inverse)
        val pts = floatArrayOf(frame.left, frame.top, frame.right, frame.bottom)
        inverse.mapPoints(pts)
        val x = pts[0].coerceIn(0f, bmp.width.toFloat()).toInt()
        val y = pts[1].coerceIn(0f, bmp.height.toFloat()).toInt()
        val w = min(pts[2].toInt() - x, bmp.width - x).coerceAtLeast(1)
        val h = min(pts[3].toInt() - y, bmp.height - y).coerceAtLeast(1)
        val side = minOf(w, h)
        val square = Bitmap.createBitmap(bmp, x, y, side, side)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        c.drawCircle(side / 2f, side / 2f, side / 2f, paint)
        return out
    }
}
