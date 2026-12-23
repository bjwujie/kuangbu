package com.wujie.runtrack

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var tvTime: TextView
    private lateinit var tvDistance: TextView
    private lateinit var tvPace: TextView
    private lateinit var tvElevation: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvGps: TextView
    private lateinit var btnToggle: ImageButton
    private lateinit var btnStop: ImageButton
    private lateinit var btnHistory: ImageButton
    private lateinit var btnShare: ImageButton
    private lateinit var btnProfile: ImageButton
    private lateinit var btnLock: ImageButton
    private lateinit var btnUnlock: ImageButton
    private lateinit var normalBar: View
    private lateinit var unlockBar: View
    private lateinit var btnBar: View
    private lateinit var ringStop: RingProgressView
    private lateinit var ringUnlock: RingProgressView
    private lateinit var hintStop: TextView
    private lateinit var hintUnlock: TextView
    private lateinit var metronomePanel: View
    private lateinit var btnMetronomeSwitch: TextView
    private lateinit var bpmDial: BpmDialView
    private var lastDialVisible = false
    private var lastMetronomeOn = false
    private var lastDialBpm = -1

    private var lastSeenDoneVersion = 0
    private var lastBtnState = -1   // 0=播放 1=暂停，避免重复 setImageResource
    private var locked = false      // 锁定态：除解锁键外全部收起，防口袋误触

    private companion object {
        const val REQ_IMPORT_GPX = 5001
    }

    /** 倒计时中、跑步中、暂停中都不允许离开本页——服务还在跑，离开就回不来了 */
    private fun runActive(): Boolean = countdownActive || TrackingService.liveRunning

    /** 拦截导航，返回 true 表示已拦下并提示用户 */
    private fun blockNavigation(): Boolean {
        if (!runActive()) return false
        Toast.makeText(this, "请先长按停止结束本次记录，再离开", Toast.LENGTH_SHORT).show()
        return true
    }

    // 停止键长按 3 秒才生效，防误碰
    private val stopHandler = Handler(Looper.getMainLooper())
    private var stopHoldRunnable: Runnable? = null
    private var stopTickRunnable: Runnable? = null
    private var stopHolding = false

    // 解锁键长按 2 秒才解开，同样带进度环
    private val unlockHandler = Handler(Looper.getMainLooper())
    private var unlockHoldRunnable: Runnable? = null
    private var unlockTickRunnable: Runnable? = null
    private var unlockHolding = false

    // 开始倒计时：3→2→1→运动开始啦，播完才真正启动服务（留时间把手机收好）
    private val countdownHandler = Handler(Looper.getMainLooper())
    private var countdownActive = false
    private var countdownPlayer: MediaPlayer? = null

    // 界面定时读服务的静态字段（realme 上广播投递不到，不依赖广播）。
    private val uiHandler = Handler(Looper.getMainLooper())
    private val uiPoll = object : Runnable {
        override fun run() {
            when {
                TrackingService.liveRunning && TrackingService.livePaused -> {
                    // 暂停时显示播放三角，提示"点此恢复"
                    setButtonState(0)
                    if (!stopHolding) tvStatus.text =
                        if (TrackingService.liveAutoPaused) "已自动暂停" else "已暂停"
                    tvGps.text = "GPS  已暂停"
                    updateUI(TrackingService.liveDistance, TrackingService.liveDuration,
                        TrackingService.liveElevation)
                }
                TrackingService.liveRunning -> {
                    setButtonState(1)
                    if (!stopHolding) tvStatus.text = "跑步中"
                    tvGps.text = if (TrackingService.liveGpsOk) "GPS  信号正常"
                                 else "GPS  搜星中…"
                    updateUI(TrackingService.liveDistance, TrackingService.liveDuration,
                        TrackingService.liveElevation)
                }
                else -> {
                    setButtonState(0)
                    // 没有进行中的会话时显示待机文案（结束时别覆盖"运动已结束"）
                    if (!stopHolding && !countdownActive && tvStatus.text !in
                        listOf("已保存", "未采集到轨迹", "运动已结束")) {
                        tvStatus.text = "准备就绪"
                        tvGps.text = "GPS  待定位"
                    }
                    // 结束/待机后计时归零，不残留上一次的时长、距离
                    if (!stopHolding && !countdownActive && !runActive()) {
                        updateUI(0f, 0L, 0f)
                    }
                }
            }
            syncMetronomePanel()
            // 服务刚结束一次记录 → 弹提示 / 跳详情
            if (TrackingService.doneVersion != lastSeenDoneVersion) {
                lastSeenDoneVersion = TrackingService.doneVersion
                onTrackingDone(TrackingService.lastDoneId)
            }
            uiHandler.postDelayed(this, 250L)
        }
    }

    private fun setButtonState(state: Int) {
        if (state == lastBtnState) return
        lastBtnState = state
        btnToggle.setImageResource(if (state == 1) R.drawable.ic_pause else R.drawable.ic_play)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvTime = findViewById(R.id.tvTime)
        tvDistance = findViewById(R.id.tvDistance)
        tvPace = findViewById(R.id.tvPace)
        tvElevation = findViewById(R.id.tvElevation)
        tvStatus = findViewById(R.id.tvStatus)
        tvGps = findViewById(R.id.tvGps)
        btnToggle = findViewById(R.id.btnToggle)
        btnStop = findViewById(R.id.btnStop)
        btnHistory = findViewById(R.id.btnHistory)
        btnShare = findViewById(R.id.btnShare)
        btnProfile = findViewById(R.id.btnProfile)
        btnLock = findViewById(R.id.btnLock)
        btnUnlock = findViewById(R.id.btnUnlock)
        normalBar = findViewById(R.id.normalBar)
        unlockBar = findViewById(R.id.unlockBar)
        btnBar = findViewById(R.id.btnBar)
        ringStop = findViewById(R.id.ringStop)
        ringUnlock = findViewById(R.id.ringUnlock)
        hintStop = findViewById(R.id.hintStop)
        hintUnlock = findViewById(R.id.hintUnlock)
        metronomePanel = findViewById(R.id.metronomePanel)
        btnMetronomeSwitch = findViewById(R.id.btnMetronomeSwitch)
        bpmDial = findViewById(R.id.bpmDial)
        setupMetronomeDial()

        lastSeenDoneVersion = TrackingService.doneVersion
        lastBtnState = -1

        // 华为部分机型宽度只有 320dp 左右，固定 312dp 的按钮组会裁掉「历史」；
        // 等布局完成后按实际可用宽度等比缩放四个按钮和间距。
        normalBar.post { fitBottomBar(normalBar.width) }

        // 播放键：开始 → 暂停 → 恢复，三态循环
        btnToggle.setOnClickListener {
            if (countdownActive) return@setOnClickListener
            when {
                !TrackingService.liveRunning -> startTracking()
                TrackingService.livePaused -> sendAction(TrackingService.ACTION_RESUME)
                else -> sendAction(TrackingService.ACTION_PAUSE)
            }
        }
        // 停止键：按住 3 秒才结束，中途松手取消
        btnStop.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (countdownActive) {
                        cancelCountdown()
                        Toast.makeText(this, "已取消倒计时", Toast.LENGTH_SHORT).show()
                    } else if (!TrackingService.liveRunning) {
                        Toast.makeText(this, "还没有开始记录，先点播放键", Toast.LENGTH_SHORT).show()
                    } else {
                        startStopHold()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (stopHolding) cancelStopHold()
                    true
                }
                else -> false
            }
        }
        // 锁定键：只在跑步中可锁，锁后除长按解锁外全部收起
        btnLock.setOnClickListener {
            if (locked) return@setOnClickListener
            if (!TrackingService.liveRunning) {
                Toast.makeText(this, "先点播放键开始记录", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (stopHolding || countdownActive) return@setOnClickListener
            setLocked(true)
        }
        // 解锁键：长按 2 秒，进度环走满才解开
        btnUnlock.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startUnlockHold()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (unlockHolding) cancelUnlockHold()
                    true
                }
                else -> false
            }
        }
        btnHistory.setOnClickListener {
            if (blockNavigation()) return@setOnClickListener
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        btnShare.setOnClickListener {
            if (blockNavigation()) return@setOnClickListener
            showShareMenu()
        }
        btnProfile.setOnClickListener {
            if (blockNavigation()) return@setOnClickListener
            startActivity(Intent(this, ProfileActivity::class.java))
        }

        requestPermissionsIfNeeded()

        // PB 规则升级（整段时长 → 跑满标准距离插值）：用本地历史按新规则重算一次
        PbAnnouncer.migratePbRuleIfNeeded(this)

        // 上次记录没正常结束（进程被杀/手机重启）：稍等界面起来再提示恢复或保存
        uiHandler.postDelayed({ checkUnfinishedSession() }, 600L)

        // 从首页「去运动」进入：权限齐备则自动开始倒计时。
        // 若本地还有未正常结束的会话，先不自动开跑，让下面的恢复对话框先问清楚。
        val hasUnfinishedSession = !runActive() && SessionStore.load(this) != null
        if (intent.getBooleanExtra("autostart", false) && hasLocationPermission() &&
            !runActive() && !hasUnfinishedSession
        ) {
            startTracking()
        }
    }

    /** 计时页右侧步频拨盘：上下滑逐档调 BPM，顶部方框开关可随时开关 */
    private fun setupMetronomeDial() {
        bpmDial.bpm = UserPrefs.getMetronomeBpm(this)
        bpmDial.beatOn = UserPrefs.getMetronomeEnabled(this)
        bpmDial.onBpmChanged = { v ->
            UserPrefs.setMetronomeBpm(this, v)
            // 已在跑且节拍开着：立刻按新步频打拍，不用等下一轮
            if (TrackingService.liveRunning && !TrackingService.livePaused &&
                UserPrefs.getMetronomeEnabled(this)
            ) {
                Metronome.start(this, v)
            }
        }
        btnMetronomeSwitch.setOnClickListener {
            val on = !UserPrefs.getMetronomeEnabled(this)
            UserPrefs.setMetronomeEnabled(this, on)
            syncMetronomePanel()
            if (on) {
                if (TrackingService.liveRunning && !TrackingService.livePaused) {
                    Metronome.start(this, UserPrefs.getMetronomeBpm(this))
                }
                Toast.makeText(this, "节拍器已开启 · ${UserPrefs.getMetronomeBpm(this)} 步/分钟", Toast.LENGTH_SHORT).show()
            } else {
                Metronome.stop()
                Toast.makeText(this, "节拍器已关闭", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 只在跑步中且未锁定时显示，并与设置页共用同一组偏好 */
    private fun syncMetronomePanel() {
        val show = TrackingService.liveRunning && !locked
        if (show != lastDialVisible) {
            metronomePanel.visibility = if (show) View.VISIBLE else View.GONE
            lastDialVisible = show
        }
        if (!show) return
        val on = UserPrefs.getMetronomeEnabled(this)
        if (on != lastMetronomeOn) {
            bpmDial.beatOn = on
            btnMetronomeSwitch.setBackgroundResource(
                if (on) R.drawable.bg_bpm_switch_on else R.drawable.bg_bpm_switch_off
            )
            btnMetronomeSwitch.text = if (on) "✓" else ""
            lastMetronomeOn = on
        }
        val bpm = UserPrefs.getMetronomeBpm(this)
        if (bpm != lastDialBpm) {
            bpmDial.bpm = bpm
            lastDialBpm = bpm
        }
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    /** 底部四键按实际宽度等比缩放，窄屏也能完整显示「分享/开始/停止/历史」 */
    private fun fitBottomBar(availablePx: Int) {
        if (availablePx <= 0) return
        val scale = (availablePx.toFloat() / dp(312f)).coerceIn(0.62f, 1f)
        fun size(v: View, w: Float, h: Float) {
            v.layoutParams.width = dp(w * scale)
            v.layoutParams.height = dp(h * scale)
        }
        fun marginStart(v: View, m: Float) {
            (v.layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(m * scale)
        }
        val stopWrap = findViewById<View>(R.id.stopWrap)
        val toggleWrap = btnToggle.parent as View
        val unlockWrap = btnUnlock.parent as View

        btnBar.layoutParams.height = dp(84f * scale)
        size(btnShare, 52f, 52f)
        size(toggleWrap, 84f, 84f); size(btnToggle, 84f, 84f); marginStart(toggleWrap, 12f)
        size(stopWrap, 84f, 84f); size(btnStop, 84f, 84f); size(ringStop, 84f, 84f); marginStart(stopWrap, 16f)
        size(btnHistory, 52f, 52f); marginStart(btnHistory, 12f)
        unlockBar.layoutParams.height = dp(84f * scale)
        size(unlockWrap, 84f, 84f); size(btnUnlock, 84f, 84f); size(ringUnlock, 84f, 84f)
    }

    /** 通知栏/首页「去运动」复用现有的计时页，不再栈里叠多个 MainActivity */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra("returnOnly", false) == true && TrackingService.liveRunning) {
            Toast.makeText(this, "已回到计时页面", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (blockNavigation()) return
        super.onBackPressed()
    }

    private fun sendAction(action: String) {
        val i = Intent(this, TrackingService::class.java).putExtra("action", action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
    }

    private fun startTracking() {
        if (!hasLocationPermission()) {
            requestPermissionsIfNeeded()
            Toast.makeText(this, "请先给定位权限", Toast.LENGTH_SHORT).show()
            return
        }
        // 先播 3→2→1→运动开始啦，倒数结束才真正开跑；这样锁屏收手机的时间不会计入
        countdownActive = true
        setButtonState(1)
        playCountdownStep(
            listOf(
                R.raw.countdown_3 to "3",
                R.raw.countdown_2 to "2",
                R.raw.countdown_1 to "1",
                R.raw.countdown_go to "运动开始啦"
            ), 0
        )
    }

    /** 串行播报倒计时语音，每段播完接下一段，全部播完才真正启动服务 */
    private fun playCountdownStep(steps: List<Pair<Int, String>>, index: Int) {
        if (!countdownActive) return
        if (index >= steps.size) { reallyStartTracking(); return }
        val (resId, label) = steps[index]
        tvStatus.text = label
        tvGps.text = "准备开始…"
        val next = { playCountdownStep(steps, index + 1) }
        try {
            countdownPlayer?.release()
            val mp = MediaPlayer.create(this, resId)
            countdownPlayer = mp
            if (mp == null) { countdownHandler.postDelayed(next, 900L); return }
            mp.setOnCompletionListener {
                try { it.release() } catch (_: Exception) {}
                if (countdownPlayer === it) countdownPlayer = null
                if (countdownActive) next()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (countdownActive) countdownHandler.postDelayed(next, 900L)
                true
            }
            mp.start()
        } catch (e: Exception) {
            countdownHandler.postDelayed(next, 900L)
        }
    }

    /** 倒计时结束：真正启动记录服务，计时/GPS 从这里才开始 */
    private fun reallyStartTracking() {
        countdownActive = false
        sendAction(TrackingService.ACTION_START)
        tvStatus.text = "跑步中"
        tvGps.text = "GPS  搜星中…"
        setButtonState(1)
    }

    /** 倒计时中途被停止键取消 */
    private fun cancelCountdown() {
        countdownActive = false
        countdownHandler.removeCallbacksAndMessages(null)
        try { countdownPlayer?.stop() } catch (_: Exception) {}
        try { countdownPlayer?.release() } catch (_: Exception) {}
        countdownPlayer = null
        tvStatus.text = "准备就绪"
        tvGps.text = "GPS  待定位"
        setButtonState(0)
    }

    /** 震动反馈：按下停止键、长按满 3 秒真正停止时各震一次 */
    private fun vibrate(ms: Long) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(ms)
        }
    }

    /** 开始长按停止：进度环 3 秒走满，气泡提示，满 3 秒才真正停止 */
    private fun startStopHold() {
        vibrate(50L)   // 按下瞬间短震确认
        stopHolding = true
        hintStop.visibility = View.VISIBLE
        ringStop.active = true
        ringStop.progress = 0f
        val start = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                if (!stopHolding) return
                ringStop.progress = (System.currentTimeMillis() - start) / 3000f
                stopHandler.postDelayed(this, 30L)
            }
        }
        stopTickRunnable = tick
        stopHandler.post(tick)
        stopHoldRunnable = Runnable {
            stopHolding = false
            stopHandler.removeCallbacks(tick)
            hintStop.visibility = View.GONE
            ringStop.active = false
            ringStop.progress = 0f
            vibrate(160L)  // 真正停止时再震一次
            stopTracking()
        }.also { stopHandler.postDelayed(it, 3000L) }
    }

    /** 中途松手：取消长按，收起气泡和进度环 */
    private fun cancelStopHold() {
        stopHoldRunnable?.let { stopHandler.removeCallbacks(it) }
        stopTickRunnable?.let { stopHandler.removeCallbacks(it) }
        stopHoldRunnable = null
        stopTickRunnable = null
        stopHolding = false
        hintStop.visibility = View.GONE
        ringStop.active = false
        ringStop.progress = 0f
        tvStatus.text = if (TrackingService.liveRunning) {
            if (TrackingService.livePaused) {
                if (TrackingService.liveAutoPaused) "已自动暂停" else "已暂停"
            } else "跑步中"
        } else "准备就绪"
    }

    /** 进入锁定态：收起全部按钮/数据行，只留居中的黄色解锁键 */
    private fun setLocked(on: Boolean) {
        locked = on
        TrackingService.liveLocked = on   // 锁定时通知栏不显示暂停/结束按钮
        btnLock.visibility = if (on) View.GONE else View.VISIBLE
        btnProfile.visibility = if (on) View.GONE else View.VISIBLE
        tvGps.visibility = if (on) View.GONE else View.VISIBLE
        tvElevation.visibility = if (on) View.GONE else View.VISIBLE
        normalBar.visibility = if (on) View.GONE else View.VISIBLE
        unlockBar.visibility = if (on) View.VISIBLE else View.GONE
        syncMetronomePanel()
        if (!on) {
            hintUnlock.visibility = View.GONE
            ringUnlock.active = false
            ringUnlock.progress = 0f
        }
    }

    /** 开始长按解锁：进度环 2 秒走满 */
    private fun startUnlockHold() {
        if (unlockHolding) return
        unlockHolding = true
        hintUnlock.visibility = View.VISIBLE
        ringUnlock.active = true
        ringUnlock.progress = 0f
        val start = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                if (!unlockHolding) return
                ringUnlock.progress = (System.currentTimeMillis() - start) / 2000f
                unlockHandler.postDelayed(this, 30L)
            }
        }
        unlockTickRunnable = tick
        unlockHandler.post(tick)
        unlockHoldRunnable = Runnable {
            unlockHolding = false
            unlockHandler.removeCallbacks(tick)
            cancelUnlockUi()
            setLocked(false)
        }.also { unlockHandler.postDelayed(it, 2000L) }
    }

    private fun cancelUnlockHold() {
        unlockHoldRunnable?.let { unlockHandler.removeCallbacks(it) }
        unlockTickRunnable?.let { unlockHandler.removeCallbacks(it) }
        unlockHoldRunnable = null
        unlockTickRunnable = null
        unlockHolding = false
        cancelUnlockUi()
    }

    private fun cancelUnlockUi() {
        hintUnlock.visibility = View.GONE
        ringUnlock.active = false
        ringUnlock.progress = 0f
    }

    private fun stopTracking() {
        if (!TrackingService.liveRunning) {
            Toast.makeText(this, "还没有开始记录", Toast.LENGTH_SHORT).show()
            return
        }
        sendAction(TrackingService.ACTION_STOP)
        tvStatus.text = "正在保存…"
    }

    private fun onTrackingDone(id: Long) {
        val saved = id > 0
        // 结束只做一件事：标题提示 + 语音播报（服务里那段），不跳详情、不弹多余提示。
        // 想看数据由右下角「历史」按钮自己进。
        if (locked) setLocked(false)
        tvStatus.text = if (saved) "运动已结束" else "未采集到轨迹"
        if (!saved) {
            Toast.makeText(this@MainActivity, "没拿到定位数据，未保存", Toast.LENGTH_SHORT).show()
            return
        }
        // PB 播报：服务里已判定并落 pending，这里延时 2.2s 安排播报，
        // 给"运动已结束"本地语音让路（两段语音不叠）。用独立 TTS，服务 stopSelf 不影响。
        PbAnnouncer.init(this)
        PbAnnouncer.scheduleFlush(2200L)
    }

    /** 分享与导出菜单：海报 / 单条 GPX / 全部 GPX / 从 GPX 导入 */
    private fun showShareMenu() {
        val records = TrackStore.loadAll(this)
        if (records.isEmpty()) {
            Toast.makeText(this, "还没有记录可以分享，先去跑一圈吧", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("分享与导出")
            .setItems(
                arrayOf("分享最近一次海报", "导出最近一次 GPX", "导出全部 GPX", "从 GPX 导入历史")
            ) { _, which ->
                when (which) {
                    0 -> PosterShare.shareLatest(this)
                    1 -> shareFile(GpxStore.exportRecord(this, records.first()), "导出最近一次 GPX")
                    2 -> shareFile(GpxStore.exportAll(this, records), "导出全部 GPX")
                    3 -> pickGpxFile()
                }
            }
            .show()
    }

    /** 海报与结果页保持一致：优先用记录固化下来的地图快照，其次才退化自绘 */
    private fun shareLatestPoster(r: TrackRecord) {
        val bmp: Bitmap
        try {
            bmp = PosterGenerator.generate(
                this, r, true,
                MapSnapStore.load(this, r.id),
                PosterStyle.from(UserPrefs.getPosterStyle(this)),
                UserPrefs.loadPosterBg(this)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "海报生成失败：${e.message}", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = saveAndGetUri(bmp) ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "今日${r.type} ${r.distanceText()} 公里，晒晒轨迹~")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "分享到"))
    }

    /** 把导出的 GPX 交给系统分享（微信/邮件/文件管理器） */
    private fun shareFile(f: File?, title: String) {
        if (f == null) {
            Toast.makeText(this, "导出失败，请检查存储空间", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        } catch (e: Exception) {
            null
        }
        if (uri == null) {
            Toast.makeText(this, "已导出到 ${f.absolutePath}", Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, title))
    }

    private fun pickGpxFile() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/gpx+xml", "application/xml", "text/xml", "text/plain")
            )
        }
        try {
            startActivityForResult(pick, REQ_IMPORT_GPX)
        } catch (e: Exception) {
            Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_GPX || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        Toast.makeText(this, "正在导入 GPX…", Toast.LENGTH_SHORT).show()
        Thread {
            val imported = GpxStore.importFrom(this, uri)
            if (imported.isNotEmpty()) {
                try {
                    PbAnnouncer.recomputeFromRecords(this, imported)   // 导入即补算 PB
                } catch (e: Exception) {
                    android.util.Log.w("RT_DEBUG", "pb recompute failed: ${e.message}")
                }
            }
            runOnUiThread {
                if (imported.isEmpty()) {
                    Toast.makeText(this, "没有读到有效轨迹", Toast.LENGTH_LONG).show()
                } else {
                    val km = imported.sumOf { it.distance.toDouble() } / 1000.0
                    Toast.makeText(
                        this,
                        "已导入 ${imported.size} 条轨迹，共 ${String.format("%.2f", km)} 公里",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    /** 启动时发现未正常结束的记录：恢复继续 / 保存为记录 / 丢弃 */
    private fun checkUnfinishedSession() {
        if (TrackingService.liveRunning || countdownActive) return
        val s = SessionStore.load(this) ?: return
        if (s.points.size < 2 && s.distance < 10f) {
            SessionStore.clear(this)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("发现未结束的记录")
            .setMessage(
                "上次记录没有正常结束，已保存 ${s.distanceText()} 公里 / ${s.durationText()}。\n" +
                    "可以恢复继续记录，也可以把它保存成一条历史记录。"
            )
            .setPositiveButton("恢复继续") { _, _ -> restoreSession() }
            .setNeutralButton("保存为记录") { _, _ -> saveSessionAsRecord(s) }
            .setNegativeButton("丢弃") { _, _ -> SessionStore.clear(this) }
            .show()
    }

    /** 让服务从 SessionStore 快照接着记（服务端读取快照，这里只传恢复标记） */
    private fun restoreSession() {
        if (!hasLocationPermission()) {
            requestPermissionsIfNeeded()
            Toast.makeText(this, "请先给定位权限，再点播放键恢复记录", Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, TrackingService::class.java)
            .putExtra("action", TrackingService.ACTION_START)
            .putExtra(TrackingService.EXTRA_RESTORE, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        tvStatus.text = "跑步中"
        tvGps.text = "GPS  搜星中…"
        Toast.makeText(this, "已恢复上次记录", Toast.LENGTH_SHORT).show()
    }

    /** 把会话快照直接存成一条正式记录，并补算 PB */
    private fun saveSessionAsRecord(s: SessionStore.Session) {
        val rec = SessionStore.toRecord(s)
        if (rec.points.size < 2) {
            Toast.makeText(this, "轨迹点太少，无法保存", Toast.LENGTH_SHORT).show()
            SessionStore.clear(this)
            return
        }
        TrackStore.save(this, rec)
        SessionStore.clear(this)
        try {
            PbAnnouncer.recomputeFromRecords(this, listOf(rec))
        } catch (e: Exception) {
            android.util.Log.w("RT_DEBUG", "pb recompute failed: ${e.message}")
        }
        Toast.makeText(this, "已保存为一条记录", Toast.LENGTH_SHORT).show()
    }

    private fun saveAndGetUri(bitmap: Bitmap): Uri? {
        return try {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Posters")
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "track_${System.currentTimeMillis()}.png")
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
        } catch (e: Exception) {
            Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
            null
        }
    }

    private fun updateUI(distance: Float, duration: Long, elevation: Float) {
        val sec = duration / 1000
        tvTime.text = String.format("%02d:%02d", sec / 60, sec % 60)
        tvDistance.text = String.format("%.2f", distance / 1000f)
        val pace = if (distance > 0f) {
            val spk = (duration / 1000f) / (distance / 1000f)
            String.format("%d'%02d\"", (spk / 60).toInt(), (spk % 60).toInt())
        } else "--'--"
        tvPace.text = pace
        tvElevation.text = "步数  ${TrackingService.liveSteps}    ·    累计爬升  ${elevation.toInt()} m"
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsIfNeeded() {
        // 第一批：前台定位 + 通知。ACCESS_BACKGROUND_LOCATION 绝不能和其它权限一起申请。
        val need = mutableListOf<String>()
        if (!hasLocationPermission()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // 硬件计步（STEP_DETECTOR / STEP_COUNTER）在 Android 10+ 需要活动识别权限；
        // 不给也能跑，服务会自动退回加速度计算法。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) !=
                PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (need.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, need.toTypedArray(), 100)
        }
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            hasLocationPermission() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 101)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            requestBackgroundLocationIfNeeded()
        } else if (requestCode == 101) {
            Toast.makeText(this, "若刚才没选「始终允许」，熄屏后可能无法继续记录", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshProfileAvatar()
        normalBar.post { fitBottomBar(normalBar.width) }
        uiHandler.post(uiPoll)
    }

    /** 右上角个人资料按钮同步用户头像：有自定义头像显示圆形图，没有则保留占位图 */
    private fun refreshProfileAvatar() {
        val bmp = UserPrefs.loadAvatar(this)?.let { toCircleAvatar(it) }
        if (bmp != null) {
            // 自定义头像铺满整个圆形按钮，不留灰环
            btnProfile.setImageBitmap(bmp)
            btnProfile.setPadding(0, 0, 0, 0)
        } else {
            btnProfile.setImageResource(R.mipmap.ic_launcher)
            val p = (9 * resources.displayMetrics.density).toInt()
            btnProfile.setPadding(p, p, p, p)
        }
    }

    private fun toCircleAvatar(src: Bitmap): Bitmap {
        val side = minOf(src.width, src.height)
        val x = (src.width - side) / 2
        val y = (src.height - side) / 2
        val square = Bitmap.createBitmap(src, x, y, side, side)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.BitmapShader(
                square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP
            )
        }
        c.drawCircle(side / 2f, side / 2f, side / 2f, paint)
        return out
    }

    override fun onPause() {
        super.onPause()
        if (stopHolding) cancelStopHold()
        if (unlockHolding) cancelUnlockHold()
        uiHandler.removeCallbacks(uiPoll)
    }

    override fun onDestroy() {
        super.onDestroy()
        countdownActive = false
        countdownHandler.removeCallbacksAndMessages(null)
        unlockHandler.removeCallbacksAndMessages(null)
        try { countdownPlayer?.release() } catch (_: Exception) {}
        countdownPlayer = null
    }
}
