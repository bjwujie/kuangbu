package com.wujie.runtrack

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 步频节拍器：播用户提供的短促「哒」声（res/raw/metronome_tick.wav，
 * 由 ring_400.wav 裁掉尾部静音而来，仅 0.13 秒 / 25KB）。
 *
 * - SoundPool 常驻复用，低延迟、支持密集连拍；不申请音频焦点，可与音乐同时播放。
 * - 调度用 SystemClock.uptimeMillis() 对齐，避免 postDelayed 累计漂移；
 *   后台被冻结超过两拍时自动重新对齐，不连珠炮补播。
 */
object Metronome {
    const val MIN_BPM = 100
    const val MAX_BPM = 220
    const val DEFAULT_BPM = 180

    private val handler = Handler(Looper.getMainLooper())
    private var pool: SoundPool? = null
    private var soundId = 0
    @Volatile private var running = false
    private var currentBpm = DEFAULT_BPM
    private var nextAt = 0L
    private var previewBeatsLeft = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            if (now >= nextAt) {
                click()
                val interval = 60000L / currentBpm
                nextAt = if (now - nextAt > interval * 2) now + interval else nextAt + interval
                if (previewBeatsLeft > 0) {
                    previewBeatsLeft--
                    if (previewBeatsLeft == 0) {
                        stop()
                        return
                    }
                }
            }
            handler.postDelayed(this, maxOf(1L, nextAt - SystemClock.uptimeMillis()))
        }
    }

    fun isRunning(): Boolean = running

    /** 开始按 bpm 持续打拍；已在跑时只更新 bpm */
    @Synchronized
    fun start(context: Context, bpm: Int) {
        ensureLoaded(context)
        currentBpm = bpm.coerceIn(MIN_BPM, MAX_BPM)
        previewBeatsLeft = 0
        if (running) return
        running = true
        handler.removeCallbacks(tick)
        nextAt = SystemClock.uptimeMillis()
        handler.post(tick)
    }

    /** 试听：只响 4 拍后自动停止 */
    @Synchronized
    fun preview(context: Context, bpm: Int) {
        ensureLoaded(context)
        stop()
        currentBpm = bpm.coerceIn(MIN_BPM, MAX_BPM)
        previewBeatsLeft = 4
        running = true
        handler.removeCallbacks(tick)
        nextAt = SystemClock.uptimeMillis()
        handler.post(tick)
    }

    @Synchronized
    fun stop() {
        running = false
        previewBeatsLeft = 0
        handler.removeCallbacks(tick)
    }

    /** 服务销毁时调用，释放 SoundPool */
    @Synchronized
    fun release() {
        stop()
        try {
            pool?.release()
        } catch (e: Exception) {
            // 忽略释放异常
        }
        pool = null
        soundId = 0
    }

    private fun click() {
        if (soundId == 0) return
        try {
            pool?.play(soundId, 1f, 1f, 0, 0, 1f)
        } catch (e: Exception) {
            // 单次播放失败不影响后续节拍
        }
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (pool != null && soundId != 0) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val p = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(attrs)
            .build()
        pool = p
        soundId = p.load(context.applicationContext, R.raw.metronome_tick, 1)
    }
}
