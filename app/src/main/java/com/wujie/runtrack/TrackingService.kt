package com.wujie.runtrack

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Locale

/**
 * 前台定位服务：熄屏后仍持续采集 GPS。
 * 每次定位回调算距离、爬升，通过静态字段把实时数据发给界面。
 */
class TrackingService : Service(), LocationListener {

    companion object {
        const val CHANNEL_ID = "runtrack_tracking"

        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"

        /** 启动记录时带上它，表示从 SessionStore 快照恢复未结束的会话 */
        const val EXTRA_RESTORE = "restore"

        // 未完成会话增量落盘节奏：每 30 秒或每 50 个点写一次
        private const val SESSION_SAVE_INTERVAL_MS = 30_000L
        private const val SESSION_SAVE_POINT_STEP = 50

        // 语音引擎候选：系统默认优先（系统/用户已配好中文语音数据），再退第三方中文引擎。
        // 不再首选 com.oplus.ttsaccessibilityengine：realme 上它能就绪、speak 也返回成功，却完全没有声音。
        private val TTS_ENGINES = arrayOf<String?>(null, "com.yuemeng.speechsuite")
        private const val KM_UTTERANCE_PREFIX = "km_"
        private const val KM_SPEAK_TIMEOUT_MS = 5_000L   // 5 秒还没开播 → 判定静默失败（冷启动首次合成可能接近 3 秒）

        // 界面与服务的实时数据通道。Service 和 Activity 默认同进程，静态字段直接可见，
        // 不依赖系统广播——realme 上广播投递不稳定，这里用内存共享最可靠。
        @Volatile var liveRunning = false
        @Volatile var livePaused = false        // 会话在但已暂停
        @Volatile var liveGpsOk = false         // 收到过定位
        @Volatile var liveDistance = 0f
        @Volatile var liveDuration = 0L
        @Volatile var liveElevation = 0f
        @Volatile var liveSteps = 0            // 实时步数，界面轮询读取
        @Volatile var lastDoneId = 0L      // 0=无；正数=已保存记录id；-1=没采到点
        @Volatile var doneVersion = 0      // 每次结束记录 +1，界面靠它发现"刚刚结束了"
        @Volatile var liveAutoPaused = false  // 静止自动暂停中（界面区分「已暂停/已自动暂停」）
        @Volatile var liveLocked = false      // 界面锁定态：锁定时通知栏不显示控制按钮

        // 采样要给得勤，慢速爬山 2 秒才走 1~2 米，原先 2 秒+3 米的组合会让系统
        // 把整段山路回调都吞掉，只剩山下/山上两个点 → 轨迹画成一条直线。
        private const val GPS_INTERVAL_MS = 1000L       // 1 秒采一次
        private const val PROVIDER_MIN_DISTANCE_M = 0f  // 距离过滤交给下面的中值滤波

        private const val MIN_MOVE_M = 3f               // 中值点离基准 3 米才计距离/记点
        private const val MEDIAN_WINDOW = 5             // 5 个定位取中值，压掉原地抖动
        private const val MAX_GPS_ACCURACY_M = 60f      // 精度差于 60 米的 GPS 点不要
        private const val MAX_NETWORK_ACCURACY_M = 300f // 网络定位只在没 GPS 时兜底
        private const val GPS_FRESH_MS = 15_000L        // 15 秒内有 GPS，忽略网络点
        private const val JUMP_DISTANCE_M = 150f        // 单点跳这么远当信号丢失，不累计
        // 步行速度上限：只决定"这段算不算里程"。超过它的段不再丢点，
        // 而是保留轨迹点并标记为可疑段（TrackPoint.FLAG_SUSPECT），供事后校验取证据。
        private const val MAX_WALK_SPEED_MPS = 4f       // 14.4 km/h
        // GPS 高度噪声很大（室内误差可达十几米）。只有高度精度够、且单次变化在合理
        // 区间内才计入爬升，否则几百个点的抖动会累加出几十米的假爬升。
        private const val MIN_ELEVATION_STEP_M = 3.0   // 小于 3 米的抖动忽略
        private const val MAX_ELEVATION_STEP_M = 50.0  // 单帧跳变 >50 米当噪声丢弃
        private const val MAX_VERTICAL_ACCURACY_M = 10f // 高度精度差于 10 米不采信

        // 计步参数：加速度合成值去掉重力后，超过峰阈且离上一步够远才算一步。
        // 阈值太低会把手抖/车颠计进去，太高会漏掉慢走；250ms 间隔 ≈ 最快 240 步/分。
        private const val STEP_THRESHOLD = 2.0f       // 线性加速度峰值阈值 m/s²
        private const val STEP_MIN_GAP_MS = 250L      // 两步最小间隔
        private const val GRAVITY_ALPHA = 0.8f        // 低通系数：越大越平滑地分离重力

        // 超速自动暂停：配速快于 3'00"/km（= 20km/h）视为非跑步（开车/坐车/骑车）。
        // 要求连续 3 次采样都超速才触发，避免单点 GPS 跳变误伤真实跑步。
        private const val SPEED_LIMIT_MPS = 20f / 3.6f   // 5.56 m/s
        private const val OVER_SPEED_STREAK = 3
        private const val SPEED_SAMPLE_MIN_DT_MS = 800L  // 间隔太短算不准速度
        private const val SPEED_SAMPLE_MAX_DT_MS = 10_000L
        // 超速暂停的两道否决（室内 GPS 漂移会让"速度"虚高，必须靠别的信号把关）：
        //  1) 最近 4 秒步数增量 ≥2 → 人在走/跑，不是坐车，哪怕 GPS 算出的速度超了也不暂停
        //  2) 定位精度差于 30 米 → 这个点本身不可信，不拿它判超速（室内常见 30~60 米）
        private const val OVER_SPEED_STEP_WINDOW_MS = 4_000L
        private const val OVER_SPEED_STEP_DELTA = 2
        private const val OVER_SPEED_MAX_ACCURACY_M = 30f

        // ===== 静止自动暂停 / 恢复：距离窗口 + 迟滞 =====
        // 口径：停住判定偏保守、恢复判定偏灵敏。
        //  - 停：15 秒位移 < 8 米（0.53m/s）才算站着不动，且窗口里必须有步数增量才放行；
        //    走路/慢跑/原地走（1.2~1.5m/s）一律不暂停，不能因为配速慢就停表。
        //  - 起：4 秒位移 ≥ 4 米（1m/s）就确认恢复，避免慢走起步要等五六秒；
        //    恢复后 15 秒内不再判停，靠这一道短冷却防抖，而不是拉长恢复门槛。
        private const val STATIONARY_WINDOW_MS = 15_000L   // 判静止看最近 15 秒
        private const val STATIONARY_DIST_M = 8f           // 15 秒位移 < 8 米 → 站着不动
        private const val MIN_STATIONARY_STEP_DELTA = 3    // 窗口内步数增量 ≥3 → 正在走，绝不暂停
        private const val RESUME_WINDOW_MS = 4_000L        // 判恢复看最近 4 秒
        private const val RESUME_DIST_M = 3f               // 4 秒位移 ≥ 3 米（0.75m/s）→ 又动起来了
        // 步数是比 GPS 更可靠的恢复信号：室内/高楼里卫星位移可能长期是 0，
        // 只靠距离窗口会永远恢复不过来。自动暂停后累计 3 步就确认恢复。
        private const val RESUME_STEPS_NEEDED = 3
        private const val RESUME_STEP_BACKFILL_MS = 3_000L // 用步数恢复时补回的起步时间
        private const val PAUSE_MIN_HOLD_MS = 12_000L      // 进入暂停后至少 12 秒才允许自动恢复
        private const val RESUME_MIN_HOLD_MS = 15_000L     // 恢复后至少 15 秒才允许再判静止
        private const val RESUME_BACKFILL_MAX_MS = 6_000L  // 恢复时最多把起步这几秒补回计时
        private const val HINT_CLIP_MIN_GAP_MS = 1_500L     // 同一句提示音 1.5 秒内不重复播，避免叠音
        private const val KM_CLIP_GAP_MS = 120L             // 公里播报各段之间的停顿
        private const val MIN_WINDOW_SAMPLES = 4           // 窗口内定位点太少不判定（防丢星误判）

        // ===== 位移累加的合理性限制 =====
        private const val MAX_ACCUM_DT_MS = 10_000L        // 单段间隔 > 10 秒视为信号中断，不累加
        private const val RESUME_GAP_MAX_MS = 180_000L     // 暂停超过 3 分钟，恢复时不再补记这段
        private const val RESUME_GAP_MAX_M = 120f          // 暂停期间挪动超过 120 米不补记（可能坐车）

        // ===== 距离校准 =====
        // 全局校准系数：城市/林荫道 GPS 累计偏小，1.0 = 不修正。默认值放这里，
        // 实际值从 UserPrefs.getDistanceCalibration() 读（设置页接入前恒为 1.0）。
        private const val DEFAULT_DISTANCE_CALIB = 1.0f

        // 计步数据源优先级
        private const val STEP_MODE_DETECTOR = 0
        private const val STEP_MODE_COUNTER = 1
        private const val STEP_MODE_ACCEL = 2
    }

    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private var startTime = 0L          // 本段计时起点（暂停后恢复会重置）
    private var elapsedMs = 0L          // 已累计的运动时长（不含暂停）
    // 距离基准只在「确实前进」时更新；原地抖动时不能跟着抖，否则一来一回都算里程。
    private val recentLocs = ArrayDeque<Location>()
    private var anchorLoc: Location? = null
    private var anchorAtMs = 0L
    private var lastGpsAtMs = 0L
    private var totalDistance = 0f
    private var elevationGain = 0f
    private var lastAltitude: Double? = null
    private val points = mutableListOf<TrackPoint>()
    private var running = false
    private var paused = false
    private var overSpeedStreak = 0        // 连续超速采样计数
    private var autoPausedBySpeed = false  // 本次暂停是否由超速触发（通知标题区分）
    private var lastLocAccuracy = Float.MAX_VALUE  // 最近一次定位的精度（米），超速判定要挡掉低精度点

