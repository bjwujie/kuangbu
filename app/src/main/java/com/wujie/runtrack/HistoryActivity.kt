package com.wujie.runtrack

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** 运动历史：按月份归档的所有记录，支持点进详情、按日期查找、左滑删除 */
class HistoryActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout
    private lateinit var scrollList: ScrollView
    private lateinit var tvEmpty: TextView
    private lateinit var tvSummary: TextView
    private var records: List<TrackRecord> = emptyList()
    private val monthHeaders = LinkedHashMap<String, View>()  // "yyyy年MM月" → 分组头
    private var openedItem: View? = null                       // 当前左滑展开的条目
    private val deleteWidth by lazy { (88 * resources.displayMetrics.density).toInt() }
    private val dayFmt = SimpleDateFormat("MM.dd", Locale.CHINA)
    private val monthFmt = SimpleDateFormat("yyyy年MM月", Locale.CHINA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)
        // 浅绿渐变背景 → 状态栏图标用深色
        WindowCompat.getInsetsController(window, window.decorView)
            ?.isAppearanceLightStatusBars = true

        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnFindDate).setOnClickListener { pickDate() }
        listContainer = findViewById(R.id.listContainer)
        scrollList = findViewById(R.id.scrollList)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvSummary = findViewById(R.id.tvSummary)

        reload()
    }

    private fun reload() {
        records = TrackStore.loadAll(this)
        listContainer.removeAllViews()
        monthHeaders.clear()
        openedItem = null

        if (records.isEmpty()) {
            scrollList.visibility = View.GONE
            tvEmpty.visibility = View.VISIBLE
            tvSummary.text = "暂无运动记录"
            return
        }
        scrollList.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE
        val totalKm = records.sumOf { it.distance.toDouble() } / 1000.0
        tvSummary.text = "共 ${records.size} 次 · 累计 %.1f 公里".format(totalKm)

        // 按月份分组（loadAll 已按时间倒序，这里保持顺序）
        val groups = LinkedHashMap<String, MutableList<TrackRecord>>()
        records.forEach { r ->
            val key = monthFmt.format(java.util.Date(r.startTime))
            groups.getOrPut(key) { mutableListOf() }.add(r)
        }
        groups.forEach { (month, list) ->
            listContainer.addView(makeHeader("$month · 共 ${list.size} 次"))
            val header = listContainer.getChildAt(listContainer.childCount - 1)
            monthHeaders[month] = header
            list.forEach { r -> listContainer.addView(makeItem(r)) }
        }
    }

    private fun makeHeader(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(android.graphics.Color.rgb(46, 158, 107))
        setBackgroundResource(R.drawable.bg_white_card)
        setPadding(12, 12, 12, 12)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = if (listContainer.childCount > 0) 16 else 0 }
    }

    private fun makeItem(record: TrackRecord): View {
        val item = LayoutInflater.from(this).inflate(R.layout.item_history, listContainer, false)
        val content = item.findViewById<View>(R.id.itemContent)
        val btnDelete = item.findViewById<TextView>(R.id.btnDelete)
        item.findViewById<TextView>(R.id.tvItemTitle).text =
            "${dayFmt.format(java.util.Date(record.startTime))} ${record.type} · ${record.distanceText()} 公里"
        item.findViewById<TextView>(R.id.tvItemSub).text =
            "平均配速 ${record.paceText()} · 用时 ${record.durationText()}"

        btnDelete.setOnClickListener {
            if (openedItem !== content) { resetItem(content); return@setOnClickListener }
            AlertDialog.Builder(this)
                .setTitle("删除这条记录？")
                .setMessage("删除后无法恢复，海报和轨迹也会一起删掉。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    TrackStore.delete(this, record.id)
                    Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
                    reload()
                }
                .show()
        }

        content.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var sliding = false          // 左滑（露出删除）
            var moved = false            // 是否发生过位移：区分"纯点击"和"滚动"
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x; downY = e.y; sliding = false; moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.x - downX
                        val dy = e.y - downY
                        if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                        if (!sliding && kotlin.math.abs(dx) > kotlin.math.abs(dy) && kotlin.math.abs(dx) > 12) {
                            sliding = true
                            // 判定为横向左滑：告诉父 ScrollView 别抢事件，否则滑动会变滚动
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        if (sliding) {
                            if (openedItem != null && openedItem !== content) resetItem(openedItem!!)
                            content.translationX = (dx).coerceIn(-deleteWidth.toFloat(), 0f)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        when {
                            sliding -> {
                                val open = content.translationX < -deleteWidth * 0.45f
                                content.animate().translationX(if (open) -deleteWidth.toFloat() else 0f).setDuration(160).start()
                                openedItem = if (open) content else null
                            }
                            content.translationX < 0f -> resetItem(content)   // 已展开时点一下收回
                            !moved -> {
                                // 只有手指几乎没动的纯点击才进详情；滚动/滑动一律不误触
                                startActivity(Intent(this@HistoryActivity, ResultActivity::class.java)
                                    .putExtra("id", record.id))
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        // 父 ScrollView 拦截了垂直滚动 → 发 CANCEL，绝不能当点击进详情
                        if (sliding) resetItem(content)
                        return true
                    }
                }
                return false
            }
        })
        return item
    }

    private fun resetItem(v: View?) {
        v?.animate()?.translationX(0f)?.setDuration(160)?.start()
        if (openedItem === v) openedItem = null
    }

    /** 选日期后滚到对应月份的分组头 */
    private fun pickDate() {
        val cal = Calendar.getInstance()
        DatePickerDialog(
            this,
            { _, year, month, _ ->
                val key = String.format("%d年%02d月", year, month + 1)
                val header = monthHeaders[key]
                if (header != null) {
                    // 对话框关闭会重置滚动，延迟一拍再跳
                    scrollList.postDelayed({ scrollList.scrollTo(0, header.top) }, 400)
                } else {
                    Toast.makeText(this, "$key 没有记录", Toast.LENGTH_SHORT).show()
                }
            },
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }
}
