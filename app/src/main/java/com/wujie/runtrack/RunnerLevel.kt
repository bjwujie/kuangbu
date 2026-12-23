package com.wujie.runtrack

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan

/**
 * 跑步等级：四阶命名（初阶/中阶/高阶/顶阶）× 每阶两星，
 * 门槛取咕咚「运动等级」前 8 档纯里程：1次(0km) / 5 / 10 / 20 / 50 / 100 / 200 / 500 公里。
 * 后 8 档涉及半马/全马 PB 与次数，旷步本地数据不做，故 500 公里为满级。
 * 配色不出绿色家族：未开跑灰 → 初阶浅绿 → 中阶主绿 → 高阶深绿 → 顶阶墨绿；星星统一暖金。
 */
data class RunnerLevel(
    val name: String,        // 初阶跑者 / 中阶跑者 / 高阶跑者 / 顶阶跑者
    val stars: Int,          // 1 或 2
    val minKm: Double,       // 本档起始里程
    val nextKm: Double?,     // 下一档门槛，null 表示满级
    val totalKm: Double,
    val accentColor: Int,    // 等级文字 / 进度条 / 胶囊主色
    val starColor: Int,      // 星星颜色
    val idle: Boolean = false // 未开跑灰态
) {
    /** 徽章文字，如「初阶跑者 ★」 */
    val label: String get() = "$name ${"★".repeat(stars)}"

    /** 分色文字：等级名用阶色，星星用暖金 */
    fun coloredLabel(): SpannableString {
        val namePart = "$name "
        val starPart = "★".repeat(stars)
        return SpannableString(namePart + starPart).apply {
            setSpan(ForegroundColorSpan(accentColor), 0, namePart.length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(starColor), namePart.length, length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** 「我的」页等级胶囊底：阶色 10% 透明 + 全圆角 */
    fun pillBackground(context: Context): GradientDrawable = GradientDrawable().apply {
        setColor(Color.argb(0x1A, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
        cornerRadius = 50f * context.resources.displayMetrics.density
    }

    /** 本档进度 0..1，满级为 1 */
    val progress: Float
        get() = if (nextKm == null) 1f
                else ((totalKm - minKm) / (nextKm - minKm)).toFloat().coerceIn(0f, 1f)

    /** 主页卡片提示行 */
    val hint: String
        get() = if (nextKm == null) "已达最高等级"
                else "离升级还差 %.2f 公里".format(maxOf(0.0, nextKm - totalKm))
}

object RunnerLevels {
    private class Tier(val name: String, val stars: Int, val km: Double, val color: Int)

    private val GRAY = Color.rgb(154, 168, 160)      // 未开跑：浅灰
    private val GREEN_LIGHT = Color.rgb(111, 184, 148) // 初阶：浅绿
    private val GREEN_MAIN = Color.rgb(46, 158, 107)   // 中阶：主绿
    private val GREEN_DEEP = Color.rgb(27, 122, 82)    // 高阶：深绿
    private val GREEN_INK = Color.rgb(15, 92, 61)      // 顶阶：墨绿
    private val STAR_GOLD = Color.rgb(224, 163, 46)    // 星星：暖金

    private val TIERS = listOf(
        Tier("初阶跑者", 1, 0.0, GREEN_LIGHT),
        Tier("初阶跑者", 2, 5.0, GREEN_LIGHT),
        Tier("中阶跑者", 1, 10.0, GREEN_MAIN),
        Tier("中阶跑者", 2, 20.0, GREEN_MAIN),
        Tier("高阶跑者", 1, 50.0, GREEN_DEEP),
        Tier("高阶跑者", 2, 100.0, GREEN_DEEP),
        Tier("顶阶跑者", 1, 200.0, GREEN_INK),
        Tier("顶阶跑者", 2, 500.0, GREEN_INK)
    )

    fun of(totalKm: Double, hasRecord: Boolean = true): RunnerLevel {
        var idx = 0
        for (i in TIERS.indices) if (totalKm >= TIERS[i].km) idx = i
        val cur = TIERS[idx]
        val idle = !hasRecord
        return RunnerLevel(
            name = cur.name,
            stars = cur.stars,
            minKm = cur.km,
            nextKm = TIERS.getOrNull(idx + 1)?.km,
            totalKm = totalKm,
            accentColor = if (idle) GRAY else cur.color,
            starColor = if (idle) GRAY else STAR_GOLD,
            idle = idle
        )
    }
}
