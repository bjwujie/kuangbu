package com.wujie.runtrack

import android.graphics.Color
import kotlin.math.max

/**
 * 按配速给轨迹分段着色：最慢的一段绿，最快的一段红，中间黄/橙过渡。
 * 与咕咚分享图上的色带方向一致（慢绿 → 快红）。
 */
object TrackColors {
    data class Seg(val start: Int, val end: Int, val paceSec: Float, val color: Int)

    private val GREEN = intArrayOf(76, 175, 80)
    private val YELLOW = intArrayOf(255, 193, 7)
    private val ORANGE = intArrayOf(245, 124, 0)
    private val RED = intArrayOf(244, 67, 54)

    private fun dist(a: TrackPoint, b: TrackPoint): Float {
        val r = FloatArray(1)
        android.location.Location.distanceBetween(a.lat, a.lng, b.lat, b.lng, r)
        return r[0]
    }

    private fun lerp(a: IntArray, b: IntArray, t: Float): Int {
        val c = t.coerceIn(0f, 1f)
        return Color.rgb(
            (a[0] + (b[0] - a[0]) * c).toInt(),
            (a[1] + (b[1] - a[1]) * c).toInt(),
            (a[2] + (b[2] - a[2]) * c).toInt()
        )
    }

    /** 配速秒数 → 颜色。min=最快，max=最慢 */
    fun paceColor(pace: Float, min: Float, max: Float): Int {
        if (max - min < 0.5f) return Color.rgb(GREEN[0], GREEN[1], GREEN[2])
        val t = ((max - pace) / (max - min)).coerceIn(0f, 1f) // 1 最快
        return when {
            t < 1f / 3 -> lerp(GREEN, YELLOW, t * 3f)
            t < 2f / 3 -> lerp(YELLOW, ORANGE, (t - 1f / 3) * 3f)
            else -> lerp(ORANGE, RED, (t - 2f / 3) * 3f)
        }
    }

    /**
     * 把轨迹切成公里段，每段给出起止点下标、该段配速和颜色。
     * 末尾不足 1km 但超过 100m 也单独成段（和咕咚的公里标记习惯一致）。
     */
    fun segments(points: List<TrackPoint>): List<Seg> {
        if (points.size < 2) return emptyList()
        val raw = mutableListOf<Triple<Int, Int, Float>>()
        var start = 0
        var accum = 0f
        for (i in 1 until points.size) {
            accum += dist(points[i - 1], points[i])
            if (accum >= 1000f) {
                val dur = points[i].time - points[start].time
                if (dur > 0) raw.add(Triple(start, i, (dur / 1000f) / (accum / 1000f)))
                start = i
                accum = 0f
            }
        }
        if (accum >= 100f) {
            val dur = points.last().time - points[start].time
            if (dur > 0) raw.add(Triple(start, points.lastIndex, (dur / 1000f) / (accum / 1000f)))
        }
        if (raw.isEmpty()) {
            val dur = points.last().time - points.first().time
            val d = max(accum, 1f)
            if (dur > 0) raw.add(Triple(0, points.lastIndex, (dur / 1000f) / (d / 1000f)))
        }
        val paces = raw.map { it.third }
        val min = paces.minOrNull() ?: 0f
        val max = paces.maxOrNull() ?: 0f
        return raw.map { (s, e, p) -> Seg(s, e, p, paceColor(p, min, max)) }
    }

    /** 色带两端要标的配速文字 */
    fun paceRange(points: List<TrackPoint>): Pair<Float, Float>? {
        val paces = segments(points).map { it.paceSec }
        if (paces.isEmpty()) return null
        return Pair(paces.maxOrNull()!!, paces.minOrNull()!!) // slow, fast
    }
}
