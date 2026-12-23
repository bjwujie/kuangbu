package com.wujie.runtrack

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.ImageView
import android.widget.TextView

/**
 * 底部三 tab 的统一装配：赛事 / 去运动 / 我的。
 * 哪个页面当前选中，就把对应文字与图标点亮。
 */
object BottomBar {
    private const val GREEN = "#4CAF50"
    private const val GRAY = "#B8BAC2"

    /** 当前页：race / home / me */
    fun bind(activity: Activity, current: String) {
        val tabRace = activity.findViewById<View>(R.id.tabRace) ?: return
        val tabHome = activity.findViewById<View>(R.id.tabHome) ?: return
        val tabMe = activity.findViewById<View>(R.id.tabMe) ?: return

        highlight(activity, R.id.icoRace, R.id.txtRace, current == "race", GREEN, GRAY)
        highlight(activity, R.id.icoMe, R.id.txtMe, current == "me", GREEN, GRAY)
        // 中间首页键恒为绿色（凸起主入口），不需要切换

        tabRace.setOnClickListener {
            if (current != "race") go(activity, RaceActivity::class.java)
        }
        tabHome.setOnClickListener {
            if (current != "home") go(activity, HomeActivity::class.java)
        }
        tabMe.setOnClickListener {
            if (current != "me") go(activity, ProfileActivity::class.java)
        }
    }

    private fun highlight(
        activity: Activity, icoId: Int, txtId: Int, on: Boolean, onColor: String, offColor: String
    ) {
        val ico = activity.findViewById<ImageView>(icoId) ?: return
        val txt = activity.findViewById<TextView>(txtId) ?: return
        ico.setColorFilter(android.graphics.Color.parseColor(if (on) onColor else offColor))
        txt.setTextColor(android.graphics.Color.parseColor(if (on) onColor else offColor))
    }

    private fun go(activity: Activity, cls: Class<*>) {
        activity.startActivity(Intent(activity, cls))
        activity.overridePendingTransition(0, 0)
    }
}
