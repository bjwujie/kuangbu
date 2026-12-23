package com.wujie.runtrack

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 运动分析：从轨迹点算出每公里分段配速、海拔序列、配速序列。
 * 全部本地计算，不联网、不依赖地图 SDK。
 */
object TrackAnalysis {
    data class KmSplit(val km: Int, val distM: Float, val durMs: Long, val paceSec: Float)

    private fun dist(a: TrackPoint, b: TrackPoint): Float {
        val r = FloatArray(1)
        android.location.Location.distanceBetween(a.lat, a.lng, b.lat, b.lng, r)
        return r[0]
    }

    /** 每公里分段：满 1km 切一段；末尾不足 1km 但超过 100m 也记一段 */
    fun kmSplits(points: List<TrackPoint>): List<KmSplit> {
        if (points.size < 2) return emptyList()
        val out = mutableListOf<KmSplit>()
        var segStart = points[0]
        var accum = 0f
        var km = 1
        for (i in 1 until points.size) {
            // 可疑段（速度超步行上限，未计入里程）不算进分段，保证分段与记录距离一致
            if (points[i].flag != TrackPoint.FLAG_NORMAL) continue
            accum += dist(points[i - 1], points[i])
            if (accum >= 1000f) {
                val dur = points[i].time - segStart.time
                val pace = if (dur > 0) (dur / 1000f) / (accum / 1000f) else 0f
                if (pace > 0f) out.add(KmSplit(km, accum, dur, pace))
                km++
                segStart = points[i]
                accum = 0f
            }
        }
        if (accum >= 100f) {
            val dur = points.last().time - segStart.time
            val pace = if (dur > 0) (dur / 1000f) / (accum / 1000f) else 0f
            if (pace > 0f) out.add(KmSplit(km, accum, dur, pace))
        }
        return out
    }

    fun paceSeries(points: List<TrackPoint>): List<Float> =
        kmSplits(points).map { it.paceSec }.filter { it > 0f }

    /** Best Efforts 标准距离（米）：5K / 10K / 半马 / 全马，与 PB 四档一一对应 */
    val EFFORT_TARGETS = listOf(5000f, 10000f, 21097.5f, 42195f)

