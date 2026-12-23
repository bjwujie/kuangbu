package com.wujie.runtrack

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Calendar

/** 首页：全屏背景 + 统计卡片 + 去运动 + 底部三 tab */
class HomeActivity : AppCompatActivity() {

    private lateinit var ivBg: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)

        ivBg = findViewById(R.id.ivBg)
        refreshBg()
        refreshStats()
        refreshWeather()
        findViewById<View>(R.id.weatherBar).setOnClickListener { refreshWeather() }

        BottomBar.bind(this, "home")

        // 去运动：进入计时页。已有进行中的记录时只回到原计时页，绝不重新倒计时。
        findViewById<android.view.View>(R.id.btnGo).setOnClickListener {
            val i = Intent(this, MainActivity::class.java)
            i.putExtra(if (TrackingService.liveRunning) "returnOnly" else "autostart", true)
            startActivity(i)
            overridePendingTransition(0, 0)
        }

        // PB 补播：若上次结束时被杀、pending 还在（同步落盘保住了），下次启动补播。
        // 延时给 TTS 初始化留时间；没有 pending 时 scheduleFlush 会直接跳过。
        PbAnnouncer.init(this)
        PbAnnouncer.scheduleFlush(1800L)

        // 更新提示：新版本已在后台下载完成时弹一次（之后不再反复打扰）
        if (UpdateChecker.shouldPrompt(this)) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("旷步 ${UpdateChecker.getReadyVer(this)} 已下载完成")
                .setMessage("点「安装」后会弹出系统安装界面。首次需要允许「安装未知应用」，之后每次只需点安装。")
                .setPositiveButton("安装") { _, _ -> UpdateChecker.installReady(this) }
                .setNegativeButton("稍后", null)
                .show()
            UpdateChecker.markPrompted(this)
        }
    }

    /** 统计卡片：累计公里数、等级进度、本周里程与周日历 */
    private fun refreshStats() {
        val records = TrackStore.loadAll(this)
        val totalKm = records.sumOf { it.distance.toDouble() } / 1000.0
        setKmNumber(findViewById(R.id.tvTotalKm), totalKm)
        val level = RunnerLevels.of(totalKm, records.isNotEmpty())
        findViewById<TextView>(R.id.tvHomeLevel).text = level.coloredLabel()
        findViewById<TextView>(R.id.tvLevelHint).apply {
            text = level.hint
            setTextColor(level.accentColor)
        }
        findViewById<ProgressBar>(R.id.pbLevel).apply {
            progress = (level.progress * 1000).toInt()
            // 进度条填充随等级换色（底轨保持浅绿不变）
            (progressDrawable.mutate() as? LayerDrawable)?.let { ld ->
                (ld.findDrawableByLayerId(android.R.id.progress) as? ClipDrawable)
                    ?.let { (it.drawable as? GradientDrawable)?.setColor(level.accentColor) }
            }
        }

        // 本周从周一 00:00 起，七天窗口
        val monday = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        }
        val start = monday.timeInMillis
        val end = start + 7L * 24 * 60 * 60 * 1000
        val active = BooleanArray(7)
        var weekKm = 0.0
        for (r in records) {
            if (r.startTime !in start until end) continue
            weekKm += r.distance.toDouble() / 1000.0
            val c = Calendar.getInstance().apply {
                firstDayOfWeek = Calendar.MONDAY
                timeInMillis = r.startTime
            }
            val idx = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7   // 周一=0 .. 周日=6
            active[idx] = true
        }
        setKmNumber(findViewById(R.id.tvWeekKm), weekKm)

        val cal = Calendar.getInstance().apply { firstDayOfWeek = Calendar.MONDAY }
        val today = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val labels = arrayOf("一", "二", "三", "四", "五", "六", "日")
        val dayIds = intArrayOf(R.id.tvDay0, R.id.tvDay1, R.id.tvDay2, R.id.tvDay3, R.id.tvDay4, R.id.tvDay5, R.id.tvDay6)
        val dotIds = intArrayOf(R.id.vDot0, R.id.vDot1, R.id.vDot2, R.id.vDot3, R.id.vDot4, R.id.vDot5, R.id.vDot6)
        for (i in 0..6) {
            findViewById<TextView>(dayIds[i]).apply {
                text = if (i == today) "今" else labels[i]
                setTextColor(if (i == today) Color.rgb(46, 158, 107) else Color.rgb(90, 122, 110))
                typeface = if (i == today) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            }
            findViewById<View>(dotIds[i]).setBackgroundResource(
                if (active[i]) R.drawable.bg_dot_active else R.drawable.bg_dot_idle
            )
        }
    }

    /** 主数字从 54sp 起，按实际字宽逐档缩小，保证与「公里」同行永不挤爆卡片 */
    private fun setKmNumber(tv: TextView, km: Double) {
        val text = String.format("%.2f", km)
        tv.text = text
        // 卡片内容宽 131dp，扣掉「公里」与间距约 33dp，留给数字 98dp
        val maxPx = 98f * resources.displayMetrics.density
        var sp = 54f
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        while (tv.paint.measureText(text) > maxPx && sp > 28f) {
            sp -= 2f
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
    }

    /** 天气横条：腾讯天气接口，固定北京，点横条可刷新 */
    private fun refreshWeather() {
        WeatherBar.load(
            this,
            findViewById(R.id.tvWeatherCity),
            findViewById(R.id.ivWeatherIcon),
            findViewById(R.id.tvWeatherText),
            findViewById(R.id.tvWeatherTemp),
            findViewById(R.id.tvWeatherAqi)
        )
    }

    private fun refreshBg() {
        // 旷步版首次启动：清掉旧版遗留的自定义背景，让新的引导页默认背景显示出来。
        // 只做一次，之后用户自己换的背景照常保留（换背景功能不变）。
        val prefs = getSharedPreferences("kuangbu_migrate", MODE_PRIVATE)
        if (!prefs.getBoolean("bg_reset_done", false)) {
            UserPrefs.clearHomeBg(this)
            prefs.edit().putBoolean("bg_reset_done", true).apply()
        }
        val bmp = UserPrefs.loadHomeBg(this)
        if (bmp != null) ivBg.setImageBitmap(bmp)
        else ivBg.setImageResource(R.drawable.bg_home_guide)
    }

    override fun onResume() {
        super.onResume()
        refreshBg()
        refreshStats()
        refreshWeather()
        // 万一已经回到首页而后台还在记录，立即把计时页顶回来，避免"回不去"。
        if (TrackingService.liveRunning) {
            startActivity(Intent(this, MainActivity::class.java).putExtra("returnOnly", true))
            overridePendingTransition(0, 0)
        }
    }
}
