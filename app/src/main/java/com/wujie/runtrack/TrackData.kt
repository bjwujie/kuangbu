package com.wujie.runtrack

/**
 * 一个轨迹点：经纬度 + 海拔 + 时间戳。
 * 记录层的最小单元，所有统计都从这一串点算出来。
 */
data class TrackPoint(
    val lat: Double,
    val lng: Double,
    val altitude: Double,
    val time: Long,
    /** 标记：0=正常；1=可疑段（本点与前一点之间的速度超过步行上限，点保留但不计入里程） */
    val flag: Int = FLAG_NORMAL
) {
    companion object {
        const val FLAG_NORMAL = 0
        const val FLAG_SUSPECT = 1
    }
}

/**
 * 一次运动记录。points 是完整的轨迹点序列。
 */
data class TrackRecord(
    val id: Long = System.currentTimeMillis(),
    val type: String = "跑步",          // 跑步 / 爬山
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val distance: Float = 0f,           // 米
    val duration: Long = 0L,            // 毫秒
    val elevationGain: Float = 0f,      // 累计爬升，米
    val steps: Int = 0,                 // 步数（加速度传感器计数，旧记录为 0）
    val suspectDistance: Float = 0f,    // 被标记为可疑、未计入里程的位移合计（米）
    val gapCount: Int = 0,              // GPS 断点次数（长间隔/跳点，未计入里程）
    val points: List<TrackPoint> = emptyList()
) {
    /** 平均配速，返回 "5'46\"" 格式；距离或时长为 0 时返回 "--'--" */
    fun paceText(): String {
        if (distance <= 0f || duration <= 0L) return "--'--"
        val secondsPerKm = (duration / 1000f) / (distance / 1000f)
        val min = (secondsPerKm / 60).toInt()
        val sec = (secondsPerKm % 60).toInt()
        return String.format("%d'%02d\"", min, sec)
    }

    /** 用时，返回 "28'51" 格式 */
    fun durationText(): String {
        val totalSec = duration / 1000
        return String.format("%02d'%02d\"", totalSec / 60, totalSec % 60)
    }

    /** 距离，返回 "5.00" 公里字符串 */
    fun distanceText(): String = String.format("%.2f", distance / 1000f)

    /** 步数文本：有数据返回 "12345 步"，旧记录没数据返回 "—" */
    fun stepsText(): String = if (steps > 0) "$steps 步" else "—"

    /** 步频：步数 ÷ 运动分钟数，返回 "162 步/分"；没步数或时长过短返回 "—" */
    fun cadenceText(): String {
        val minutes = duration / 60000f
        if (steps <= 0 || minutes < 0.5f) return "—"
        return String.format("%.0f 步/分", steps / minutes)
    }

    /** 日期文本 */
    fun dateText(): String {
        val s = java.text.SimpleDateFormat("yyyy.MM.dd HH:mm", java.util.Locale.CHINA)
        return s.format(java.util.Date(startTime))
    }
}
