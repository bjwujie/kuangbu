package com.wujie.runtrack

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * PB（个人最佳）播报器。
 *
 * 硬规则（见 PB语音播报TTS提示词与停顿写法.md）：
 *  - PB 初值 = 未设置（SharedPreferences 里 key 不存在），绝不用 0；
 *  - 四档独立、不跨档位混用；
 *  - 首次完成只建基准、播新手基准版，绝不播"刷新"；
 *  - 仅当严格快于历史最佳才播刷新话术；
 *  - 多档位同时命中只播最大档位。
 *
 * TTS 用 applicationContext 建独立单例，不随 Service/Activity 销毁而 shutdown——
 * 服务的 TTS 在 stopSelf 时会关掉，PB 播报必须自己持有一份。
 */
object PbAnnouncer {

    private const val TAG = "PB_DEBUG"

    /** 档位：按距离由短到长声明，多档命中时取声明顺序最后者（距离最长） */
    enum class Bucket(
        val key: String, val label: String,
        val standardM: Float, val tolM: Float
    ) {
        K5("5k", "5 公里", 5000f, 50f),                 // 1%
        K10("10k", "10 公里", 10000f, 100f),            // 1%
        HALF("half", "半程马拉松", 21097.5f, 211f),      // 1%
        FULL("full", "全程马拉松", 42195f, 422f);        // 1%

        /** 成就文案：距离到 99% 标准距离但没跑满，只记成就、不进 PB */
        val nearLabel: String get() = "接近 $label"
    }

    private enum class Kind { BASE, REFRESH }

    private data class Hit(val bucket: Bucket, val kind: Kind, val text: String)

    // ===== TTS（独立单例，applicationContext）=====
    private const val SPEAK_TIMEOUT_MS = 15_000L    // 超过这个时间没播完就强制复位，防永久卡死

