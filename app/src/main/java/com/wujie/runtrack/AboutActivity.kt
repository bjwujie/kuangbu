package com.wujie.runtrack

import android.content.pm.PackageManager
import android.graphics.Outline
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

/** 关于页：软件名、版本、作者、更新日志、手动检查更新 */
class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        // 浅绿渐变背景 → 状态栏图标用深色，与「我的」页保持一致
        WindowCompat.getInsetsController(window, window.decorView)
            ?.isAppearanceLightStatusBars = true

        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
        } catch (e: PackageManager.NameNotFoundException) {
            "未知"
        }
        findViewById<TextView>(R.id.tvVersion).text = "版本 $versionName"

        findViewById<TextView>(R.id.tvChangelog).text = changelog

        // 作者头像：固定用无界本人照片，圆形裁剪，与「我的」页自定义头像互不影响
        findViewById<ImageView>(R.id.ivAuthorAvatar).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            setImageResource(R.drawable.author_wujie)
        }

        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener {
            UpdateChecker.checkAsync(this)
            Toast.makeText(this, "已开始检查更新，有新版本会通知你", Toast.LENGTH_SHORT).show()
        }

        // 跑步设置入口：距离校准系数 + 国产 ROM 后台保活引导
        findViewById<Button>(R.id.btnRunSettings).setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
    }

    /** 更新日志：新版本写在最上面 */
    private val changelog: String
        get() = listOf(
            "v2.3  关于页作者头像与小爪；新增步频节拍器，跑步页可随时开关与逐档微调",
		    "v2.2  修改为浅色系，添加天气组件",
            "v1.6  新增里程趣味换算（详情页显示地标等效距离）",
            "v1.4  海报底图按风格独立选择，不再与地图设置冲突",
            "v1.3  静止自动暂停、通知栏控制、硬件计步",
            "v1.0  跑步轨迹记录、每公里配速、海报分享、PB 播报"
        ).joinToString("\n\n")
}