    /**
     * 从单次轨迹里提取标准距离的最佳用时（毫秒）。
     *
     * 规则：
     *  - 只有在轨迹里真正跑满标准距离才返回成绩，不足距离绝不外推；
     *  - 用时按"累计距离达到标准距离"的位置线性插值，不再用整段 record.duration；
     *  - 起跑点任意滑动（12km 的一次跑可以同时刷新 5K 与 10K）；
     *  - 可疑段（FLAG_SUSPECT）不计距离，与记录里程口径一致；
     *  - 用轨迹点的原始时间戳，暂停/等红灯的时间会算进去——只会让 PB 更保守，
     *    绝不会因为压缩空档而造出一个以后再也破不了的"假快"成绩。
     * 返回 LinkedHashMap<标准距离, 用时毫秒>，缺哪档就没有哪档。
     */
    fun bestEfforts(
        points: List<TrackPoint>,
        targets: List<Float> = EFFORT_TARGETS
    ): Map<Float, Long> {
        val out = LinkedHashMap<Float, Long>()
        if (points.size < 2 || targets.isEmpty()) return out
        val cum = FloatArray(points.size)
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] +
                if (points[i].flag == TrackPoint.FLAG_NORMAL) dist(points[i - 1], points[i]) else 0f
        }
        val total = cum.last()
        val times = LongArray(points.size) { points[it].time }
        for (t in targets) {
            if (total + 0.5f < t) continue      // 没跑满：这一档不成立
            var j = 0
            var best = Long.MAX_VALUE
            for (i in 0 until points.size) {
                if (j < i) j = i
                while (j < points.size - 1 && cum[j] - cum[i] < t) j++
                if (cum[j] - cum[i] < t) break   // 窗口起点再往后只会更不够
                val endMs = timeAtDistance(cum, times, j, cum[i] + t)
                val dur = endMs - times[i]
                if (dur in 1 until best) best = dur
            }
            if (best != Long.MAX_VALUE) out[t] = best
        }
        return out
    }

    /** 累计距离 [j-1, j] 之间跑到 target 的精确时刻（按距离比例插值） */
    private fun timeAtDistance(cum: FloatArray, times: LongArray, j: Int, target: Float): Long {
        if (j <= 0 || cum[j] <= target) return times[j]
        val segD = cum[j] - cum[j - 1]
        if (segD <= 0f) return times[j]
        val frac = ((target - cum[j - 1]) / segD).coerceIn(0f, 1f)
        return times[j - 1] + (frac * (times[j] - times[j - 1])).toLong()
    }

    /** 标准距离的展示名：5K / 10K / 半马 / 全马 */
    fun effortLabel(meters: Float): String = when {
        meters >= 42000f -> "全马"
        meters >= 21000f -> "半马"
        else -> "${(meters / 1000f).toInt()}K"
    }

    /** 用时展示：26'12"；超过 1 小时用 1:26'12" */
    fun effortText(ms: Long): String {
        val sec = (ms + 500L) / 1000L
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format("%d:%02d'%02d\"", h, m, s)
        else String.format("%d'%02d\"", m, s)
    }

    /** 海拔序列：按累计距离均匀采样，压到 maxPts 个点，避免点太多画成锯齿 */
    fun altitudeSeries(points: List<TrackPoint>, maxPts: Int = 80): List<Float> {
        if (points.isEmpty()) return emptyList()
        if (points.size < 3) return points.map { it.altitude.toFloat() }
        val cum = FloatArray(points.size)
        for (i in 1 until points.size) {
            // 可疑段不计入累计距离轴，避免海拔图横轴与真实里程不符
            cum[i] = cum[i - 1] +
                if (points[i].flag == TrackPoint.FLAG_NORMAL) dist(points[i - 1], points[i]) else 0f
        }
        val total = cum.last()
        if (total <= 0f) return points.map { it.altitude.toFloat() }
        val out = mutableListOf<Float>()
        val step = total / (maxPts - 1)
        var target = 0f
        var j = 0
        while (target <= total + step * 0.5f && out.size <= maxPts) {
            while (j < points.size - 1 && cum[j] < target) j++
            out.add(points[j].altitude.toFloat())
            target += step
        }
        return out
    }

    fun paceText(sec: Float): String {
        val s = sec.toInt()
        return String.format("%d'%02d\"", s / 60, s % 60)
    }
}

/** 每公里配速横条图：条越长越慢，最快的一公里标红 */
class KmPaceView : View {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    private var splits: List<TrackAnalysis.KmSplit> = emptyList()
    private val density = resources.displayMetrics.density
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 98, 102); textSize = 26f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 98, 102); textSize = 26f
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 152, 156); textSize = 28f; textAlign = Paint.Align.CENTER
    }

    fun setData(s: List<TrackAnalysis.KmSplit>) {
        splits = s
        requestLayout()
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        val rowPx = (74 * density).toInt()
        val desire = if (splits.isEmpty()) (110 * density).toInt() else splits.size * rowPx + (24 * density).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), desire)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (splits.isEmpty()) {
            emptyPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("距离不足，暂无每公里数据", width / 2f, height / 2f + 10f, emptyPaint)
            return
        }
        val n = splits.size
        val rowH = height.toFloat() / n
        val labelW = 92f
        val paceTextW = 150f
        val barLeft = paddingLeft + labelW
        val barRight = width - paddingRight - paceTextW
        val maxPace = splits.maxOf { it.paceSec }
        val fastestKm = splits.minByOrNull { it.paceSec }?.km
        splits.forEachIndexed { idx, sp ->
            val yCenter = rowH * idx + rowH / 2f
            canvas.drawText("${sp.km}km", paddingLeft.toFloat(), yCenter + 9f, labelPaint)
            val frac = (sp.paceSec / maxPace).coerceIn(0.12f, 1f)
            val bw = (barRight - barLeft) * frac
            barPaint.color = if (sp.km == fastestKm) Color.rgb(240, 69, 58) else Color.rgb(46, 125, 50)
            canvas.drawRoundRect(barLeft, yCenter - 15f, barLeft + bw, yCenter + 15f, 12f, 12f, barPaint)
            pacePaint.color = if (sp.km == fastestKm) Color.rgb(240, 69, 58) else Color.rgb(96, 98, 102)
            canvas.drawText(TrackAnalysis.paceText(sp.paceSec), barRight + 14f, yCenter + 9f, pacePaint)
        }
    }
}

