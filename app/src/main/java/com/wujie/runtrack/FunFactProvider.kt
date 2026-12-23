package com.wujie.runtrack

import kotlin.math.abs

/**
 * 里程趣味换算：把跑过的距离换成中国地标/赛事的等效说法。
 * 借鉴 Stadia 的 FunFactProvider，地标全部换成国内熟悉的。
 * 纯计算、不联网、不影响记录数据。
 */
object FunFactProvider {

    private data class Landmark(
        val name: String,
        val meters: Double,
        val verb: String
    )

    // 选国内辨识度高、尺度分布广的地标：从 100m 到 55km 都有，覆盖各种距离
    private val landmarks = listOf(
        Landmark("标准 400 米跑道一圈", 400.0, "跑完"),
        Landmark("广州塔的高度", 600.0, "叠到"),
        Landmark("故宫南北长度", 961.0, "走完"),
        Landmark("上海东方明珠的高度", 468.0, "叠到"),
        Landmark("泰山海拔", 1532.7, "爬升"),
        Landmark("黄山莲花峰海拔", 1864.0, "爬升"),
        Landmark("珠穆朗玛峰的高度", 8848.0, "叠到"),
        Landmark("10 公里标准跑", 10000.0, "完成"),
        Landmark("半程马拉松", 21097.5, "完成"),
        Landmark("全程马拉松", 42195.0, "完成"),
        Landmark("港珠澳大桥全长", 55000.0, "跨过"),
        Landmark("青藏铁路全长", 1956000.0, "走完")
    )

    /**
     * 生成一句趣味文案。规则：
     * - 太短（<100m）给鼓励语
     * - 优先挑比值在 0.45~4.5 且最接近 1.5 倍的地标，让文案有"接近/超过"的趣味
     * - 比值 0.92~1.08 说"几乎正好"，小于 1 说百分比，大于 1 说倍数
     */
    fun generate(distanceMeters: Float): String {
        if (distanceMeters < 100f) {
            return "迈出的每一步都算数，下次再跑远一点。"
        }
        val distance = distanceMeters.toDouble()
        val candidates = landmarks.filter {
            val ratio = distance / it.meters
            ratio in 0.45..4.5
        }
        val chosen = if (candidates.isNotEmpty()) {
            candidates.minByOrNull { abs((distance / it.meters) - 1.5) }!!
        } else {
            landmarks.minByOrNull { abs(distance - it.meters) }!!
        }
        val ratio = distance / chosen.meters
        val km = String.format("%.2f", distance / 1000.0)

        return when {
            ratio in 0.92..1.08 -> "这次 $km 公里，几乎正好${chosen.verb}${chosen.name}！"
            ratio < 1.0 -> {
                val percent = (ratio * 100).toInt().coerceIn(1, 99)
                "这次 $km 公里，已经相当于${chosen.name}的 $percent%。"
            }
            else -> {
                val times = String.format("%.1f", ratio)
                "这次 $km 公里，相当于${chosen.verb} $times 个${chosen.name}。"
            }
        }
    }
}
