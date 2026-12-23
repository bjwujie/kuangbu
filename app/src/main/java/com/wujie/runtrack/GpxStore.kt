package com.wujie.runtrack

import android.content.Context
import android.location.Location
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * GPX 导入 / 导出（纯本地文件）。
 *
 * 导出：写到 App 外部目录 Documents/GPX，随后可直接分享给其他运动平台；
 * 导入：读取系统文件选择器给出的 GPX，把每条 <trk> 还原成一条历史记录，
 *       并参与 PB 重算（成绩口径与实时记录一致）。
 */
object GpxStore {

    private const val TAG = "RT_GPX"
    private const val NS = "http://www.topografix.com/GPX/1/1"

    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
        val d = File(base, "GPX")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun utcFormat(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    private fun stamp(ms: Long): String =
        SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(ms))

    /** 单条记录导出；返回落盘文件，失败返回 null */
    fun exportRecord(context: Context, record: TrackRecord): File? =
        write(context, "kuangbu_${stamp(record.startTime)}_${record.id}.gpx", listOf(record))

    /** 全部记录导出到一个多 trk 的 GPX（方便一次性带走） */
    fun exportAll(context: Context, records: List<TrackRecord>): File? {
        if (records.isEmpty()) return null
        return write(
            context,
            "kuangbu_all_${stamp(System.currentTimeMillis())}.gpx",
            records.sortedBy { it.startTime }
        )
    }

    private fun write(context: Context, name: String, records: List<TrackRecord>): File? {
        return try {
            val sb = StringBuilder()
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            sb.append("<gpx version=\"1.1\" creator=\"旷步\" xmlns=\"").append(NS).append("\">\n")
            val fmt = utcFormat()
            records.forEach { r ->
                sb.append("  <trk><name>")
                    .append(escape("${r.type} ${r.dateText()}"))
                    .append("</name><type>running</type><trkseg>\n")
                r.points.forEach { p ->
                    sb.append("    <trkpt lat=\"").append(p.lat).append("\" lon=\"").append(p.lng).append("\">")
                    sb.append("<ele>").append(String.format(Locale.US, "%.1f", p.altitude)).append("</ele>")
                    if (p.time > 0L) sb.append("<time>").append(fmt.format(Date(p.time))).append("</time>")
                    sb.append("</trkpt>\n")
                }
                sb.append("  </trkseg></trk>\n")
            }
            sb.append("</gpx>\n")
            val f = File(dir(context), name)
            f.writeText(sb.toString(), Charsets.UTF_8)
            Log.d(TAG, "exported ${records.size} trk -> ${f.absolutePath}")
            f
        } catch (e: Exception) {
            Log.w(TAG, "export failed: ${e.message}")
            null
        }
    }

    private fun escape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /**
     * 导入 GPX：解析每条轨迹 → 生成记录并落盘。
     * 返回本次真正保存的记录，供调用方补算 PB。
     */
    fun importFrom(context: Context, uri: Uri): List<TrackRecord> {
        val tracks = mutableListOf<MutableList<TrackPoint>>()
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, null)
                var event = parser.eventType
                var cur: MutableList<TrackPoint>? = null
                var lat = 0.0
                var lng = 0.0
                var ele = 0.0
                var timeMs = 0L
                var inPoint = false
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> when (parser.name) {
                            "trk", "rte" -> cur = mutableListOf()
                            "trkpt", "rtept" -> {
                                lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                                lng = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                                ele = 0.0
                                timeMs = 0L
                                inPoint = true
                            }
                            "ele" -> if (inPoint) {
                                ele = parser.nextText().trim().toDoubleOrNull() ?: 0.0
                            }
                            "time" -> if (inPoint) {
                                timeMs = parseTime(parser.nextText().trim())
                            }
                        }
                        XmlPullParser.END_TAG -> when (parser.name) {
                            "trkpt", "rtept" -> {
                                if (inPoint && (lat != 0.0 || lng != 0.0)) {
                                    cur?.add(TrackPoint(lat, lng, ele, timeMs))
                                }
                                inPoint = false
                            }
                            "trk", "rte" -> {
                                cur?.let { if (it.size >= 2) tracks.add(it) }
                                cur = null
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "import parse failed: ${e.message}")
            return emptyList()
        }

        val out = mutableListOf<TrackRecord>()
        tracks.forEachIndexed { idx, pts ->
            val rec = toRecord(pts, idx) ?: return@forEachIndexed
            try {
                TrackStore.save(context, rec)
                out.add(rec)
            } catch (e: Exception) {
                Log.w(TAG, "import save failed: ${e.message}")
            }
        }
        Log.d(TAG, "imported ${out.size}/${tracks.size} tracks")
        return out
    }

    /** 轨迹点 → 记录：距离/爬升按本 App 的口径重算，时长取首尾时间差 */
    private fun toRecord(pts: List<TrackPoint>, index: Int): TrackRecord? {
        if (pts.size < 2) return null
        val withTime = pts.all { it.time > 0L }
        val now = System.currentTimeMillis()
        // 个别 GPX 没有 <time>：按 1 秒/点补一个可用时间轴，别让记录完全没法展示
        val points = if (withTime) pts else pts.mapIndexed { i, p ->
            p.copy(time = now + i * 1000L)
        }
        var dist = 0f
        var elevation = 0f
        for (i in 1 until points.size) {
            dist += distanceM(points[i - 1], points[i])
            val diff = points[i].altitude - points[i - 1].altitude
            if (diff >= 3.0 && diff <= 50.0) elevation += diff.toFloat()
        }
        val start = points.first().time
        val end = points.last().time
        val duration = (end - start).coerceAtLeast((points.size - 1) * 1000L)
        return TrackRecord(
            id = now + index,
            type = "跑步",
            startTime = start,
            endTime = end,
            distance = dist,
            duration = duration,
            elevationGain = elevation,
            steps = 0,
            points = points
        )
    }

    private fun distanceM(a: TrackPoint, b: TrackPoint): Float {
        val r = FloatArray(1)
        Location.distanceBetween(a.lat, a.lng, b.lat, b.lng, r)
        return r[0]
    }

    private fun parseTime(text: String): Long {
        if (text.isEmpty()) return 0L
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (p in patterns) {
            try {
                val f = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = false
                }
                return f.parse(text)?.time ?: continue
            } catch (e: Exception) {
                // 换下一种格式
            }
        }
        return 0L
    }
}
