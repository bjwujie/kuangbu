package com.wujie.runtrack

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import kotlin.concurrent.thread

/** 赛事安排页：时间轴列表 + 联网刷新（失败用内置数据） */
class RaceActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout
    private lateinit var tvSync: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_race)
        // 浅绿渐变背景 → 状态栏图标用深色
        WindowCompat.getInsetsController(window, window.decorView)
            ?.isAppearanceLightStatusBars = true

        listContainer = findViewById(R.id.raceList)
        tvSync = findViewById(R.id.tvSync)
        BottomBar.bind(this, "race")

        // 先显示内置数据，秒开
        render(RaceData.builtin())
        tvSync.text = "内置数据"

        findViewById<View>(R.id.btnRefresh).setOnClickListener { refresh() }
        // 进入时自动尝试更新一次
        refresh()
    }

    private fun refresh() {
        tvSync.text = "更新中…"
        thread {
            val result = RaceData.load(this)
            runOnUiThread {
                render(result.list)
                tvSync.text = if (result.fromNetwork) "已更新"
                              else "离线数据"
            }
        }
    }

    private fun render(list: List<Race>) {
        listContainer.removeAllViews()
        var lastDate = ""
        for (race in list) {
            // 日期分组头：日期变化时插入
            if (race.date != lastDate) {
                lastDate = race.date
                val header = TextView(this).apply {
                    text = formatDate(race.date)
                    textSize = 15f
                    setTextColor(android.graphics.Color.rgb(27, 58, 46))
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(6, 16, 6, 6)
                }
                listContainer.addView(header)
            }
            val item = LayoutInflater.from(this).inflate(R.layout.item_race, listContainer, false)
            item.findViewById<TextView>(R.id.tvName).text = race.name
            item.findViewById<TextView>(R.id.tvGrade).apply {
                text = race.grade
                setBackgroundResource(gradeBg(race.grade))
            }
            item.findViewById<TextView>(R.id.tvItems).text = race.items
            item.findViewById<TextView>(R.id.tvDate).text = shortDate(race.date)
            listContainer.addView(item)
        }
    }

    private fun gradeBg(grade: String) = when (grade.trim()) {
        "A" -> R.drawable.bg_grade_a
        "B" -> R.drawable.bg_grade_b
        "系列赛" -> R.drawable.bg_grade_series
        else -> R.drawable.bg_grade_default
    }

    private fun formatDate(d: String): String {
        // 2026.12.20 → 2026年12月20日
        val p = d.split(".")
        return if (p.size == 3) "${p[0]}年${p[1].toIntOrNull() ?: p[1]}月${p[2].toIntOrNull() ?: p[2]}日" else d
    }

    private fun shortDate(d: String): String {
        val p = d.split(".")
        return if (p.size == 3) "${p[1].toIntOrNull() ?: p[1]}.${p[2].toIntOrNull() ?: p[2]}" else d
    }
}