    private var appCtx: Context? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeaking = false
    private var pendingRecordId = 0L                // 正在播的这句 PB 属于哪条记录
    private val decidedIds = mutableSetOf<Long>()   // 进程内幂等：每条记录只判定一次
    private val mainHandler = Handler(Looper.getMainLooper())
    private val speakTimeout = Runnable {
        if (isSpeaking) {
            Log.w(TAG, "speak timeout, force reset")
            finishSpeaking(success = false)
        }
    }

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
        if (tts != null) return
        try {
            // 与服务里一致：系统默认引擎优先；没有中文语音数据的引擎直接跳过，不硬用
            val engines = arrayOf<String?>(null, "com.yuemeng.speechsuite")
            fun tryNext(i: Int) {
                if (i >= engines.size) {
                    Log.w(TAG, "tts: no engine supports zh-CN")
                    ttsReady = false
                    return
                }
                val engine = engines[i]
                val listener = TextToSpeech.OnInitListener { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        val r = tts?.setLanguage(Locale.CHINA) ?: TextToSpeech.LANG_NOT_SUPPORTED
                        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                            Log.w(TAG, "tts engine=${engine ?: "system-default"} no zh-CN: $r")
                            tts?.shutdown()
                            tts = null
                            tryNext(i + 1)
                            return@OnInitListener
                        }
                        ttsReady = true
                        tts?.setSpeechRate(0.88f)   // 语速偏舒缓
                        tts?.setAudioAttributes(VoiceAudioFocus.attributes)   // 语音提示类用途
                        setProgressListener()
                        Log.d(TAG, "tts ready engine=${engine ?: "system-default"} lang=$r")
                    } else {
                        Log.w(TAG, "tts engine=${engine ?: "system-default"} failed: $status")
                        tts?.shutdown()
                        tts = null
                        tryNext(i + 1)
                    }
                }
                tts = if (engine != null) {
                    TextToSpeech(appCtx, listener, engine)
                } else {
                    TextToSpeech(appCtx, listener)
                }
            }
            tryNext(0)
        } catch (e: Exception) {
            Log.w(TAG, "init failed: ${e.message}")
        }
    }

    /** 毫秒 → 口语化时长："18 秒" / "2 分 12 秒" / "1 小时 31 分 40 秒"（都不补零） */
    fun formatSpoken(ms: Long): String {
        val sec = maxOf(1L, (ms + 500L) / 1000L)
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return when {
            h > 0 -> buildString {
                append(h).append(" 小时")
                if (m > 0) append(" ").append(m).append(" 分")
                if (s > 0) append(" ").append(s).append(" 秒")
            }
            m > 0 -> if (s > 0) "$m 分 $s 秒" else "$m 分"
            else -> "$s 秒"
        }
    }

    // ===== 话术模板（三组各 4 条，${} 为占位）=====
    private fun refreshTexts(b: Bucket, gain: String, best: String) = listOf(
        "恭喜，你刷新了个人 PB。\n比之前快了…… $gain。\n继续加油！",
        "太棒了，新纪录诞生。\n本次 PB 提升…… 整整 $gain。\n状态非常好。",
        "你已经打破自己之前的最好成绩。\n新的 PB 是…… $best。\n每一步都算数。",
        "这一次的你，比过去更快。\n${b.label}纪录…… 定格在 $best。\n为你骄傲。"
    )

    private fun rhythmTexts(b: Bucket, gain: String, best: String) = listOf(
        "注意，你刚刚刷新 PB 了！\n提升幅度…… $gain。\n这就是你的实力。",
        "最后一公里冲得很漂亮。\n新 PB…… $best。\n太厉害了。",
        "又一次超越自己。\nPB 快了…… $gain。\n下一场，继续往前。",
        "配速稳住了，纪录也就破了。\n${b.label}新高…… $best。\n继续冲。"
    )

    private fun baseTexts(b: Bucket, time: String) = listOf(
        "恭喜完成本次跑步。\n这是你 ${b.label} 的第一条正式记录。\n以后每一次，都有机会超越它。",
        "完成打卡。\n今天的成绩，已经成为你的起点。\n下次再见，就是 PB。",
        "你跑完了。\n现在你有了第一个参考成绩。\n下一次，我们一起更快。",
        "第一趟，总是最值得记住的。\n${b.label}基准…… $time。\n它从这里开始。"
    )

    /**
     * 判定并落 pending（同步在 Service 保存记录后调用）。
     *
     * 成绩口径（与旧版最大的差别）：
     *  - 只有轨迹里真正跑满标准距离才成立，用时按"标准距离"插值取，不足距离绝不外推；
     *  - 四档各自独立判定（一次 12km 可以同时刷新 5K 与 10K），互不混用；
     *  - 达到标准距离 99%（±1~2%）但没跑满时，只记一条"接近 xx"成就，不进 PB；
     *  - 话术只取命中档位中距离最长者（策略写死 MAX_BUCKET）。
     * announce=false 用于历史/GPX 导入补算，只写 PB 不安排播报。
     * 返回是否命中（含基准或刷新），供界面决定是否需要安排播报。
     */
    fun decide(context: Context, record: TrackRecord, announce: Boolean = true): Boolean {
        if (record.id in decidedIds) return false   // 幂等：同一条记录只判一次
        decidedIds.add(record.id)

        // 防误判闸门：疑似乘车/驾车的轨迹不写 PB，避免把"车速"立成基准，
        // 害得以后真实跑步永远破不了。记录已被 TrackStore 保存，历史里照常可见，
        // 只是不参与 PB 比对。
        val verdict = RunIntegrityGuard.check(record)
        if (!verdict.credible) {
            Log.d(TAG, "integrity rejected: ${verdict.reason}")
            if (announce) postIntegrityNotice(context, verdict.reason)
            return false
        }

        if (record.duration <= 0L) return false

        // Best Efforts：滑窗取标准距离的最佳用时（已按距离插值）
        val efforts = try {
            TrackAnalysis.bestEfforts(record.points)
        } catch (e: Exception) {
            Log.w(TAG, "best efforts failed: ${e.message}")
            emptyMap()
        }
        if (efforts.isEmpty()) {
            Log.d(TAG, "no standard distance reached (${record.distance.toInt()}m), silent")
            return false
        }

        var hit: Hit? = null   // 命中里距离最长者（Bucket 按距离升序声明，后写覆盖前写）
        for (b in Bucket.values()) {
            val effortMs = efforts[b.standardM]
            if (effortMs == null || effortMs <= 0L) {
                // 没跑满这一档：只在达到 99% 标准距离时解锁"接近"成就，不进 PB
                if (record.distance >= b.standardM - b.tolM) grantNearAchievement(context, b)
                continue
            }
            val prev = UserPrefs.getPb(context, b.key)
            when {
                prev == null -> {
                    // 首次完成：只建基准，播新手基准版，绝不播"刷新"
                    UserPrefs.setPb(context, b.key, effortMs)
                    val text = baseTexts(b, formatSpoken(effortMs)).random()
                    hit = Hit(b, Kind.BASE, text)
                    Log.d(TAG, "baseline ${b.key} ${formatSpoken(effortMs)}")
                }
                effortMs < prev -> {
                    // 严格快于才刷新（等于不算）
                    UserPrefs.setPb(context, b.key, effortMs)
                    val gain = formatSpoken(prev - effortMs)
                    val best = formatSpoken(effortMs)
                    val pool = refreshTexts(b, gain, best) + rhythmTexts(b, gain, best)
                    hit = Hit(b, Kind.REFRESH, pool.random())
                    Log.d(TAG, "refresh ${b.key} gain=$gain best=$best")
                }
                else -> Log.d(TAG, "silent ${b.key} (not faster)")
            }
        }

        if (hit == null) return false
        if (announce) {
            // pending："recordId|档位key|类型|话术"——话术已渲染好，下次启动直接播
            UserPrefs.setPbPending(context, "${record.id}|${hit.bucket.key}|${hit.kind.name}|${hit.text}")
            Log.d(TAG, "pending set: ${hit.bucket.key} ${hit.kind} (max bucket)")
        }
        return true
    }

    /** 接近标准距离（99%）的成就：只记录、不进 PB */
    private fun grantNearAchievement(context: Context, b: Bucket) {
        val label = b.nearLabel
        if (UserPrefs.addAchievement(context, label)) Log.d(TAG, "achievement unlocked: $label")
    }

    /** 导入历史后补算 PB（不播报）：按时间正序逐条判定 */
    fun recomputeFromRecords(context: Context, records: List<TrackRecord>) {
        records.sortedBy { it.endTime }.forEach { r ->
            try {
                decide(context, r, announce = false)
            } catch (e: Exception) {
                Log.w(TAG, "recompute failed: ${e.message}")
            }
        }
    }

    /**
     * PB 规则升级：旧版用"整段时长"当 PB，4.98km 也能立成 5K 基准，成绩偏快且不可信。
     * 首次进入新版本时清空四档，按新规则（跑满标准距离 + 插值）用本地历史重算一次。
     */
    fun migratePbRuleIfNeeded(context: Context) {
        if (UserPrefs.isPbRuleV2(context)) return
        try {
            val all = TrackStore.loadAll(context)
            for (b in Bucket.values()) UserPrefs.clearPb(context, b.key)
            recomputeFromRecords(context, all)
            UserPrefs.setPbRuleV2(context)
            Log.d(TAG, "pb rule v2 migrated from ${all.size} records")
        } catch (e: Exception) {
            Log.w(TAG, "pb rule migration failed: ${e.message}")
        }
    }

    /** 安排一次播报（延时，给"运动已结束"本地语音让路）；带幂等防重入 */
    fun scheduleFlush(delayMs: Long = 0L) {
        mainHandler.postDelayed({
            val ctx = appCtx
            if (ctx == null) return@postDelayed
            if (UserPrefs.getPbPending(ctx) == null || isSpeaking) return@postDelayed
            init(ctx)
            val raw = UserPrefs.getPbPending(ctx) ?: return@postDelayed
            val parts = raw.split("|", limit = 4)
            if (parts.size < 4) {
                UserPrefs.clearPbPending(ctx)
                return@postDelayed
            }
            val recordId = parts[0].toLongOrNull() ?: 0L
            // 同一句已经成功播过（例如播完进程被杀、pending 没来得及清），别再播第二遍
            if (recordId > 0 && recordId == UserPrefs.getPbLastPlayed(ctx)) {
                Log.d(TAG, "record $recordId already played, drop pending")
                UserPrefs.clearPbPending(ctx)
                return@postDelayed
            }
            val text = parts[3]
            if (!ttsReady) {
                // 无可用中文 TTS（部分国产机）：降级为通知展示话术，保证用户能看到 PB 结果
                Log.w(TAG, "tts unavailable, fallback to notification")
                postFallbackNotification(ctx, text)
                if (recordId > 0) UserPrefs.setPbLastPlayed(ctx, recordId)
                UserPrefs.clearPbPending(ctx)
                return@postDelayed
            }
            pendingRecordId = recordId
            speakText(text)
        }, delayMs)
    }

    /** 把带省略号/换行的话术拆成短句 + 静音段，按序入队播报 */
    private fun speakText(text: String) {
        val engine = tts ?: return
        isSpeaking = true
        appCtx?.let { VoiceAudioFocus.acquire(it) }   // 播报期间压低其他音频，播完归还
        mainHandler.removeCallbacks(speakTimeout)
        mainHandler.postDelayed(speakTimeout, SPEAK_TIMEOUT_MS)
        val lines = text.split("\n")
        var first = true
        var finalId = "pb_end"
        for (li in lines.indices) {
            val segs = lines[li].split("……")
            for (si in segs.indices) {
                val seg = segs[si].trim()
                if (seg.isNotEmpty()) {
                    val id = if (li == lines.lastIndex && si == segs.lastIndex) finalId else "pb_${li}_${si}"
                    engine.speak(seg, if (first) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
                    first = false
                }
                // 省略号 = 数字前长停顿 700ms
                if (si < segs.lastIndex) {
                    engine.playSilentUtterance(700L, TextToSpeech.QUEUE_ADD, null)
                }
            }
            // 换行 = 自然呼吸停顿 400ms
            if (li < lines.lastIndex) {
                engine.playSilentUtterance(400L, TextToSpeech.QUEUE_ADD, null)
            }
        }
        Log.d(TAG, "speaking: ${text.replace("\n", "/")}")
    }

    // 播完最后一段：清 pending、解锁。listener 在 init() 里 TTS ready 后挂上。
    private fun setProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == "pb_end") finishSpeaking(success = true)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                // 被 QUEUE_FLUSH / stop 打断：复位状态，但没播完就不算已播
                if (isSpeaking) finishSpeaking(success = false)
            }

            override fun onError(utteranceId: String?) {
                if (utteranceId == "pb_end") finishSpeaking(success = false)
            }
        })
    }

    /** 只有真正播完才算成功：成功才清 pending 并记录已播 id；失败/超时只复位，留着下次补播 */
    private fun finishSpeaking(success: Boolean) {
        mainHandler.removeCallbacks(speakTimeout)
        isSpeaking = false
        VoiceAudioFocus.release()
        val ctx = appCtx
        if (success && ctx != null) {
            if (pendingRecordId > 0) UserPrefs.setPbLastPlayed(ctx, pendingRecordId)
            UserPrefs.clearPbPending(ctx)
            Log.d(TAG, "speak done, pending cleared")
        } else {
            Log.w(TAG, "speak aborted, keep pending")
        }
        pendingRecordId = 0L
    }

    /** 无 TTS 引擎时的兜底：用通知把话术展示出来，标题带 PB 徽标 */
    private fun postFallbackNotification(context: Context, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "runtrack_pb"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(channelId, "PB 播报", NotificationManager.IMPORTANCE_DEFAULT)
                nm.createNotificationChannel(ch)
            }
            val title = if (text.contains("刷新") || text.contains("新纪录") || text.contains("PB")) {
                "新纪录 · 旷步"
            } else {
                "个人最佳 · 旷步"
            }
            val n = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(text.replace("\n", " "))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            nm.notify(2001, n)
            Log.d(TAG, "fallback notification posted")
        } catch (e: Exception) {
            Log.w(TAG, "fallback notification failed: ${e.message}")
        }
    }

    /** 防误判命中时的轻量告知：轨迹已入历史，但不写 PB。IMPORTANCE_LOW，不打扰。 */
    private fun postIntegrityNotice(context: Context, reason: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "runtrack_integrity"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    channelId, "成绩校验", NotificationManager.IMPORTANCE_LOW
                ).apply { description = "疑似非跑步的轨迹不参与个人最佳比对" }
                nm.createNotificationChannel(ch)
            }
            val n = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("本次未计入 PB")
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText("轨迹已保存在历史中。$reason"))
                .setAutoCancel(true)
                .build()
            nm.notify(2002, n)
            Log.d(TAG, "integrity notice posted")
        } catch (e: Exception) {
            Log.w(TAG, "integrity notice failed: ${e.message}")
        }
    }
}
