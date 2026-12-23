package com.wujie.runtrack

import android.content.Context
import android.util.Log
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 赛事数据：内置 20 条兜底 + 联网刷新。
 * 接口来自中国田协官网 recentMatch（POST 无鉴权），失败时回退到内置数据。
 */
data class Race(
    val id: Long,
    val name: String,
    val date: String,
    val grade: String,
    val items: String
) {
    /** 按日期升序，同日按 id，保证稳定 */
    companion object {
        fun sortList(list: List<Race>): List<Race> =
            list.sortedWith(compareBy<Race> { it.date }.thenBy { it.id })
    }
}

object RaceData {
    private const val TAG = "RaceData"
    private const val API =
        "https://api-changzheng.chinaath.com/changzheng-content-center-api/api/homePage/official/recentMatch"
    private const val CACHE = "race_cache.json"

    /** 从 HAR 提取的 20 条，装上即可显示，不依赖网络 */
    private val BUILTIN: List<Race> = listOf(
        Race(1000509002, "2026阳江海陵岛马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000520004, "2026中国田径协会10公里精英赛总决赛（眉山）", "2026.12.20", "系列赛", "10公里"),
        Race(1000452016, "2026南宁马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000483000, "2026广州马拉松", "2026.12.20", "A", "全程"),
        Race(1000480071, "2026深圳南山半程马拉松", "2026.12.20", "A", "半程"),
        Race(1000509003, "2026莆田马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000509004, "2026汕头马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000489005, "2026厦门环东半程马拉松", "2026.12.20", "A", "半程"),
        Race(1000509006, "2026江门马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000509007, "2026海南儋州马拉松", "2026.12.20", "A", "全程、半程"),
        Race(1000530001, "“跑遍四川”总决赛·2026年雅安雨城半程马拉松", "2026.12.27", "A", "半程"),
        Race(1000512008, "2026福州马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000521009, "2026黄埔马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000522010, "2026横琴马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000523011, "2026重庆半程马拉松", "2026.12.27", "A", "半程"),
        Race(1000524012, "2026惠州马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000525013, "2026玉林马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000526014, "2026梅州马拉松", "2026.12.27", "A", "全程、半程"),
        Race(1000527015, "2026虎门半程马拉松", "2026.12.27", "A", "半程"),
        Race(1000528016, "2026河源万绿湖马拉松", "2026.12.27", "B", "全程、半程")
    )

    /** 先给内置数据，让页面秒开；网络回来后再替换 */
    fun builtin(): List<Race> = Race.sortList(BUILTIN)

    /**
     * 同步加载网络数据（调用方需在线程里执行）。
     * 成功：返回网络数据并写入缓存；失败：返回缓存或内置数据。
     */
    fun load(context: Context): LoadResult {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(API).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("machineCode", "c26277016445a1dfdba52614d9cad9aa")
            conn.setRequestProperty("osId", "1006")
            conn.setRequestProperty("terminalType", "3")
            conn.setRequestProperty("Origin", "https://www.runchina.org.cn")
            conn.setRequestProperty("Referer", "https://www.runchina.org.cn/")
            val code = conn.responseCode
            if (code != 200) return LoadResult(cachedOrBuiltin(context), false, "HTTP $code")
            val text = conn.inputStream.use { inp ->
                BufferedReader(InputStreamReader(inp, StandardCharsets.UTF_8)).use { it.readText() }
            }
            val list = parse(text)
            if (list.isEmpty()) return LoadResult(cachedOrBuiltin(context), false, "空数据")
            saveCache(context, text)
            return LoadResult(Race.sortList(list), true, null)
        } catch (e: Exception) {
            Log.w(TAG, "load failed: ${e.message}")
            return LoadResult(cachedOrBuiltin(context), false, e.message)
        } finally {
            conn?.disconnect()
        }
    }

    private fun parse(text: String): List<Race> {
        val root = org.json.JSONObject(text)
        if (!root.optBoolean("success", false)) return emptyList()
        val arr: JSONArray = root.optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<Race>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val itemsRaw = o.optString("raceItem", "[]")
            val items = try {
                val ja = JSONArray(itemsRaw)
                (0 until ja.length()).joinToString("、") { ja.optString(it) }
            } catch (_: Exception) { itemsRaw }
            out.add(
                Race(
                    id = o.optLong("id"),
                    name = o.optString("name"),
                    date = o.optString("date"),
                    grade = o.optString("raceGrade"),
                    items = items
                )
            )
        }
        return out
    }

    private fun cacheFile(context: Context) = java.io.File(context.filesDir, CACHE)

    private fun saveCache(context: Context, text: String) {
        try { cacheFile(context).writeText(text) } catch (_: Exception) {}
    }

    private fun cachedOrBuiltin(context: Context): List<Race> {
        try {
            val f = cacheFile(context)
            if (f.exists()) {
                val list = parse(f.readText())
                if (list.isNotEmpty()) return Race.sortList(list)
            }
        } catch (_: Exception) {}
        return builtin()
    }

    data class LoadResult(val list: List<Race>, val fromNetwork: Boolean, val error: String?)
}
