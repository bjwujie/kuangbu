package com.wujie.runtrack

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 跑步设置：距离校准系数 + 国产 ROM 后台保活引导。
 * 只放功能必需的控件，不改动其它页面的视觉。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var tvCalibValue: TextView
    private lateinit var tvCalibHint: TextView
    private lateinit var seekCalib: SeekBar
    private lateinit var tvAutoStart: TextView
    private lateinit var tvBackground: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvLock: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        // 浅绿渐变背景 → 状态栏图标用深色，与「我的」/「关于」页保持一致
        WindowCompat.getInsetsController(window, window.decorView)
            ?.isAppearanceLightStatusBars = true

        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }

        tvCalibValue = findViewById(R.id.tvCalibValue)
        tvCalibHint = findViewById(R.id.tvCalibHint)
        seekCalib = findViewById(R.id.seekCalib)
        tvAutoStart = findViewById(R.id.tvAutoStartStatus)
        tvBackground = findViewById(R.id.tvBackgroundStatus)
        tvBattery = findViewById(R.id.tvBatteryStatus)
        tvLock = findViewById(R.id.tvLockStatus)

        // 0.90 ~ 1.15，步长 0.01
        seekCalib.max = 25
        seekCalib.progress = ((UserPrefs.getDistanceCalibration(this) - 0.90f) / 0.01f)
            .roundToInt().coerceIn(0, 25)
        updateCalibText()
        seekCalib.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                updateCalibText()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val f = factorOf(seekCalib.progress)
                UserPrefs.setDistanceCalibration(this@SettingsActivity, f)
                Toast.makeText(
                    this@SettingsActivity,
                    "距离校准已保存：×${String.format("%.2f", f)}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })
        findViewById<Button>(R.id.btnCalibReset).setOnClickListener {
            seekCalib.progress = 10   // 1.00
            UserPrefs.setDistanceCalibration(this, 1.0f)
            updateCalibText()
            Toast.makeText(this, "已恢复默认（不修正）", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnAutoStart).setOnClickListener { openAppDetails() }
        findViewById<Button>(R.id.btnBackground).setOnClickListener { openAppDetails() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { requestIgnoreBattery() }
        findViewById<Button>(R.id.btnLock).setOnClickListener {
            Toast.makeText(
                this,
                "打开最近任务（多任务键），找到旷步卡片下拉或点锁图标，显示小锁即不会被一键清理",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun factorOf(progress: Int): Float = 0.90f + progress * 0.01f

    private fun updateCalibText() {
        val f = factorOf(seekCalib.progress)
        tvCalibValue.text = String.format("×%.2f", f)
        tvCalibHint.text = when {
            abs(f - 1f) < 0.005f -> "当前不修正（默认）。城市/林荫道 GPS 常偏小，可按操场 400m×N 实测后微调。"
            f < 1f -> "按 ${String.format("%.0f", (100f - f * 100f))}% 缩减累计距离（GPS 虚高时用）。"
            else -> "按 ${String.format("%.0f", (f * 100f - 100f))}% 放大累计距离（GPS 偏小时用）。"
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKeepAliveStatus()   // 从系统设置回来时立刻刷新状态
    }

    /** 保活四项：能查的实时查，查不到的（自启动/最近任务锁）说明只能手动确认 */
    private fun refreshKeepAliveStatus() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val restricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            am.isBackgroundRestricted
        } else false
        tvBackground.text = if (restricted) "受限：系统可能随时清理后台" else "未受限：允许后台运行"

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        tvBattery.text = if (ignoring) "已忽略电池优化" else "未设置：熄屏后可能被冻结"

        // 自启动与最近任务锁定没有公开查询接口，只能引导用户手动开
        tvAutoStart.text = "需手动确认（系统不提供查询）"
        tvLock.text = "需手动确认（在最近任务里锁定）"
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBattery() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
            return
        } catch (e: Exception) {
            // 个别 ROM 没有这个页面，退到电池优化列表
        }
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            return
        } catch (e: Exception) {
            Toast.makeText(this, "当前系统没有电池优化设置页，请在系统设置里手动允许", Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppDetails() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            Toast.makeText(this, "打不开应用详情页，请在系统设置里手动设置", Toast.LENGTH_LONG).show()
        }
    }
}
