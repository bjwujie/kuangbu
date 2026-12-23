package com.wujie.runtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 轨迹点 ⇄ JSON（记录文件与会话快照共用同一套字段） */
private fun pointsToJson(points: List<TrackPoint>): JSONArray = JSONArray().apply {
    points.forEach { p ->
        put(JSONObject().apply {
            put("lat", p.lat)
            put("lng", p.lng)
            put("alt", p.altitude)
            put("t", p.time)
            put("f", p.flag)
        })
    }
}

private fun pointsFromJson(arr: JSONArray): List<TrackPoint> =
    (0 until arr.length()).map { i ->
        val p = arr.getJSONObject(i)
        TrackPoint(
            lat = p.getDouble("lat"),
            lng = p.getDouble("lng"),
            altitude = p.optDouble("alt", 0.0),
            time = p.optLong("t", 0L),
            flag = p.optInt("f", TrackPoint.FLAG_NORMAL)   // 旧记录没有这字段
        )
    }

/**
 * 本地存储：把每次运动记录存成 json 文件，按 id 命名。
 * 全部在手机本地，不联网、不上传。
 */
object TrackStore {

    private fun dir(context: Context): File {
        val d = File(context.filesDir, "records")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun save(context: Context, record: TrackRecord) {
        val obj = JSONObject().apply {
            put("id", record.id)
            put("type", record.type)
            put("startTime", record.startTime)
            put("endTime", record.endTime)
            put("distance", record.distance.toDouble())
            put("duration", record.duration)
            put("elevationGain", record.elevationGain.toDouble())
            put("steps", record.steps)
            put("suspectDistance", record.suspectDistance.toDouble())
            put("gapCount", record.gapCount)
            put("points", pointsToJson(record.points))
        }
        File(dir(context), "${record.id}.json").writeText(obj.toString(), Charsets.UTF_8)
    }

    fun loadAll(context: Context): List<TrackRecord> {
        return dir(context).listFiles { _, name -> name.endsWith(".json") }
            ?.mapNotNull { file ->
                try {
                    val o = JSONObject(file.readText(Charsets.UTF_8))
                    TrackRecord(
                        id = o.getLong("id"),
                        type = o.optString("type", "跑步"),
                        startTime = o.getLong("startTime"),
                        endTime = o.getLong("endTime"),
                        distance = o.optDouble("distance", 0.0).toFloat(),
                        duration = o.optLong("duration", 0L),
                        elevationGain = o.optDouble("elevationGain", 0.0).toFloat(),
                        steps = o.optInt("steps", 0),   // 旧记录没有这字段，读成 0
                        suspectDistance = o.optDouble("suspectDistance", 0.0).toFloat(),
                        gapCount = o.optInt("gapCount", 0),
                        points = pointsFromJson(o.getJSONArray("points"))
                    )
                } catch (e: Exception) {
                    null
                }
            }
            ?.sortedByDescending { it.startTime }
            ?: emptyList()
    }

    fun delete(context: Context, id: Long) {
        File(dir(context), "$id.json").delete()
        MapSnapStore.delete(context, id)   // 记录删了，快照也别留
    }
}

/**
 * 地图快照边车：结果页截下来的地图底图按「记录 id + 底图设置签名」各存一份。
 * 底图设置（标准/卫星/夜间 + 地标显隐）决定最终分享海报的地图画面，
 * 海报设置（日跑/夜跑/自定义 + 自定义背景）决定卡片与配色；两者组合即最终样式。
 */
object MapSnapStore {

    /** 底图设置签名：mapStyle(0标准/1卫星/2夜间) + 是否隐藏地标 */
    fun keyOf(context: Context): String =
        "${UserPrefs.getMapStyle(context)}_${if (UserPrefs.getHideMapText(context)) 1 else 0}"

    private fun dir(context: Context): File {
        val d = File(context.filesDir, "maps")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun file(context: Context, recordId: Long, key: String) =
        File(dir(context), "${recordId}_$key.jpg")

    fun save(context: Context, recordId: Long, bitmap: Bitmap, key: String = keyOf(context)): Boolean {
        if (recordId <= 0L) return false
        return try {
            file(context, recordId, key).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 86, it)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun load(context: Context, recordId: Long, key: String = keyOf(context)): Bitmap? {
        if (recordId <= 0L) return null
        val f = file(context, recordId, key)
        if (!f.exists()) return null
        return try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Exception) {
            null
        }
    }

    fun delete(context: Context, recordId: Long) {
        dir(context).listFiles()?.forEach { f ->
            if (f.name.startsWith("$recordId" + "_")) f.delete()
        }
    }

    /** 隐藏地标等全局地图显示设置变化时清空全部快照，让下次分享按新设置重截 */
    fun clearAll(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }
}

/**
 * 未完成会话快照：记录过程中每 30 秒（或每 50 个轨迹点）落一次盘，
 * 进程被国产 ROM 杀掉后，下次启动可以恢复继续记录，或把已跑部分保存成一条记录。
 */
object SessionStore {

    private const val FILE_NAME = "session.json"

    data class Session(
        val durationMs: Long,
        val distance: Float,
        val elevationGain: Float,
        val steps: Int,
        val suspectDistance: Float,
        val gapCount: Int,
        val paused: Boolean,
        val savedAt: Long,
        val points: List<TrackPoint>
    ) {
        fun distanceText(): String = String.format("%.2f", distance / 1000f)

        fun durationText(): String {
            val sec = durationMs / 1000
            return String.format("%02d:%02d", sec / 60, sec % 60)
        }
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    fun save(context: Context, session: Session) {
        try {
            val obj = JSONObject().apply {
                put("durationMs", session.durationMs)
                put("distance", session.distance.toDouble())
                put("elevationGain", session.elevationGain.toDouble())
                put("steps", session.steps)
                put("suspectDistance", session.suspectDistance.toDouble())
                put("gapCount", session.gapCount)
                put("paused", session.paused)
                put("savedAt", session.savedAt)
                put("points", pointsToJson(session.points))
            }
            file(context).writeText(obj.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            android.util.Log.w("RT_DEBUG", "save session failed: ${e.message}")
        }
    }

    fun load(context: Context): Session? {
        val f = file(context)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            Session(
                durationMs = o.optLong("durationMs", 0L),
                distance = o.optDouble("distance", 0.0).toFloat(),
                elevationGain = o.optDouble("elevationGain", 0.0).toFloat(),
                steps = o.optInt("steps", 0),
                suspectDistance = o.optDouble("suspectDistance", 0.0).toFloat(),
                gapCount = o.optInt("gapCount", 0),
                paused = o.optBoolean("paused", false),
                savedAt = o.optLong("savedAt", 0L),
                points = pointsFromJson(o.getJSONArray("points"))
            )
        } catch (e: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        file(context).delete()
    }

    /** 把会话快照转成一条正式记录（用于"保存记录"） */
    fun toRecord(session: Session): TrackRecord {
        val end = session.savedAt.coerceAtLeast(System.currentTimeMillis())
        return TrackRecord(
            type = "跑步",
            startTime = end - session.durationMs,
            endTime = end,
            distance = session.distance,
            duration = session.durationMs,
            elevationGain = session.elevationGain,
            steps = session.steps,
            suspectDistance = session.suspectDistance,
            gapCount = session.gapCount,
            points = session.points
        )
    }
}
