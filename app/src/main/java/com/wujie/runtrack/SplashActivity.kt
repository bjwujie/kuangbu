package com.wujie.runtrack

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity

/** 启动页：展示引导图片刻后进入首页 */
class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        // 后台静默检查 GitHub Releases：不限制网络，失败不打扰用户
        UpdateChecker.checkAsync(this)

        // 停留 1.4 秒，给用户看清启动页；返回键可立即跳过
        Handler(Looper.getMainLooper()).postDelayed({ enterHome() }, 1400L)
    }

    private fun enterHome() {
        if (isFinishing) return
        startActivity(Intent(this, HomeActivity::class.java))
        finish()
        overridePendingTransition(0, 0)
    }

    override fun onBackPressed() {
        // 启动页按返回直接跳过，不留在栈里
        enterHome()
    }
}