    // 计步状态：sensorValues 存低通后的重力向量，stepCount 是本段累计步数
    private val gravity = FloatArray(3)
    private var gravityInit = false
    private var aboveThreshold = false       // 上一帧是否在峰上，用于检测"穿越"事件
    private var lastStepAtMs = 0L
    @Volatile private var stepCount = 0   // 传感器线程写、主线程读，跨线程可见

    // 计步：优先系统硬件计步器（准且省电），没有/没权限才退回加速度峰值算法
    private var stepSensor: Sensor? = null
    private var stepSensorMode = STEP_MODE_ACCEL
    private var lastCounterSteps: Int? = null

    // 静止自动暂停 / 恢复判定：近期定位滑动窗口，用"位移 + 步数"当判据
    private class MoveSample(val t: Long, val lat: Double, val lng: Double, val steps: Int)
    private val moveSamples = ArrayDeque<MoveSample>()
    private var pauseStartedAtMs = 0L         // 本次暂停开始时刻（用于最短保持时间）
    private var resumeAtMs = 0L               // 最近一次恢复时刻（用于恢复后的宽限）
    private var lastPauseClipAt = 0L          // 上次播"运动已暂停"的时刻（1.5s 内不重播）
    private var lastResumeClipAt = 0L         // 上次播"运动已恢复"的时刻
    private var autoPausedByInactivity = false
    private var resumeSteps = 0               // 自动暂停后累计的步数（判断"人又动起来了"）
    private var stepSensorRegistered = false   // 计步传感器当前是否处于订阅状态

    // 采集留痕：可疑段位移合计 / GPS 断点次数，随记录一起落盘
    private var suspectDistance = 0f
    private var gapCount = 0
    private var resumeFromPoint: TrackPoint? = null   // 暂停前最后一个点，恢复后把这段位移补记回来
    private var distanceCalib = DEFAULT_DISTANCE_CALIB // 距离校准系数（全局，默认 1.0）
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastSessionSaveAt = 0L          // 上次会话落盘时间
    private var lastSessionSavedPointCount = 0   // 上次落盘时的轨迹点数

