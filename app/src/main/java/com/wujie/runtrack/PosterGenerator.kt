package com.wujie.runtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.content.res.ResourcesCompat
import kotlin.math.max

/** 海报风格：三种模式共用同一套排版骨架，只换背景层与配色 */
enum class PosterStyle(val value: Int) {
    DAY(0),      // 日跑：淡绿渐变 + 白卡 + 深色字
    NIGHT(1),    // 夜跑：深色卡 + 浅色字 + 青绿大数字（地图与轨迹本身不改）
    CUSTOM(2);   // 自定义：相册照片铺底 + 半透明地图 + 渐变过渡到磨砂卡

    companion object {
        fun from(value: Int): PosterStyle = values().firstOrNull { it.value == value } ?: DAY
    }
}

/**
 * 分享海报：上半张地图（带按配速变色的轨迹），下半张数据卡。
 * mapBitmap 为 null 时（地图还没渲染/没网）退化成纯色底 + 自绘轨迹，仍能分享。
 * privacy=true 时把起点终点附近的一段裁掉，避免暴露住址。
 * customBitmap 只在 CUSTOM 模式生效，作为地图下方的淡淡背景。
 */
object PosterGenerator {

    private const val W = 1080
    private const val H = 1600
    private const val MAP_H = 980f

    fun generate(
        context: Context,
        record: TrackRecord,
        privacy: Boolean = true,
        mapBitmap: Bitmap? = null,
        style: PosterStyle = PosterStyle.DAY,
        customBitmap: Bitmap? = null
    ): Bitmap {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // 数字字体与主页保持一致（主页布局用 @font/abel_regular）
        val numTypeface = ResourcesCompat.getFont(context, R.font.abel_regular)

        val isNight = style == PosterStyle.NIGHT
        val isCustom = style == PosterStyle.CUSTOM

        // ---- 上半部分：自定义照片（可选）→ 地图 ----
        if (isCustom && customBitmap != null && customBitmap.width > 0 && customBitmap.height > 0) {
            drawCover(c, customBitmap, W.toFloat(), MAP_H)
        }
        if (mapBitmap != null && mapBitmap.width > 0 && mapBitmap.height > 0) {
            val mapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            // 自定义模式让地图半透明，照片淡淡透出来；另外两种模式地图完全不透明
            mapPaint.alpha = if (isCustom) 205 else 255
            drawCover(c, mapBitmap, W.toFloat(), MAP_H, mapPaint)
        } else {
            // 没有地图截图时的退化画法。自定义模式整屏填色会把用户照片盖掉，
            // 所以照片已经铺过时只在上面压一层淡暗色保证轨迹可见，不再填满整屏。
            val hasCustomPhoto = isCustom && customBitmap != null &&
                customBitmap.width > 0 && customBitmap.height > 0
            if (hasCustomPhoto) {
                c.drawRect(0f, 0f, W.toFloat(), MAP_H,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 0, 0, 0) })
            } else {
                c.drawColor(if (isNight) Color.rgb(24, 34, 42) else Color.rgb(232, 238, 243))
            }
            drawFallbackTrack(c, record, privacy, isNight || hasCustomPhoto)
        }

        // 顶部遮罩：日跑用淡绿渐变配深色字；夜跑/自定义用暗色渐变配白字
        val topH = 320f
        val topColors = when {
            isNight -> intArrayOf(Color.argb(150, 0, 0, 0), Color.TRANSPARENT)
            isCustom -> intArrayOf(Color.argb(110, 0, 0, 0), Color.TRANSPARENT)
            else -> intArrayOf(Color.argb(205, 216, 246, 228), Color.TRANSPARENT)
        }
        c.drawRect(0f, 0f, W.toFloat(), topH, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, topH, topColors[0], topColors[1], Shader.TileMode.CLAMP)
        })

        // 品牌角标 + 主题短句
        val brandText = if (isNight) "旷步夜跑" else "旷步户外跑"
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight || isCustom) Color.WHITE else Color.rgb(23, 48, 42)
            textSize = if (style == PosterStyle.DAY) 52f else 46f
            isFakeBoldText = true
            setShadowLayer(
                8f, 0f, 2f,
                if (isNight || isCustom) Color.argb(170, 0, 0, 0) else Color.argb(120, 255, 255, 255)
            )
        }
        c.drawText(brandText, 60f, 110f, brandPaint)
        brandPaint.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)

        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight || isCustom) Color.argb(235, 255, 255, 255) else Color.rgb(46, 74, 64)
            textSize = if (style == PosterStyle.DAY) 30f else 28f
            setShadowLayer(6f, 0f, 1f, if (isNight || isCustom) Color.argb(150, 0, 0, 0) else Color.TRANSPARENT)
            c.drawText("以步为尺，心自旷然", 60f, 162f, this)
            setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }

        // ---- 下半部分：数据卡 ----
        // 夜跑深卡、自定义半透明磨砂绿卡、日跑白卡
        val cardColor = when {
            isNight -> Color.rgb(20, 35, 44)
            isCustom -> Color.argb(234, 234, 249, 241)
            else -> Color.WHITE
        }
        // 卡片外那圈留白必须是不透明像素：微信把 PNG 透明区按白底合成，
        // 会把圆角白卡"填平"成直角矩形。三种模式各铺自己的边框底色。
        val frameColor = when {
            isNight -> Color.rgb(11, 20, 26)      // 夜跑：深蓝底，深卡圆角才能显出来
            isCustom -> Color.rgb(222, 243, 231)  // 自定义：浅绿磨砂边框
            else -> Color.rgb(214, 244, 226)      // 日跑：淡绿边框，和顶部渐变呼应
        }
        c.drawRect(0f, MAP_H - 30f, W.toFloat(), H.toFloat(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = frameColor })
        c.drawRoundRect(30f, MAP_H - 30f, W - 30f, H - 30f, 44f, 44f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor })

        val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight) Color.rgb(95, 227, 196) else Color.rgb(30, 36, 44)
            typeface = numTypeface
        }
        val gray = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight) Color.rgb(162, 186, 190) else Color.rgb(144, 147, 153)
        }

        // 大号距离
        dark.textSize = 160f
        dark.isFakeBoldText = true
        c.drawText(record.distanceText(), 90f, MAP_H + 160f, dark)
        val distW = dark.measureText(record.distanceText())
        dark.textSize = 46f
        dark.isFakeBoldText = false
        if (isNight) dark.color = Color.rgb(205, 232, 228)
        c.drawText("公里", 100f + distW, MAP_H + 158f, dark)

        // 日期 + 账号：放在头像左侧，避免被圆头像盖住
        gray.textSize = 30f
        val dateText = record.dateText()
        val rightEdge = W - 220f
        c.drawText(dateText, rightEdge - gray.measureText(dateText), MAP_H + 78f, gray)
        // 昵称：读用户资料页设置
        val who = UserPrefs.getNickname(context)
        gray.textSize = 28f
        c.drawText(who, rightEdge - gray.measureText(who), MAP_H + 128f, gray)

        // 头像：优先用户自定义头像，没有则用 app 图标
        try {
            val src: Bitmap? = UserPrefs.loadAvatar(context) ?: run {
                val drawable = androidx.core.content.ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                if (drawable == null) null else {
                    val raw = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
                    val rc = Canvas(raw)
                    drawable.setBounds(0, 0, 192, 192)
                    drawable.draw(rc)
                    raw
                }
            }
            if (src != null) {
                val size = 128
                val scaled = Bitmap.createScaledBitmap(src, size, size, true)
                val circle = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val cc = Canvas(circle)
                val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = android.graphics.BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
                cc.drawCircle(size / 2f, size / 2f, size / 2f, mask)
                // 头像圆心对齐日期/昵称两行文字的间隙中心（约 MAP_H+93）
                c.drawBitmap(circle, W - 210f, MAP_H + 29f, null)
                if (scaled !== src) scaled.recycle()
                circle.recycle()
            }
        } catch (e: Exception) {
            // 头像加载失败不影响海报
        }

        // 配速色带：绿(慢) → 黄 → 橙 → 红(快)，三种模式统一保留
        val barTop = MAP_H + 230f
        val barLeft = 90f
        val barRight = W - 90f
        c.drawRoundRect(barLeft, barTop, barRight, barTop + 18f, 9f, 9f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    barLeft, 0f, barRight, 0f,
                    intArrayOf(
                        Color.rgb(76, 175, 80), Color.rgb(255, 193, 7),
                        Color.rgb(245, 124, 0), Color.rgb(244, 67, 54)
                    ),
                    floatArrayOf(0f, 0.33f, 0.66f, 1f),
                    Shader.TileMode.CLAMP
                )
            })

        val range = TrackColors.paceRange(record.points)
        gray.textSize = 30f
        if (range != null) {
            val slow = "慢 ${TrackAnalysis.paceText(range.first)}"
            val fast = "${TrackAnalysis.paceText(range.second)} 快"
            c.drawText(slow, barLeft, barTop + 62f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isNight) Color.rgb(95, 227, 196) else Color.rgb(76, 175, 80)
                textSize = 30f; typeface = numTypeface
            })
            c.drawText(fast, barRight - measureTextWidth(fast, 30f, numTypeface), barTop + 62f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(244, 111, 88); textSize = 30f; typeface = numTypeface
                })
        }

        // 数据三栏
        val gridTop = MAP_H + 370f
        val colW = (W - 180f) / 3f
        val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight) Color.rgb(232, 246, 244) else Color.rgb(30, 36, 44)
            textSize = 60f; isFakeBoldText = true
            typeface = numTypeface
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isNight) Color.rgb(162, 186, 190) else Color.rgb(144, 147, 153)
            textSize = 30f
        }
        drawCell(c, record.paceText(), "平均配速", 90f, gridTop, colW, numPaint, labelPaint)
        drawCell(c, record.durationText(), "时长", 90f + colW, gridTop, colW, numPaint, labelPaint)
        drawCell(c, String.format("%.1f", record.elevationGain), "累计爬升 m", 90f + colW * 2, gridTop, colW, numPaint, labelPaint)

        val gridTop2 = MAP_H + 530f
        val splits = TrackAnalysis.kmSplits(record.points)
        val fastest = splits.minByOrNull { it.paceSec }
        drawCell(c, fastest?.let { TrackAnalysis.paceText(it.paceSec) } ?: "--", "最快公里", 90f, gridTop2, colW, numPaint, labelPaint)
        drawCell(c, if (record.steps > 0) record.steps.toString() else splits.size.toString(),
            if (record.steps > 0) "步数" else "公里段数", 90f + colW, gridTop2, colW, numPaint, labelPaint)
        drawCell(c, record.type, "运动类型", 90f + colW * 2, gridTop2, colW, numPaint.apply { textSize = 46f }, labelPaint)

        return bmp
    }

    /** 居中裁切铺满目标矩形，不拉伸变形 */
    private fun drawCover(c: Canvas, src: Bitmap, dstW: Float, dstH: Float, paint: Paint? = null) {
        val srcRatio = src.width.toFloat() / src.height
        val dstRatio = dstW / dstH
        val srcW: Int
        val srcH: Int
        if (srcRatio > dstRatio) {
            srcH = src.height
            srcW = (src.height * dstRatio).toInt()
        } else {
            srcW = src.width
            srcH = (src.width / dstRatio).toInt()
        }
        val sx = (src.width - srcW) / 2
        val sy = (src.height - srcH) / 2
        val cropped = if (sx == 0 && sy == 0 && srcW == src.width && srcH == src.height)
            src else Bitmap.createBitmap(src, sx, sy, srcW, srcH)
        c.drawBitmap(cropped, null, RectF(0f, 0f, dstW, dstH), paint)
        if (cropped !== src) cropped.recycle()
    }

    private fun drawCell(
        c: Canvas, value: String, label: String, x: Float, y: Float, w: Float,
        numPaint: Paint, labelPaint: Paint
    ) {
        val cx = x + w / 2f
        val vp = Paint(numPaint)
        vp.textAlign = Paint.Align.CENTER
        // 数值不截断：放不下就等比缩字号，避免 105'12" 被切成 105'12
        fitTextSize(vp, value, w - 24f)
        c.drawText(value, cx, y, vp)
        val lp = Paint(labelPaint)
        lp.textAlign = Paint.Align.CENTER
        c.drawText(label, cx, y + 52f, lp)
    }

    /** 把字号缩到 text 能完整放进 maxWidth（只缩不裁，内容永不丢字） */
    private fun fitTextSize(paint: Paint, text: String, maxWidth: Float) {
        if (maxWidth <= 0f || text.isEmpty()) return
        val current = paint.measureText(text)
        if (current <= maxWidth) return
        paint.textSize = paint.textSize * (maxWidth / current)
    }

    private fun measureTextWidth(
        text: String, size: Float, typeface: android.graphics.Typeface? = null
    ): Float = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.typeface = typeface
    }.measureText(text)

    /** 没有地图截图时的退化画法：纯色底 + 自绘轨迹 */
    private fun drawFallbackTrack(c: Canvas, record: TrackRecord, privacy: Boolean, night: Boolean) {
        val pts = if (privacy) trimEnds(record.points) else record.points
        if (pts.size < 2) return
        val lats = pts.map { it.lat }
        val lngs = pts.map { it.lng }
        val minLat = lats.minOrNull()!!
        val maxLat = lats.maxOrNull()!!
        val minLng = lngs.minOrNull()!!
        val maxLng = lngs.maxOrNull()!!
        val spanLat = maxOf(maxLat - minLat, 0.0001)
        val spanLng = maxOf(maxLng - minLng, 0.0001)
        val pad = 160f
        val scale = minOf((W - pad * 2) / spanLng, (MAP_H - pad * 2) / spanLat)
        val path = Path()
        pts.forEachIndexed { i, p ->
            val x = pad + ((p.lng - minLng) * scale).toFloat()
            val y = pad + ((maxLat - p.lat) * scale).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (night) Color.rgb(95, 227, 196) else Color.rgb(46, 125, 50)
            strokeWidth = 14f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        })
    }

    private fun trimEnds(pts: List<TrackPoint>): List<TrackPoint> {
        if (pts.size < 3) return pts
        val cut = max(1, (pts.size * 0.08).toInt())
        return if (pts.size - cut * 2 >= 2) pts.subList(cut, pts.size - cut)
               else pts.subList(1, pts.size - 1)
    }
}