/** 海拔面积曲线 + 配速折线，共用距离进度作横轴 */
class ProfileView : View {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    private var alt = emptyList<Float>()
    private var pace = emptyList<Float>()
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(238, 238, 238); strokeWidth = 1.5f
    }
    private val altLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 125, 50); strokeWidth = 4f
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val altFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 46, 125, 50); style = Paint.Style.FILL
    }
    private val paceLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(240, 140, 40); strokeWidth = 4f
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 98, 102); textSize = 24f
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 125, 50); textSize = 24f
    }
    private val orangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(230, 130, 30); textSize = 24f
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 152, 156); textSize = 28f; textAlign = Paint.Align.CENTER
    }

    fun setData(altitude: List<Float>, paces: List<Float>) {
        alt = altitude
        pace = paces
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (alt.size < 2 && pace.size < 2) {
            emptyPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("数据点太少，暂无曲线", width / 2f, height / 2f + 10f, emptyPaint)
            return
        }
        val padL = 20f
        val padR = 20f
        val padT = 56f
        val padB = 52f
        val chartW = width - padL - padR
        val chartH = height - padT - padB

        // 图例
        canvas.drawRect(padL, 20f, padL + 26f, 28f, greenPaint.apply { style = Paint.Style.FILL })
        canvas.drawText("海拔", padL + 34f, 30f, greenPaint)
        canvas.drawRect(padL + 120f, 20f, padL + 146f, 28f, orangePaint.apply { style = Paint.Style.FILL })
        canvas.drawText("配速", padL + 154f, 30f, orangePaint)
        greenPaint.style = Paint.Style.STROKE
        orangePaint.style = Paint.Style.STROKE

        for (i in 0..4) {
            val gy = padT + chartH * i / 4f
            canvas.drawLine(padL, gy, width - padR, gy, gridPaint)
        }

        // 海拔：面积 + 线
        if (alt.size >= 2) {
            val aMin = alt.minOrNull()!!
            val aMax = alt.maxOrNull()!!
            val span = maxOf(aMax - aMin, 8f)
            val aPath = Path()
            val fillPath = Path()
            alt.forEachIndexed { i, v ->
                val x = padL + chartW * i / (alt.size - 1).toFloat()
                val y = padT + chartH - ((v - aMin) / span) * chartH
                if (i == 0) { aPath.moveTo(x, y); fillPath.moveTo(x, padT + chartH) ; fillPath.lineTo(x, y) }
                else { aPath.lineTo(x, y); fillPath.lineTo(x, y) }
            }
            fillPath.lineTo(padL + chartW, padT + chartH)
            fillPath.close()
            canvas.drawPath(fillPath, altFill)
            canvas.drawPath(aPath, altLine)
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("最高 ${aMax.toInt()}m", width - padR, padT - 8f, labelPaint)
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText("最低 ${aMin.toInt()}m", padL, padT - 8f, labelPaint)
        }

        // 配速折线
        if (pace.size >= 2) {
            val pMin = pace.minOrNull()!!
            val pMax = pace.maxOrNull()!!
            val span = maxOf(pMax - pMin, 20f)
            val pPath = Path()
            pace.forEachIndexed { i, v ->
                val x = padL + chartW * i / (pace.size - 1).toFloat()
                val y = padT + chartH - ((v - pMin) / span) * chartH
                if (i == 0) pPath.moveTo(x, y) else pPath.lineTo(x, y)
            }
            canvas.drawPath(pPath, paceLine)
        }

        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("起点", padL, height - 18f, labelPaint)
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("终点", width - padR, height - 18f, labelPaint)
    }
}
