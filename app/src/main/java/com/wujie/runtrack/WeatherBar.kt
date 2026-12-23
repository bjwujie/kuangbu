package com.wujie.runtrack

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 首页天气横条：固定北京（西城），数据取自腾讯天气 i.news.qq.com（沿用 Rainmeter 皮肤接口）。
 * 图标复用皮肤 @Resources/Images/small_*.png（已拷入 res/drawable-nodpi/tw_small_*.png）。
 * 空气质量取自 forecast_24h 当天的 aqi_name，请求失败时保留上次成功结果。
 */
object WeatherBar {

    private const val CITY = "北京"
    private const val PROVINCE = "北京"
    private const val COUNTY = "西城"
    private const val WEATHER_TYPES = "observe%7Cforecast_1h%7Cforecast_24h%7Cindex%7Calarm%7Climit%7Ctips%7Crise"

    private data class Data(
        val text: String,
        val temp: String,
        val aqi: String,
        val aqiColor: Int,
        val iconName: String
    )

    private var cached: Data? = null
    private var loading = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(
        context: Context,
        tvCity: TextView,
        ivIcon: ImageView,
        tvText: TextView,
        tvTemp: TextView,
        tvAqi: TextView
    ) {
        tvCity.text = CITY
        cached?.let { apply(it, ivIcon, tvText, tvTemp, tvAqi) }
        if (loading) return
        loading = true
        val appCtx = context.applicationContext
        Thread {
            val result = try {
                fetch()
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                loading = false
                if (result != null) {
                    cached = result
                    apply(result, ivIcon, tvText, tvTemp, tvAqi)
                } else if (cached == null) {
                    tvText.text = "天气获取中"
                    tvTemp.text = "--℃"
                    tvAqi.text = ""
                }
            }
        }.start()
    }

    private fun apply(d: Data, ivIcon: ImageView, tvText: TextView, tvTemp: TextView, tvAqi: TextView) {
        tvText.text = d.text
        tvTemp.text = "${d.temp}℃"
        tvAqi.text = d.aqi
        tvAqi.setTextColor(d.aqiColor)
        val res = ivIcon.resources
        val id = res.getIdentifier(d.iconName, "drawable", ivIcon.context.packageName)
        ivIcon.setImageResource(if (id != 0) id else res.getIdentifier(
            "tw_small_day_02", "drawable", ivIcon.context.packageName
        ))
    }

    private fun fetch(): Data? {
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val url = "https://i.news.qq.com/weather/common?source=pc&weather_type=$WEATHER_TYPES" +
            "&province=${enc(PROVINCE)}&city=${enc(CITY)}&county=${enc(COUNTY)}"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        val raw = conn.inputStream.use { it.bufferedReader().readText() }
        val root = JSONObject(raw)
        if (root.optInt("status", -1) != 200) return null
        val data = root.optJSONObject("data") ?: return null
        val ob = data.optJSONObject("observe") ?: return null
        val temp = ob.optString("degree", "")
        val text = ob.optString("weather", "")
        if (temp.isEmpty() || text.isEmpty()) return null

        // 图标：weather_url 含 /heiye/ 用 night，否则 day；编号优先取 url 末尾两位
        val iconUrl = ob.optString("weather_url", "")
        val period = if (iconUrl.contains("/heiye/")) "night" else "day"
        val code = Regex("/(\\d{2})\\.png$").find(iconUrl)?.groupValues?.get(1)
            ?: "%02d".format(ob.optInt("weather_code", 2))
        val iconName = "tw_small_${period}_$code"

        // 空气质量：forecast_24h 中 time == 今天的记录带 aqi / aqi_name
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(java.util.Date())
        val fc = data.optJSONArray("forecast_24h")
        var aqiName = ""
        var aqiColor = Color.rgb(90, 122, 110)
        if (fc != null) {
            for (i in 0 until fc.length()) {
                val item = fc.optJSONObject(i) ?: continue
                if (item.optString("time") != today) continue
                aqiName = item.optString("aqi_name", "")
                val aqi = item.optInt("aqi", 0)
                aqiColor = when {
                    aqi <= 50 -> Color.rgb(126, 211, 133)
                    aqi <= 100 -> Color.rgb(240, 214, 96)
                    aqi <= 150 -> Color.rgb(244, 164, 96)
                    aqi <= 200 -> Color.rgb(233, 106, 106)
                    aqi <= 300 -> Color.rgb(186, 104, 200)
                    else -> Color.rgb(160, 70, 70)
                }
                break
            }
        }
        return Data(text, temp, aqiName, aqiColor, iconName)
    }
}