    /** 注册计步传感器：STEP_DETECTOR → STEP_COUNTER → 加速度计兜底。暂停时是否注销由调用方决定。 */
    private fun registerStepSensor() {
        try {
            if (sensorManager == null) sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val hasActivityPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) ==
                    PackageManager.PERMISSION_GRANTED
            } else true
            val detector = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
            val counter = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
            val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val chosen = when {
                hasActivityPerm && detector != null -> { stepSensorMode = STEP_MODE_DETECTOR; detector }
                hasActivityPerm && counter != null -> { stepSensorMode = STEP_MODE_COUNTER; counter }
                accel != null -> { stepSensorMode = STEP_MODE_ACCEL; accel }
                else -> null
            }
            stepSensor = chosen
            if (chosen == null) {
                Log.w("RT_DEBUG", "no step sensor on this device")
                stepSensorRegistered = false
                return
            }
            stepSensorRegistered = sensorManager?.registerListener(
                stepSensorListener, chosen, SensorManager.SENSOR_DELAY_UI
            ) == true
            gravityInit = false
            aboveThreshold = false
            lastCounterSteps = null
            Log.d("RT_DEBUG", "step sensor registered mode=$stepSensorMode ok=$stepSensorRegistered")
        } catch (e: Exception) {
            stepSensorRegistered = false
            Log.w("RT_DEBUG", "register step sensor failed: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun unregisterStepSensor() {
        try { sensorManager?.unregisterListener(stepSensorListener) } catch (_: Exception) {}
        stepSensorRegistered = false
    }

    /** 计步核心：系统硬件计步优先；加速度峰值算法只在没有硬件计步时兜底 */
    private val stepSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!running) return
            // 自动暂停期间保留传感器，只用它判断"人又动起来了"，不计步、不累计
            val autoResumeWatching = paused && autoPausedByInactivity
            if (paused && !autoResumeWatching) return
            val now = System.currentTimeMillis()

            when (stepSensorMode) {
                STEP_MODE_DETECTOR -> {
                    if (event.sensor.type != Sensor.TYPE_STEP_DETECTOR) return
                    lastStepAtMs = now
                    if (!paused) {
                        stepCount++
                        liveSteps = stepCount
                    } else {
                        onStepsWhileAutoPaused(now, 1)
                    }
                }
                STEP_MODE_COUNTER -> {
                    if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
                    val cumulative = event.values[0].toInt()
                    val prev = lastCounterSteps
                    lastCounterSteps = cumulative
                    if (prev == null) return
                    val delta = (cumulative - prev).coerceIn(0, 500)
                    if (delta > 0) {
                        lastStepAtMs = now
                        if (!paused) {
                            stepCount += delta
                            liveSteps = stepCount
                        } else {
                            onStepsWhileAutoPaused(now, delta)
                        }
                    }
                }
                else -> {
                    if (event.sensor.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3) return
                    val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                    if (!gravityInit) {
                        gravity[0] = x; gravity[1] = y; gravity[2] = z
                        gravityInit = true
                        return
                    }
                    // 低通：gravity 缓慢跟随，代表重力分量；raw - gravity 即人体运动加速度
                    gravity[0] = GRAVITY_ALPHA * gravity[0] + (1 - GRAVITY_ALPHA) * x
                    gravity[1] = GRAVITY_ALPHA * gravity[1] + (1 - GRAVITY_ALPHA) * y
                    gravity[2] = GRAVITY_ALPHA * gravity[2] + (1 - GRAVITY_ALPHA) * z
                    val lx = x - gravity[0]; val ly = y - gravity[1]; val lz = z - gravity[2]
                    val mag = sqrt(lx * lx + ly * ly + lz * lz)
                    val isPeak = mag > STEP_THRESHOLD
                    if (isPeak && !aboveThreshold) {
                        val prevStepAt = lastStepAtMs
                        lastStepAtMs = now
                        // 只在"从峰下穿到峰上"的那一刻算一步，且离上一步够远；暂停时只用于判恢复
                        val farEnough = now - prevStepAt >= STEP_MIN_GAP_MS
                        if (farEnough) {
                            if (!paused) {
                                stepCount++
                                liveSteps = stepCount
                            } else {
                                onStepsWhileAutoPaused(now, 1)
                            }
                        }
                    }
                    aboveThreshold = isPeak
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    // 语音提示：本地 raw 资源，播完自动释放
    private var voicePlayer: MediaPlayer? = null
    // 整公里提示音用独立播放器：暂停/恢复/结束的语音会 release 共享的 voicePlayer，
    // 共用的话 beep 会被紧接着的语音直接掐掉（真我上表现为"既没语音也没叮声"）。
    private var beepPlayer: MediaPlayer? = null
    // 自动暂停/恢复的人声提示也用独立播放器：本机 TTS 引擎全部初始化失败，
    // 必须走预录音频；独立实例才能做到不掐 beep、不掐"运动已结束"。
    private var hintPlayer: MediaPlayer? = null
    // 整公里播报：12 段预录语音按位拼接（本机 TTS 不可用，不能指望引擎发音）
    private var kmClipPlayer: MediaPlayer? = null
    private var kmClipQueue: List<Int> = emptyList()
    private var kmClipIndex = 0
    private val kmClipHandler = Handler(Looper.getMainLooper())

    /**
     * 播放预录人声提示（自动暂停 / 自动恢复）。
     * 同一句 1.5 秒内不重复播，避免暂停/恢复来回触发时叠音。
     */
    private fun playHintClip(resId: Int) {
        val now = System.currentTimeMillis()
        val isPause = resId == R.raw.pause
        if (isPause) {
            if (now - lastPauseClipAt < HINT_CLIP_MIN_GAP_MS) return
            lastPauseClipAt = now
        } else {
            if (now - lastResumeClipAt < HINT_CLIP_MIN_GAP_MS) return
            lastResumeClipAt = now
        }
        try {
            hintPlayer?.release()
            val mp = MediaPlayer.create(this, resId)
            hintPlayer = mp
            if (mp == null) {
                Log.w("RT_DEBUG", "hint clip create failed: $resId")
                return
            }
            mp.setOnCompletionListener {
                it.release()
                if (hintPlayer === it) hintPlayer = null
                VoiceAudioFocus.release()
            }
            mp.setOnErrorListener { player, _, _ ->
                player.release()
                if (hintPlayer === player) hintPlayer = null
                VoiceAudioFocus.release()
                true
            }
            VoiceAudioFocus.acquire(this)   // 短时 ducking，播完立刻归还
            mp.start()
            Log.d("RT_DEBUG", "hint clip: $resId")
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "hint clip failed: ${e.message}")
            VoiceAudioFocus.release()
        }
    }

    /** 结束/销毁时掐掉提示音，避免和"运动已结束"叠在一起 */
    private fun cancelHintClip() {
        val mp = hintPlayer ?: return
        hintPlayer = null
        try { mp.release() } catch (_: Exception) {}
        VoiceAudioFocus.release()
    }

    // ===== 整公里语音：12 段预录素材按位拼接 =====
    // 素材：km_pre(你已跑步) + km_1..km_9 + km_ten(十) + km_km(公里)。
    // 11 = 十 + 一，21 = 二 + 十 + 一，42 = 四 + 十 + 二；百位暂不支持，超过 99 公里走兜底。

    private fun rawId(name: String): Int = resources.getIdentifier(name, "raw", packageName)

    /** N 公里 → 每段资源 id 序列；缺任意一段或暂不支持的数字返回 null（走兜底） */
    private fun buildKmClipSequence(km: Int): List<Int>? {
        if (km <= 0 || km > 99) return null
        val ids = mutableListOf(rawId("km_pre"))
        val tens = km / 10
        val ones = km % 10
        when {
            tens == 1 -> ids.add(rawId("km_ten"))
            tens > 1 -> {
                ids.add(rawId("km_$tens"))
                ids.add(rawId("km_ten"))
            }
        }
        if (ones > 0) ids.add(rawId("km_$ones"))
        ids.add(rawId("km_km"))
        return if (ids.all { it != 0 }) ids else null
    }

    /** 用同一个 MediaPlayer 依次播放各段，段间留出停顿；返回是否成功开始 */
    private fun playKmClips(km: Int): Boolean {
        val seq = buildKmClipSequence(km) ?: return false
        cancelKmClips()
        kmClipQueue = seq
        kmClipIndex = 0
        val started = playNextKmClip()
        Log.d("RT_DEBUG", "km $km clips=${seq.size} segs, started=$started")
        return started
    }

    private fun playNextKmClip(): Boolean {
        val resId = kmClipQueue.getOrNull(kmClipIndex)
        if (resId == null) {
            kmClipQueue = emptyList()
            return false
        }
        val mp = try {
            MediaPlayer.create(this, resId)
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "km clip create failed: $resId ${e.message}")
            null
        } ?: return false
        kmClipPlayer = mp
        mp.setOnCompletionListener { player ->
            player.release()
            if (kmClipPlayer === player) kmClipPlayer = null
            kmClipIndex++
            if (kmClipIndex < kmClipQueue.size) {
                kmClipHandler.postDelayed({ playNextKmClip() }, KM_CLIP_GAP_MS)
            } else {
                kmClipQueue = emptyList()
                VoiceAudioFocus.release()
            }
        }
        mp.setOnErrorListener { player, _, _ ->
            player.release()
            if (kmClipPlayer === player) kmClipPlayer = null
            kmClipQueue = emptyList()
            VoiceAudioFocus.release()
            true
        }
        if (kmClipIndex == 0) VoiceAudioFocus.acquire(this)   // 整句只取一次焦点，播完归还
        return try {
            mp.start()
            true
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "km clip start failed: ${e.message}")
            VoiceAudioFocus.release()
            false
        }
    }

    private fun cancelKmClips() {
        kmClipHandler.removeCallbacksAndMessages(null)
        kmClipQueue = emptyList()
        kmClipIndex = 0
        val mp = kmClipPlayer ?: return
        kmClipPlayer = null
        try { mp.release() } catch (_: Exception) {}
        VoiceAudioFocus.release()
    }

    /** onDone：播完（或无法播放）时回调，用于"播完运动已结束再停服务" */
    private fun playVoice(resId: Int, onDone: (() -> Unit)? = null) {
        try {
            voicePlayer?.release()
            val mp = MediaPlayer.create(this, resId)
            voicePlayer = mp
            if (mp == null) {
                onDone?.invoke()
                return
            }
            mp.setOnCompletionListener {
                it.release()
                if (voicePlayer === it) voicePlayer = null
                VoiceAudioFocus.release()
                onDone?.invoke()
            }
            mp.setOnErrorListener { player, _, _ ->
                player.release()
                if (voicePlayer === player) voicePlayer = null
                VoiceAudioFocus.release()
                onDone?.invoke()
                true
            }
            // 短时 ducking：播报期间压低其他 App 的音量，播完立刻归还焦点，不抢断音乐
            VoiceAudioFocus.acquire(this)
            mp.start()
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "playVoice failed: ${e.message}")
            VoiceAudioFocus.release()
            onDone?.invoke()
        }
    }

    // 每公里语音播报：系统中文朗读，公里数不固定所以不录音。
    // 引擎按 TTS_ENGINES 顺序选（系统默认优先），并逐个校验中文可用；不可用就换下一个。
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsGen = 0                  // 初始化代次：晚到的旧引擎回调直接丢弃
    private var engineIndex = 0             // 当前引擎在 TTS_ENGINES 里的下标
    private var lastAnnouncedKm = 0         // 已确认播出去的公里数（真正开播后才更新）
    private var kmPending = 0               // 正在播/等结果的公里数，0=空闲
    private var kmStarted = false           // 这一公里的 TTS 是否已真正开播（onStart/onDone）
    private var kmBeeped = false            // 这一公里是否已响过本地提示音（防重复"叮"）
    private var kmRetried = false           // 这一公里是否已换引擎重试过
    private var retryKmAfterInit = 0        // 换引擎就绪后要补播的公里数
    private val ttsHandler = Handler(Looper.getMainLooper())

    private fun initTts(startIndex: Int = 0) {
        try {
            ttsReady = false
            fun tryNext(i: Int) {
                if (i >= TTS_ENGINES.size) {
                    Log.w("RT_DEBUG", "tts: no engine supports zh-CN, fallback to beep")
                    tts = null
                    val rk = retryKmAfterInit
                    retryKmAfterInit = 0
                    if (rk > 0) deliverKmByBeep(rk)   // 全候选都不可用 → 提示音兜底
                    return
                }
                val engine = TTS_ENGINES[i]
                val gen = ++ttsGen
                val listener = TextToSpeech.OnInitListener { status ->
                    if (gen != ttsGen) return@OnInitListener    // 已被更新的一轮初始化取代
                    if (status == TextToSpeech.SUCCESS) {
                        val r = tts?.setLanguage(Locale.CHINA) ?: TextToSpeech.LANG_NOT_SUPPORTED
                        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                            // 引擎在、但没有中文语音数据：换下一个，绝不硬用
                            Log.w("RT_DEBUG", "tts engine=${engine ?: "system-default"} no zh-CN: $r")
                            tts?.shutdown()
                            tts = null
                            tryNext(i + 1)
                            return@OnInitListener
                        }
                        ttsReady = true
                        engineIndex = i
                        // 语音提示类用途：让系统按"导航播报"处理，不占音乐声道
                        tts?.setAudioAttributes(VoiceAudioFocus.attributes)
                        tts?.setOnUtteranceProgressListener(ttsUtteranceListener)
                        Log.d("RT_DEBUG", "tts ready engine=${engine ?: "system-default"} lang=$r")
                        val retry = retryKmAfterInit
                        if (retry > 0) {
                            retryKmAfterInit = 0
                            startKmAnnounce(retry)   // 换引擎后补播刚才失败的那公里
                        }
                    } else {
                        Log.w("RT_DEBUG", "tts engine=${engine ?: "system-default"} failed: $status")
                        tts?.shutdown()
                        tts = null
                        tryNext(i + 1)
                    }
                }
                tts = if (engine != null) TextToSpeech(this, listener, engine) else TextToSpeech(this, listener)
            }
            tryNext(startIndex)
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "initTts failed: ${e.message}")
        }
    }

    /**
     * 按 utteranceId 判断是否真的播出去了。
     * realme 的无障碍引擎表现为：就绪、speak 返回成功，但既不回调 onStart 也不出声。
     */
    private val ttsUtteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId?.startsWith(KM_UTTERANCE_PREFIX) == true) confirmKmSpoken(utteranceId)
        }

        override fun onDone(utteranceId: String?) {
            VoiceAudioFocus.release()
            // 个别引擎不回调 onStart，只在 onDone 里确认
            if (utteranceId?.startsWith(KM_UTTERANCE_PREFIX) == true) confirmKmSpoken(utteranceId)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            VoiceAudioFocus.release()
            // 被别的播报（自动暂停/超速提醒）打断：不换引擎、不重试
            val km = utteranceId?.removePrefix(KM_UTTERANCE_PREFIX)?.toIntOrNull() ?: return
            if (km > 0 && kmPending == km) {
                ttsHandler.removeCallbacksAndMessages(null)
                kmPending = 0
                if (kmStarted) {
                    // 已经开播过才被掐断：算播过，避免暂停/恢复时反复补播
                    if (km > lastAnnouncedKm) lastAnnouncedKm = km
                    Log.d("RT_DEBUG", "km $km interrupted after start")
                } else {
                    // 还没开播就被暂停/恢复话术挤掉：绝不能记成"已播报"，
                    // 否则既没声音也不会走提示音兜底——等下一次定位回调补播。
                    Log.d("RT_DEBUG", "km $km flushed before start, will re-announce")
                }
            }
        }

        override fun onError(utteranceId: String?) {
            VoiceAudioFocus.release()
            if (utteranceId?.startsWith(KM_UTTERANCE_PREFIX) == true) failKmSpoken(utteranceId)
        }
    }

    private fun confirmKmSpoken(utteranceId: String) {
        val km = utteranceId.removePrefix(KM_UTTERANCE_PREFIX).toIntOrNull() ?: return
        ttsHandler.removeCallbacksAndMessages(null)
        if (km > lastAnnouncedKm) lastAnnouncedKm = km     // 真正开播了才标记，失败还能补播
        if (kmPending == km) {
            kmStarted = true
            kmPending = 0
        }
        Log.d("RT_DEBUG", "km $km spoken")
    }

    private fun failKmSpoken(utteranceId: String) {
        val km = utteranceId.removePrefix(KM_UTTERANCE_PREFIX).toIntOrNull() ?: return
        if (kmPending != km) return
        onKmSpeakFailed(km)
    }

    /** 播报失败：先换下一个候选引擎重试一次，仍失败就退到本地提示音 */
    private fun onKmSpeakFailed(km: Int) {
        ttsHandler.removeCallbacksAndMessages(null)
        kmPending = 0
        VoiceAudioFocus.release()
        if (!kmRetried && engineIndex + 1 < TTS_ENGINES.size) {
            kmRetried = true
            retryKmAfterInit = km
            ttsReady = false
            tts?.shutdown()
            tts = null
            Log.w("RT_DEBUG", "km $km speak failed, retry with next engine")
            initTts(engineIndex + 1)
            // 换引擎后如果初始化迟迟不回调（个别 ROM 会一直挂着），
            // 这一公里不能就这么被吞掉：3 秒后仍未开播就退提示音。
            ttsHandler.postDelayed({
                if (retryKmAfterInit == km && kmPending == 0) {
                    retryKmAfterInit = 0
                    Log.w("RT_DEBUG", "km $km engine init timeout, fallback to beep")
                    deliverKmByBeep(km)
                }
            }, 3_000L)
            return
        }
        deliverKmByBeep(km)
    }

    private fun deliverKmByBeep(km: Int) {
        ttsHandler.removeCallbacksAndMessages(null)
        if (km > lastAnnouncedKm) lastAnnouncedKm = km
        kmStarted = true
        kmPending = 0
        if (!kmBeeped && playKmBeep()) kmBeeped = true
        Log.d("RT_DEBUG", "announce km $km by beep")
    }

    /** 整公里"叮"声：独立 MediaPlayer，不和暂停/恢复/结束语音抢同一个实例；成功返回 true */
    private fun playKmBeep(): Boolean {
        try {
            beepPlayer?.release()
            val mp = MediaPlayer.create(this, R.raw.kmbeep)
            beepPlayer = mp
            if (mp == null) {
                Log.w("RT_DEBUG", "km beep create failed")
                return false
            }
            mp.setOnCompletionListener {
                it.release()
                if (beepPlayer === it) beepPlayer = null
                VoiceAudioFocus.release()
            }
            mp.setOnErrorListener { player, _, _ ->
                player.release()
                if (beepPlayer === player) beepPlayer = null
                VoiceAudioFocus.release()
                true
            }
            VoiceAudioFocus.acquire(this)
            mp.start()
            return true
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "km beep failed: ${e.message}")
            VoiceAudioFocus.release()
            return false
        }
    }

    private fun startKmAnnounce(km: Int) {
        kmPending = km
        kmStarted = false
        val accepted = try {
            tts?.speak("你已跑步${km}公里啦", TextToSpeech.QUEUE_FLUSH, null, KM_UTTERANCE_PREFIX + km)
                ?.let { it != TextToSpeech.ERROR } ?: false
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "announce km $km failed: ${e.message}")
            false
        }
        if (!accepted) {
            onKmSpeakFailed(km)
            return
        }
        VoiceAudioFocus.acquire(this)
        // 超时还没开播 → 认为引擎静默失败，走重试/提示音
        ttsHandler.removeCallbacksAndMessages(null)
        ttsHandler.postDelayed({ if (kmPending == km) onKmSpeakFailed(km) }, KM_SPEAK_TIMEOUT_MS)
    }

    /**
     * 跨过整数公里时播报「你已跑步N公里」。
     *
     * 首选 12 段预录语音按位拼接（本机 TTS 引擎全部初始化失败，靠引擎等于没声音）；
     * 素材缺失/数字暂不支持时退到 TTS（引擎可用的话），再退到本地"叮"声，
     * 保证任何情况下至少有一声提示音。
     */
    private fun announceKmIfNeeded() {
        val km = (totalDistance / 1000f).toInt()
        if (km < 1 || km <= lastAnnouncedKm || km == kmPending) return
        if (retryKmAfterInit > 0) return      // 正在换引擎重试这一公里，别插队
        kmRetried = false
        ttsHandler.removeCallbacksAndMessages(null)
        // ① 预录拼接
        if (playKmClips(km)) {
            lastAnnouncedKm = km
            kmPending = 0
            Log.d("RT_DEBUG", "announce km $km by clips")
            return
        }
        // ② 兜底：TTS（不可用则只有叮）
        kmBeeped = playKmBeep()
        if (!ttsReady) {
            deliverKmByBeep(km)
            return
        }
        // 让"叮"先出来，再播语音，避免两段声音糊在一起
        kmPending = km
        kmStarted = false
        ttsHandler.postDelayed({ if (kmPending == km) startKmAnnounce(km) }, 700L)
    }

    /** 当前运动时长：已累计 + 本段进行中的 */
    private fun currentDuration(): Long =
        elapsedMs + if (running && !paused) System.currentTimeMillis() - startTime else 0L

    // 计时器独立于 GPS：每秒发一次 tick，哪怕暂时没定位也能看见时间在走。
    // 没有这个，室内/弱信号时用户会以为 app 死了。
    private val tickHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (paused) {   // 暂停期间不判定，恢复交给定位回调里的距离窗口
                tickHandler.postDelayed(this, 1000L)
                return
            }
            checkInactivity()
            val d = currentDuration()
            liveDuration = d
            liveDistance = totalDistance
            liveElevation = elevationGain
            // 通知也跟着每秒刷新：室内静止没有 GPS 回调时，时长/步数仍要在通知栏走动。
            // refreshNotification 内部按文本去重，内容没变不会真的 notify，不额外耗电。
            refreshNotification(totalDistance, d)
            announceKmIfNeeded()   // 兜底：定位回调稀疏时也要保证跨整数公里能播报
            saveSession()   // 内部节流：30 秒 / 50 点才真正写盘
            tickHandler.postDelayed(this, 1000L)
        }
    }

    /**
     * 静止判定：停住偏保守 —— 最近 15 秒位移 < 8 米（0.53m/s）且窗口内没有步数增量，
     * 才算"站着不动"。走路、慢跑、原地走都一定带步数，慢配速不会被误判成静止。
     * 定位点太少时干脆不判，避免丢星时用两三个点得出"没动"的结论。
     */
    private fun checkInactivity() {
        if (!running || paused) return
        val now = System.currentTimeMillis()
        if (now - resumeAtMs < RESUME_MIN_HOLD_MS) return   // 刚恢复，先给一段宽限
        if (moveSamples.size < MIN_WINDOW_SAMPLES) return
        val (from, newest) = windowSamples(STATIONARY_WINDOW_MS) ?: return
        val stepDelta = newest.steps - from.steps
        if (stepDelta >= MIN_STATIONARY_STEP_DELTA) return   // 正在迈步
        val moved = distanceBetween(from.lat, from.lng, newest.lat, newest.lng)
        if (moved < STATIONARY_DIST_M) {
            Log.d("RT_DEBUG", "stationary: moved=${moved.toInt()}m steps=$stepDelta")
            pauseForInactivity()
        }
    }

    /**
     * 自动暂停期间检测到迈步：用步数恢复，不再依赖 GPS 位移。
     * 室内/高楼/树下卫星漂移固定时，"位移 > 4 米"可能永远不成立——这正是
     * "第一次能恢复、之后再也恢复不了"的根因（第一次是靠暂停前的旧窗口数据碰巧通过的）。
     */
    private fun onStepsWhileAutoPaused(now: Long, steps: Int) {
        if (!running || !paused || !autoPausedByInactivity) return
        resumeSteps += steps
        if (resumeSteps >= RESUME_STEPS_NEEDED && now - pauseStartedAtMs >= PAUSE_MIN_HOLD_MS) {
            Log.d("RT_DEBUG", "resume by steps: $resumeSteps steps")
            resumeTracking(auto = true, backfillMs = RESUME_STEP_BACKFILL_MS)
        }
    }

    private fun pauseForInactivity() {
        if (!running || paused) return
        val now = System.currentTimeMillis()
        elapsedMs += now - startTime
        paused = true
        pauseStartedAtMs = now
        resumeFromPoint = points.lastOrNull()   // 恢复时从它连过来，别丢这一段
        livePaused = true
        liveAutoPaused = true
        autoPausedByInactivity = true
        resumeSteps = 0
        // 清空判定窗口：暂停后的恢复只能看"暂停之后"的采样，
        // 否则会拿暂停前的旧数据误判"已经恢复"（第一次恢复成功就是这么来的）。
        moveSamples.clear()
        liveDuration = elapsedMs
        // 恢复判定改成"距离窗口"，所以 GPS 必须留着；只停 tick 省电
        tickHandler.removeCallbacks(tickRunnable)
        Metronome.stop()
        refreshNotification(totalDistance, elapsedMs, paused = true)
        // 自动暂停：播预录人声"运动已暂停"（本机 TTS 引擎全部初始化失败，不能靠 TTS）
        playHintClip(R.raw.pause)
        Log.d("RT_DEBUG", "auto pause: stationary window")
    }

    /** 最近 windowMs 内的首尾样本；窗口还没攒够时长返回 null */
    private fun windowSamples(windowMs: Long): Pair<MoveSample, MoveSample>? {
        val newest = moveSamples.lastOrNull() ?: return null
        val from = moveSamples.firstOrNull { newest.t - it.t <= windowMs } ?: return null
        if (newest.t - from.t < windowMs - 1_500L) return null   // 允许丢一个采样
        return from to newest
    }

    /** 最近 windowMs 内的首尾位移（米）；窗口还没攒够时长返回 -1 */
    private fun windowDisplacement(windowMs: Long): Float {
        val (from, newest) = windowSamples(windowMs) ?: return -1f
        return distanceBetween(from.lat, from.lng, newest.lat, newest.lng)
    }

    /** 最近 windowMs 内的步数增量；窗口还没攒够返回 0（不否决超速） */
    private fun windowStepDelta(windowMs: Long): Int {
        val (from, newest) = windowSamples(windowMs) ?: return 0
        return (newest.steps - from.steps).coerceAtLeast(0)
    }

    private fun feedMoveWindow(now: Long, lat: Double, lng: Double) {
        moveSamples.addLast(MoveSample(now, lat, lng, stepCount))
        while (moveSamples.size > 2 && now - moveSamples.first().t > STATIONARY_WINDOW_MS) {
            moveSamples.removeFirst()
        }
    }

    private fun speakTts(text: String, utteranceId: String) {
        if (!ttsReady) return
        try {
            val ret = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (ret != null && ret != TextToSpeech.ERROR) VoiceAudioFocus.acquire(this)
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "tts speak failed: ${e.message}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        initTts()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.getStringExtra("action")) {
            ACTION_START -> {
                val restore = intent.getBooleanExtra(EXTRA_RESTORE, false)
                startTracking(if (restore) SessionStore.load(this) else null)
            }
            ACTION_PAUSE -> pauseTracking()
            ACTION_RESUME -> resumeTracking()
            ACTION_STOP -> stopTracking()
        }
        return START_STICKY
    }

    private fun startTracking(session: SessionStore.Session? = null) {
        Log.d("RT_DEBUG", "startTracking() called, running was $running, restore=${session != null}")
        if (running) return
        running = true
        paused = false
        liveRunning = true
        livePaused = false
        liveGpsOk = false
        startTime = System.currentTimeMillis()
        elapsedMs = 0L
        totalDistance = 0f
        elevationGain = 0f
        lastAltitude = null
        points.clear()
        recentLocs.clear()
        anchorLoc = null
        anchorAtMs = 0L
        lastGpsAtMs = 0L
        lastAnnouncedKm = 0
        liveDistance = 0f
        liveDuration = 0L
        liveElevation = 0f
        stepCount = 0
        liveSteps = 0
        lastStepAtMs = 0L
        autoPausedByInactivity = false
        liveAutoPaused = false
        resumeSteps = 0
        moveSamples.clear()
        pauseStartedAtMs = 0L
        resumeAtMs = System.currentTimeMillis()   // 起步后 18 秒内不判静止
        lastPauseClipAt = 0L
        lastResumeClipAt = 0L
        resumeFromPoint = null
        suspectDistance = 0f
        gapCount = 0
        distanceCalib = UserPrefs.getDistanceCalibration(this)   // 全局距离校准系数
        overSpeedStreak = 0
        autoPausedBySpeed = false

        if (session != null) {
            // 恢复未结束的会话：把上次落盘的轨迹/里程/时长接回来，从当前时刻继续
            paused = session.paused
            livePaused = session.paused
            elapsedMs = session.durationMs
            totalDistance = session.distance
            elevationGain = session.elevationGain
            stepCount = session.steps
            suspectDistance = session.suspectDistance
            gapCount = session.gapCount
            points.clear()
            points.addAll(session.points)
            lastAltitude = session.points.lastOrNull()?.altitude
            resumeFromPoint = points.lastOrNull()
            liveDistance = totalDistance
            liveDuration = elapsedMs
            liveElevation = elevationGain
            liveSteps = stepCount
            lastAnnouncedKm = (totalDistance / 1000f).toInt()   // 已报过的公里不再重复报
            pauseStartedAtMs = if (paused) System.currentTimeMillis() else 0L
            Log.d("RT_DEBUG", "session restored: ${points.size} pts, ${totalDistance.toInt()}m")
        }
        lastSessionSaveAt = System.currentTimeMillis()
        lastSessionSavedPointCount = points.size
        if (session == null) SessionStore.clear(this)   // 全新开始：丢掉残留的未完成会话

        // 前台服务必须带位置类型（targetSdk 35），否则 Android 14+ 可能拒绝启动。
        val notification = buildNotification(totalDistance, currentDuration(), paused)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(1, notification)
        }
        // 熄屏后系统可能冻结定位，持有部分唤醒锁保证采样连续（结束/销毁必释放）
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RunTrack::TrackingWakeLock")
            wakeLock?.acquire(6 * 60 * 60 * 1000L)
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "wake lock acquire failed: ${e.message}")
        }
        lastNotificationKey = ""   // 新会话重置去重键，保证首秒就刷新一次通知
        tickHandler.removeCallbacks(tickRunnable)
        if (paused) {
            // 恢复出来就是暂停态：不启动 GPS/计步/计时，等用户点继续
            refreshNotification(totalDistance, elapsedMs, paused = true)
            return
        }
        tickHandler.post(tickRunnable)
        // 开始语音只由界面倒计时最后一条"运动开始啦"负责，服务里不再重复播一条

        try {
            // GPS + 网络定位双管齐下：GPS 准，网络快，室内也有数据
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, PROVIDER_MIN_DISTANCE_M, this, Looper.getMainLooper()
            )
            locationManager?.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER, GPS_INTERVAL_MS, PROVIDER_MIN_DISTANCE_M, this, Looper.getMainLooper()
            )
        } catch (e: SecurityException) {
            // 权限没给全，界面层会提示；这里不崩
        }
        registerStepSensor()
        if (UserPrefs.getMetronomeEnabled(this)) {
            Metronome.start(this, UserPrefs.getMetronomeBpm(this))
        }
    }

    /** 暂停：结存本段时长、停 GPS 和 tick，但保留轨迹点和累计距离 */
    private fun pauseTracking(auto: Boolean = false) {
        if (!running || paused) return
        elapsedMs += System.currentTimeMillis() - startTime
        paused = true
        pauseStartedAtMs = System.currentTimeMillis()
        resumeFromPoint = points.lastOrNull()   // 恢复时把这段位移补记回来
        livePaused = true
        liveDuration = elapsedMs
        autoPausedByInactivity = false
        liveAutoPaused = false
        tickHandler.removeCallbacks(tickRunnable)
        locationManager?.removeUpdates(this)
        unregisterStepSensor()   // 手动暂停/超速暂停：传感器也停，彻底省电
        Metronome.stop()
        refreshNotification(totalDistance, elapsedMs, paused = true)
        // 手动暂停播本地"运动已暂停"；自动暂停交给 TTS 播专门话术，避免两段语音叠在一起
        if (!auto) playVoice(R.raw.pause)
        saveSession(force = true)
    }

    /** 恢复：重置段起点、重启 GPS 和 tick，时长从暂停处接着走 */
    private fun resumeTracking(auto: Boolean = false, backfillMs: Long = 0L) {
        if (!running || !paused) return
        paused = false
        livePaused = false
        overSpeedStreak = 0
        autoPausedBySpeed = false
        autoPausedByInactivity = false
        liveAutoPaused = false
        // 暂停期间用来判恢复的步数是真实迈出去的，恢复后并回总步数，不要白丢
        if (resumeSteps > 0) {
            stepCount += resumeSteps
            liveSteps = stepCount
        }
        resumeSteps = 0
        // 恢复后第一个定位走"补记暂停位移"分支（见 onLocationChanged），不再直接丢掉这一段
        recentLocs.clear()
        moveSamples.clear()          // 判定窗口重新攒，别拿暂停前的样本判静止
        anchorLoc = null
        anchorAtMs = 0L
        resumeAtMs = System.currentTimeMillis()   // 恢复后 15 秒内不再判静止
        // 起步到"确认恢复"这几秒是真实运动时间：往回补进本段计时；
        // 暂停期间静止的时间仍然不算（elapsedMs 不动）。
        startTime = System.currentTimeMillis() - backfillMs.coerceIn(0L, RESUME_BACKFILL_MAX_MS)
        Log.d("RT_DEBUG", "resume: auto=$auto backfill=${backfillMs}ms")
        tickHandler.removeCallbacks(tickRunnable)
        tickHandler.post(tickRunnable)
        try {
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, PROVIDER_MIN_DISTANCE_M, this, Looper.getMainLooper()
            )
            locationManager?.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER, GPS_INTERVAL_MS, PROVIDER_MIN_DISTANCE_M, this, Looper.getMainLooper()
            )
        } catch (e: SecurityException) {
            // 权限被撤的情况，交给界面提示
        }
        // 自动暂停时传感器一直没退订，这里别再 unregister→register：
        // 真我上刚退订就重新注册偶尔会订阅失败，之后再也收不到步数（恢复就彻底失灵）。
        // 只有手动/超速暂停（传感器已停）才需要重新注册。
        if (!stepSensorRegistered) registerStepSensor()
        refreshNotification(totalDistance, elapsedMs)
        if (auto) {
            // 自动恢复：播预录人声"运动已恢复"（TTS 在本机不可用）
            playHintClip(R.raw.restore)
        } else {
            playVoice(R.raw.restore)   // 手动恢复：用户自己点的，立刻给反馈
        }
        saveSession(force = true)
        if (UserPrefs.getMetronomeEnabled(this)) {
            Metronome.start(this, UserPrefs.getMetronomeBpm(this))
        }
    }

    /**
     * 未完成会话增量落盘：每 30 秒或每 50 个轨迹点写一次。
     * 国产 ROM 后台清理很激进，进程被杀时最多只丢最近 30 秒/50 点，
     * 下次启动可以恢复继续记录，或把已跑部分保存成一条记录。
     */
    private fun saveSession(force: Boolean = false) {
        if (!running) return
        val now = System.currentTimeMillis()
        if (!force &&
            now - lastSessionSaveAt < SESSION_SAVE_INTERVAL_MS &&
            points.size - lastSessionSavedPointCount < SESSION_SAVE_POINT_STEP
        ) return
        lastSessionSaveAt = now
        lastSessionSavedPointCount = points.size
        SessionStore.save(
            this,
            SessionStore.Session(
                durationMs = currentDuration(),
                distance = totalDistance,
                elevationGain = elevationGain,
                steps = stepCount,
                suspectDistance = suspectDistance,
                gapCount = gapCount,
                paused = paused,
                savedAt = now,
                points = points.toList()
            )
        )
    }

    /**
     * 超速自动暂停：播报用户指定话术，并让通知标题标明原因。
     * TTS 不可用时降级为本地"运动已暂停"语音 + 通知，保证"为什么停了"一定看得见。
     */
    private fun autoPauseForSpeed() {
        Log.d("RT_DEBUG", "auto pause: speed over 20km/h, streak=$overSpeedStreak")
        autoPausedBySpeed = true
        pauseTracking(auto = true)   // 内部会刷新通知为"轨迹已暂停"
        overSpeedStreak = 0
        val text = "当前移动速度过快，已自动暂停记录"
        if (ttsReady) {
            val ret = try {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "speed_limit")
            } catch (e: Exception) {
                Log.w("RT_DEBUG", "speed limit tts failed: ${e.message}")
                null
            }
            if (ret != null && ret != TextToSpeech.ERROR) {
                VoiceAudioFocus.acquire(this)
                Log.d("RT_DEBUG", "speed limit spoken by tts")
                return
            }
        }
        playVoice(R.raw.pause)   // TTS 不可用时至少有个语音反馈
        postSpeedNotice(text)
    }

    /** TTS 不可用时的兜底：通知展示超速暂停原因 */
    private fun postSpeedNotice(text: String) {
        try {
            val channelId = "runtrack_speed"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    channelId, "速度保护", NotificationManager.IMPORTANCE_LOW
                ).apply { description = "移动速度过快时自动暂停记录" }
                notificationManager.createNotificationChannel(ch)
            }
            notificationManager.notify(2003, NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("已自动暂停记录")
                .setContentText(text)
                .setAutoCancel(true)
                .build())
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "speed notice failed: ${e.message}")
        }
    }

    private fun stopTracking() {
        if (!running) return
        val finalDuration = currentDuration()
        if (paused) elapsedMs = finalDuration
        running = false
        paused = false
        liveRunning = false
        livePaused = false
        liveAutoPaused = false
        autoPausedByInactivity = false
        releaseWakeLock()
        Metronome.stop()
        tickHandler.removeCallbacks(tickRunnable)
        locationManager?.removeUpdates(this)
        unregisterStepSensor()
        liveSteps = stepCount

        val record = TrackRecord(
            type = "跑步",
            startTime = startTime - elapsedMs,   // 还原成真实起跑时刻（扣掉暂停时段）
            endTime = System.currentTimeMillis(),
            distance = totalDistance,
            duration = finalDuration,
            elevationGain = elevationGain,
            steps = stepCount,
            suspectDistance = suspectDistance,   // 可疑段位移（未计入里程），供事后校验
            gapCount = gapCount,                 // 断点次数（未计入里程）
            points = points.toList()
        )
        Log.d("RT_DEBUG", "saved record steps=$stepCount distance=${totalDistance.toInt()}m")
        // 静态字段通知界面：不依赖系统广播（realme 上广播投递不可靠）。
        if (record.points.isNotEmpty()) {
            TrackStore.save(this, record)
            lastDoneId = record.id
            // PB 判定：四档独立比对，结果（话术）同步落 pending。
            // 判完先记着、不在这里播——本服务马上要播"运动已结束"并 stopSelf，
            // 播报交给界面层延时安排，用 PbAnnouncer 自己的 TTS，不受本服务关闭影响。
            PbAnnouncer.init(this)
            try { PbAnnouncer.decide(this, record) } catch (e: Exception) {
                Log.w("RT_DEBUG", "pb decide failed: ${e.message}")
            }
        } else {
            lastDoneId = -1L
        }
        doneVersion += 1
        // 结束时把实时字段清空：计时页回去显示 0，不会残留上一次的时长/距离/爬升/步数
        liveDistance = 0f
        liveDuration = 0L
        liveElevation = 0f
        liveSteps = 0
        liveGpsOk = false
        SessionStore.clear(this)   // 正常结束：未完成会话快照作废
        // 先播"运动已结束"，播完再停服务；否则 stopSelf 会让 onDestroy 释放播放器、语音被掐断。
        // 界面状态已通过 doneVersion 更新，不依赖服务存活。
        cancelHintClip()   // 停止时掐掉暂停/恢复提示音，不和"运动已结束"叠音
        cancelKmClips()    // 正在播的公里播报也让位
        playVoice(R.raw.stop) {
            Log.d("RT_DEBUG", "stop voice done, stopping service")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * 定位能不能用：山上网络定位会跳到几公里外，必须先挡掉。
     * GPS 新鲜时一律不采网络点，避免两种 provider 交替把轨迹拉成折线。
     */
    private fun usableLocation(loc: Location): Boolean {
        val acc = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
        val now = System.currentTimeMillis()
        return when (loc.provider) {
            LocationManager.GPS_PROVIDER -> {
                if (acc <= MAX_GPS_ACCURACY_M) {
                    lastGpsAtMs = now
                    true
                } else {
                    Log.d("RT_DEBUG", "drop gps point: accuracy=${acc.toInt()}m")
                    false
                }
            }
            LocationManager.NETWORK_PROVIDER ->
                now - lastGpsAtMs >= GPS_FRESH_MS && acc <= MAX_NETWORK_ACCURACY_M
            else -> acc <= MAX_NETWORK_ACCURACY_M
        }
    }

    /** 5 个定位取中值：原地抖动被压平，真实移动仍然跟得上 */
    private fun medianOf(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    private fun medianLocation(now: Long): Location = Location("smoothed").apply {
        latitude = medianOf(recentLocs.map { it.latitude })
        longitude = medianOf(recentLocs.map { it.longitude })
        time = now
    }

    private fun medianAltitude(): Double = medianOf(
        recentLocs.filter { it.hasAltitude() }.map { it.altitude }
    )

    /** 每次定位回调 */
    override fun onLocationChanged(location: Location) {
        if (!running) return
        if (!usableLocation(location)) return
        if (!liveGpsOk) liveGpsOk = true

        val now = System.currentTimeMillis()
        lastLocAccuracy = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE
        recentLocs.addLast(location)
        while (recentLocs.size > MEDIAN_WINDOW) recentLocs.removeFirst()

        val smooth = medianLocation(now)
        feedMoveWindow(now, smooth.latitude, smooth.longitude)

        // 自动暂停期间：恢复判定偏灵敏，4 秒位移 ≥4 米就确认；
        // 并把"起步 → 确认恢复"这几秒补回计时（暂停中静止的时间仍不算）。
        if (paused) {
            if (autoPausedByInactivity && now - pauseStartedAtMs >= PAUSE_MIN_HOLD_MS) {
                val moved = windowDisplacement(RESUME_WINDOW_MS)
                if (moved >= RESUME_DIST_M) {
                    val backfill = windowSamples(RESUME_WINDOW_MS)?.let { now - it.first.t } ?: 0L
                    resumeTracking(auto = true, backfillMs = backfill)
                }
            }
            return
        }

        val alt = medianAltitude()
        val altOk = altitudeTrustworthy(location)

        val anchor = anchorLoc
        if (anchor == null) {
            val from = resumeFromPoint
            resumeFromPoint = null
            if (from != null) {
                // 恢复后的第一个定位：把"暂停前最后一个点 → 现在"这段位移补记回来
                countResumeGap(from, smooth.latitude, smooth.longitude, alt, altOk, now)
            } else {
                points.add(TrackPoint(smooth.latitude, smooth.longitude, alt, now))
            }
            anchorLoc = smooth
            anchorAtMs = now
            if (altOk) lastAltitude = alt
            finishLocationTick(now)
            return
        }

        val moved = distanceBetween(anchor, smooth)
        val dt = now - anchorAtMs

        // 超速连续 3 次才自动暂停，用中值点算，单点跳变不会误伤正常跑步。
        // 但室内 GPS 漂移会让中值点虚跳、算出 20km/h 的假速度，所以加两道否决：
        //  ① 窗口内步数在涨 → 人在走/跑，绝不是坐车；
        //  ② 定位精度差于 30 米 → 这个点本身不可信，不拿它判超速。
        // 窗口没攒够（步数增量 0）时仍按老逻辑判，避免刚起步就绕过超速保护。
        if (dt in SPEED_SAMPLE_MIN_DT_MS..SPEED_SAMPLE_MAX_DT_MS && moved >= MIN_MOVE_M) {
            val speedMps = moved / (dt / 1000f)
            val stepDelta = windowStepDelta(OVER_SPEED_STEP_WINDOW_MS)
            val vetoBySteps = stepDelta >= OVER_SPEED_STEP_DELTA
            val vetoByAccuracy = lastLocAccuracy > OVER_SPEED_MAX_ACCURACY_M
            if (speedMps > SPEED_LIMIT_MPS && !vetoBySteps && !vetoByAccuracy) {
                overSpeedStreak++
            } else {
                overSpeedStreak = 0
                if (speedMps > SPEED_LIMIT_MPS) {
                    Log.d(
                        "RT_DEBUG",
                        "over-speed veto: steps=$stepDelta acc=${lastLocAccuracy.toInt()}m"
                    )
                }
            }
            if (overSpeedStreak >= OVER_SPEED_STREAK) {
                autoPauseForSpeed()
                return   // 非局部返回：暂停后不再广播 tick、不再把通知刷回"记录中"
            }
        }

        // 断点：跳点 / 单段间隔超过 10 秒 → 只挪基准、不累加、不画假直线，但要留痕
        if (moved > JUMP_DISTANCE_M || dt > MAX_ACCUM_DT_MS) {
            gapCount++
            Log.d("RT_DEBUG", "gap: moved=${moved.toInt()}m dt=$dt")
            anchorLoc = smooth
            anchorAtMs = now
            overSpeedStreak = 0
            finishLocationTick(now)
            return
        }

        if (moved >= MIN_MOVE_M) {
            val speed = if (dt > 0L) moved / (dt / 1000f) else Float.MAX_VALUE
            if (speed <= MAX_WALK_SPEED_MPS) {
                // 正常段：计入里程。步数不再参与判定，误计步也不会把漂移闸门一直打开
                totalDistance += moved * distanceCalib
                points.add(TrackPoint(smooth.latitude, smooth.longitude, alt, now))
                // 累计爬升：只有高度可信、且单次变化 3~50 米才计入
                if (altOk) {
                    lastAltitude?.let { prev ->
                        val diff = alt - prev
                        if (diff >= MIN_ELEVATION_STEP_M && diff <= MAX_ELEVATION_STEP_M) {
                            elevationGain += diff.toFloat()
                        }
                    }
                    lastAltitude = alt
                }
            } else {
                // 4m/s ~ 上限：点保留并标成可疑段（不计里程），留给事后校验当证据
                suspectDistance += moved
                points.add(
                    TrackPoint(smooth.latitude, smooth.longitude, alt, now, TrackPoint.FLAG_SUSPECT)
                )
                Log.d("RT_DEBUG", "suspect: moved=${moved.toInt()}m speed=${speed.toInt()}m/s")
            }
            anchorLoc = smooth
            anchorAtMs = now
            if (speed <= SPEED_LIMIT_MPS) overSpeedStreak = 0
        }

        finishLocationTick(now)
    }

    /** 恢复后补记"暂停前最后一个点 → 现在"这段位移；不合理就只当断点留痕 */
    private fun countResumeGap(
        from: TrackPoint, lat: Double, lng: Double, alt: Double, altOk: Boolean, now: Long
    ) {
        val gapM = distanceBetween(from.lat, from.lng, lat, lng)
        val gapDt = now - from.time
        val plausible = gapM >= MIN_MOVE_M && gapM <= RESUME_GAP_MAX_M &&
            gapDt <= RESUME_GAP_MAX_MS &&
            gapM / (gapDt.coerceAtLeast(1L) / 1000f) <= MAX_WALK_SPEED_MPS
        if (plausible) {
            totalDistance += gapM * distanceCalib
            points.add(TrackPoint(lat, lng, alt, now))
            if (altOk) lastAltitude = alt
            Log.d("RT_DEBUG", "resume gap counted: ${gapM.toInt()}m / ${gapDt}ms")
        } else if (gapM > JUMP_DISTANCE_M) {
            gapCount++
        }
    }

    private fun finishLocationTick(now: Long) {
        announceKmIfNeeded()
        // 实时数值先写内存（界面 250ms 轮询直读）；通知统一交给每秒 tick 刷新，
        // 避免一次定位又构建一次通知（原先每秒会构建两次）。
        liveDuration = currentDuration()
        liveDistance = totalDistance
        liveElevation = elevationGain
    }

    private val notificationManager: NotificationManager
        get() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    // 通知去重：每秒 tick 都会调刷新，文本没变就不 notify，避免无谓刷新耗电。
    // key 带上暂停态，保证「记录中/已暂停」标题切换时一定会刷新。
    private var lastNotificationKey = ""

    private fun refreshNotification(distance: Float, duration: Long, paused: Boolean = false) {
        val sec = duration / 1000
        val text = String.format(
            "%.2f 公里 · %02d:%02d · %d 步", distance / 1000f, sec / 60, sec % 60, stepCount
        )
        val key = (if (paused) (if (autoPausedByInactivity) "A|" else "P|") else "R|") + text
        if (key == lastNotificationKey) return
        lastNotificationKey = key
        notificationManager.notify(1, buildNotification(distance, duration, paused))
    }

    private fun distanceBetween(a: Location, b: Location): Float {
        val results = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, results)
        return results[0]
    }

    private fun distanceBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, results)
        return results[0]
    }

    /** 高度数据是否可信：必须有高度，且 Android 8+ 上垂直精度不能太差 */
    private fun altitudeTrustworthy(loc: Location): Boolean {
        if (!loc.hasAltitude()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && loc.hasVerticalAccuracy()) {
            loc.verticalAccuracyMeters <= MAX_VERTICAL_ACCURACY_M
        } else {
            true
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "运动记录", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "后台记录运动轨迹时显示" }
            notificationManager.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(distance: Float, duration: Long, paused: Boolean = false): Notification {
        val intent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sec = duration / 1000
        val text = String.format("%.2f 公里 · %02d:%02d · %d 步", distance / 1000f, sec / 60, sec % 60, stepCount)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(when {
                paused && autoPausedBySpeed -> "轨迹已暂停 · 速度过快"
                paused && autoPausedByInactivity -> "轨迹已暂停 · 静止"
                paused -> "轨迹已暂停"
                else -> "轨迹记录中"
            })
            .setContentText(text)
            .setContentIntent(intent)
            .setOngoing(true)

        // 锁屏通知上直接控制，不用解锁进 App；界面锁定时隐藏按钮防口袋误触
        if (!liveLocked) {
            val toggleIntent = Intent(this, TrackingService::class.java).apply {
                putExtra("action", if (paused) ACTION_RESUME else ACTION_PAUSE)
            }
            val togglePi = PendingIntent.getService(
                this, 2, toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_launcher, if (paused) "继续" else "暂停", togglePi)

            val stopIntent = Intent(this, TrackingService::class.java).apply {
                putExtra("action", ACTION_STOP)
            }
            val stopPi = PendingIntent.getService(
                this, 3, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_launcher, "结束", stopPi)
        }
        return builder.build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        locationManager?.removeUpdates(this)
        unregisterStepSensor()
        releaseWakeLock()
        voicePlayer?.release()
        voicePlayer = null
        beepPlayer?.release()
        beepPlayer = null
        cancelHintClip()
        cancelKmClips()
        ttsHandler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        tts = null
        ttsReady = false
        VoiceAudioFocus.releaseAll()
        Metronome.release()
        super.onDestroy()
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
}

/**
 * 语音播报的音频焦点：只申请「短暂 + 允许压低」的焦点，
 * 让正在放歌的 App 自动 duck（降低音量）而不是被抢断；播完/超时立刻归还。
 * 与 Stadia 的 VoiceCoach 一致：AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK + 导航播报类 AudioAttributes。
 */
internal object VoiceAudioFocus {
    private const val SAFETY_RELEASE_MS = 20_000L   // 兜底：没收到播完回调也要归还焦点

    /** 语音提示用途（导航播报），与音乐不争声道优先级 */
    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val handler = Handler(Looper.getMainLooper())
    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null
    private var depth = 0
    private val safety = Runnable { releaseAll() }

    fun acquire(context: Context) {
        val mgr = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        manager = mgr
        depth++
        handler.removeCallbacks(safety)
        handler.postDelayed(safety, SAFETY_RELEASE_MS)
        if (depth > 1) return
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(false)   // 只压低音量，不要让音乐暂停
                .build()
            request = req
            mgr.requestAudioFocus(req)
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "requestAudioFocus failed: ${e.message}")
        }
    }

    fun release() {
        depth--
        if (depth > 0) return
        releaseAll()
    }

    fun releaseAll() {
        depth = 0
        handler.removeCallbacks(safety)
        val mgr = manager ?: return
        try {
            request?.let { mgr.abandonAudioFocusRequest(it) }
        } catch (e: Exception) {
            Log.w("RT_DEBUG", "abandonAudioFocus failed: ${e.message}")
        }
        request = null
    }
}
