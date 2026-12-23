package com.wujie.runtrack

import android.location.Location
import android.util.Log

/**
 * 成绩真实性守卫（防误判，不是防人）。
 *
 * 解决的问题：App 没关就去开车/坐车，那段轨迹被当成跑步写进 PB，
 * 之后真实跑步永远破不了那个"车速基准"。
 *
 * 判定只用记录自身的 GPS / 步数数据，不联网、不加权限、不改存储结构。
 * 原则：宁可漏判，不可误伤——真实跑步几乎不可能同时满足下面任一条件：
 *  1) 平均速度 > 20 km/h（配速快于 3'00"/km），已超出人类跑步范围；
 *  2) 足够多的采样段速度 > 20 km/h 且占比 >= 20%，典型机动车；
 *  3) 平均速度 > 16.2 km/h 但步频 < 100/分——跑这么快不可能步频这么低。
 *
 * 被判定为可疑的记录仍正常入历史、照常显示，只是不参与 PB 比对。
 * 旧记录 steps=0（没有加速度数据）时第 3 条自动跳过，不受影响。
 */
object RunIntegrityGuard {

    private const val TAG = "RUN_GUARD"

    /** 跑步速度上限 20 km/h（5.56 m/s，配速 3'00"/km）：平均速度与单段速度共用同一上限 */
    private const val MAX_RUN_SPEED_MPS = 20f / 3.6f
    private const val FAST_RATIO = 0.20f               // 高速段占比阈值
    private const val MIN_FAST_SEGMENTS = 3            // 至少 3 段高速，防单点跳变
    private const val MIN_VALID_SEGMENTS = 8           // 有效段太少不做占比判定
    private const val MIN_SEGMENT_DT_MS = 500L         // 相邻点最小间隔
    private const val MAX_SEGMENT_DT_MS = 30_000L      // 超长间隔视为信号丢失，跳过
    private const val MIN_SEGMENT_DIST_M = 5f          // 太短的段速度算不准
    private const val CADENCE_AVG_SPEED_MS = 4.5f      // 16.2 km/h
    private const val MIN_CADENCE = 100f               // 步频下限

    data class Verdict(val credible: Boolean, val reason: String = "")

    /**
     * 判定一条记录是否可信。返回 credible=false 时 reason 给出人话原因，供通知展示。
     */
    fun check(record: TrackRecord): Verdict {
        val seconds = record.duration / 1000f
        if (seconds <= 0f || record.distance <= 0f) return Verdict(true)

        val avgSpeed = record.distance / seconds

        // 1) 平均速度：整体就快得不像跑步
        if (avgSpeed > MAX_RUN_SPEED_MPS) {
            return Verdict(false, "平均速度 ${kmh(avgSpeed)}，超出跑步范围")
        }

        // 2) 瞬时高速段占比：整体可能不快，但中间有相当比例是车速
        val pts = record.points
        if (pts.size >= 2) {
            var fast = 0
            var valid = 0
            for (i in 1 until pts.size) {
                val dt = pts[i].time - pts[i - 1].time
                if (dt < MIN_SEGMENT_DT_MS || dt > MAX_SEGMENT_DT_MS) continue
                val moved = distanceM(pts[i - 1], pts[i])
                if (moved < MIN_SEGMENT_DIST_M) continue
                valid++
                if (moved / (dt / 1000f) > MAX_RUN_SPEED_MPS) fast++
            }
            if (valid >= MIN_VALID_SEGMENTS && fast >= MIN_FAST_SEGMENTS &&
                fast.toFloat() / valid >= FAST_RATIO
            ) {
                return Verdict(false, "${fast}/${valid} 个路段超过 ${kmh(MAX_RUN_SPEED_MPS)}，疑似乘车")
            }
        }

        // 3) 步频矛盾：跑得很快但几乎没步数（手机在车上/包里）
        if (record.steps >= 100 && avgSpeed > CADENCE_AVG_SPEED_MS) {
            val cadence = record.steps / (seconds / 60f)
            if (cadence < MIN_CADENCE) {
                return Verdict(false, "平均 ${kmh(avgSpeed)} 但步频仅 ${cadence.toInt()}/分")
            }
        }

        return Verdict(true)
    }

    private fun kmh(mps: Float): String = String.format("%.1f km/h", mps * 3.6f)

    private fun distanceM(a: TrackPoint, b: TrackPoint): Float {
        val r = FloatArray(1)
        Location.distanceBetween(a.lat, a.lng, b.lat, b.lng, r)
        return r[0]
    }
}
