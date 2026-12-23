package com.wujie.runtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * 用户资料本地存储：昵称 / 头像 / 地图底图样式。
 * 全部存手机本地，不联网不上传。
 */
object UserPrefs {
    private const val PREF = "runtrack_user"
    private const val KEY_NICKNAME = "nickname"
    private const val KEY_MAP_STYLE = "map_style"   // 0=标准 1=卫星 2=夜间
    private const val KEY_HIDE_MAP_TEXT = "hide_map_text"  // 隐藏地图文字标注（区/街道/建筑/POI名称）
    private const val KEY_POSTER_STYLE = "poster_style"   // 0=日跑 1=夜跑 2=自定义
    private const val KEY_PB_PREFIX = "pb_"               // pb_5k / pb_10k / pb_half / pb_full（Long 毫秒）
    private const val KEY_PB_PENDING = "pb_pending"       // 待补播的话术：recordId|文本
    private const val KEY_PB_LAST_PLAYED = "pb_last_played" // 最近一条已成功播报的 PB 记录 id
    private const val KEY_DISTANCE_CALIB = "distance_calib"  // 距离校准系数（默认 1.0）
    private const val KEY_METRONOME_ON = "metronome_on"      // 步频节拍器开关（默认关闭）
    private const val KEY_METRONOME_BPM = "metronome_bpm"    // 步频节拍器目标步频（默认 180）
    private const val KEY_ACHIEVEMENTS = "achievements"     // 成就（StringSet，存展示文案）
    private const val KEY_PB_RULE_V2 = "pb_rule_v2"         // 是否已按"标准距离插值"新规则重算过 PB

    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun getNickname(context: Context): String =
        prefs(context).getString(KEY_NICKNAME, "旷步用户") ?: "旷步用户"

    fun setNickname(context: Context, name: String) {
        prefs(context).edit().putString(KEY_NICKNAME, name.trim().ifEmpty { "旷步用户" }).apply()
    }

    /** 底图样式：0 标准 / 1 卫星 / 2 夜间 */
    fun getMapStyle(context: Context): Int = prefs(context).getInt(KEY_MAP_STYLE, 0)

    fun setMapStyle(context: Context, style: Int) {
        prefs(context).edit().putInt(KEY_MAP_STYLE, style).apply()
    }

    /** 是否隐藏地图文字标注（区/街道/建筑/POI名称），只保留底图与轨迹 */
    fun getHideMapText(context: Context): Boolean = prefs(context).getBoolean(KEY_HIDE_MAP_TEXT, false)

    fun setHideMapText(context: Context, hide: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_MAP_TEXT, hide).apply()
    }

    /** 海报风格：0 日跑 / 1 夜跑 / 2 自定义 */
    fun getPosterStyle(context: Context): Int = prefs(context).getInt(KEY_POSTER_STYLE, 0)

    fun setPosterStyle(context: Context, style: Int) {
        prefs(context).edit().putInt(KEY_POSTER_STYLE, style).apply()
    }

    private fun avatarFile(context: Context) = File(context.filesDir, "avatar.jpg")

    fun saveAvatar(context: Context, bitmap: Bitmap): Boolean {
        return try {
            avatarFile(context).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 返回用户头像（已按正方形压缩），没有自定义头像时返回 null */
    fun loadAvatar(context: Context): Bitmap? {
        val f = avatarFile(context)
        if (!f.exists()) return null
        return try {
            val src = BitmapFactory.decodeFile(f.absolutePath) ?: return null
            val side = minOf(src.width, src.height)
            val x = (src.width - side) / 2
            val y = (src.height - side) / 2
            Bitmap.createBitmap(src, x, y, side, side)
        } catch (e: Exception) {
            null
        }
    }

    fun clearAvatar(context: Context) {
        avatarFile(context).delete()
    }

    // ===== 首页背景图 =====
    private fun bgFile(context: Context) = File(context.filesDir, "home_bg.jpg")

    /** 保存裁剪后的首页背景，成功返回 true */
    fun saveHomeBg(context: Context, bitmap: Bitmap): Boolean {
        return try {
            bgFile(context).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 返回用户自定义背景；没有则返回 null（用内置默认背景） */
    fun loadHomeBg(context: Context): Bitmap? {
        val f = bgFile(context)
        if (!f.exists()) return null
        return try { BitmapFactory.decodeFile(f.absolutePath) } catch (e: Exception) { null }
    }

    fun clearHomeBg(context: Context) {
        bgFile(context).delete()
    }

    // ===== 海报自定义背景图（与首页背景分开存，互不覆盖）=====
    private fun posterBgFile(context: Context) = File(context.filesDir, "poster_bg.jpg")

    fun savePosterBg(context: Context, bitmap: Bitmap): Boolean {
        return try {
            posterBgFile(context).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 返回海报自定义背景（居中正方形）；没有则返回 null */
    fun loadPosterBg(context: Context): Bitmap? {
        val f = posterBgFile(context)
        if (!f.exists()) return null
        return try {
            val src = BitmapFactory.decodeFile(f.absolutePath) ?: return null
            val side = minOf(src.width, src.height)
            Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        } catch (e: Exception) {
            null
        }
    }

    fun clearPosterBg(context: Context) {
        posterBgFile(context).delete()
    }

    // ===== PB 个人最佳（四档独立，未设置用 contains 区分，绝不用 0）=====
    // 档位 key：5k / 10k / half / full

    /** 返回该档最佳成绩（毫秒）；从未设置过返回 null。用 contains 区分"没设置"和"0" */
    fun getPb(context: Context, bucket: String): Long? {
        val key = KEY_PB_PREFIX + bucket
        val p = prefs(context)
        return if (p.contains(key)) p.getLong(key, 0L) else null
    }

    /** 写入该档最佳；用 commit 同步落盘，防结束瞬间被杀丢失 */
    fun setPb(context: Context, bucket: String, ms: Long) {
        prefs(context).edit().putLong(KEY_PB_PREFIX + bucket, ms).commit()
    }

    /** 清空该档最佳（PB 规则升级重算时用） */
    fun clearPb(context: Context, bucket: String) {
        prefs(context).edit().remove(KEY_PB_PREFIX + bucket).commit()
    }

    /** PB 新规则（跑满标准距离 + 按标准距离插值）是否已重算过 */
    fun isPbRuleV2(context: Context): Boolean = prefs(context).getBoolean(KEY_PB_RULE_V2, false)

    fun setPbRuleV2(context: Context) {
        prefs(context).edit().putBoolean(KEY_PB_RULE_V2, true).commit()
    }

    // ===== 成就（只记录、不进 PB；键集合里存直接展示的文案）=====

    fun getAchievements(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_ACHIEVEMENTS, null)?.toSet() ?: emptySet()

    /** 新增成就；返回 true 表示本次是第一次解锁 */
    fun addAchievement(context: Context, label: String): Boolean {
        val cur = getAchievements(context).toMutableSet()
        if (!cur.add(label)) return false
        prefs(context).edit().putStringSet(KEY_ACHIEVEMENTS, cur).commit()
        return true
    }

    /** 待补播的话术（"recordId|档位|风格|文本"），被杀后下次启动补播。commit 同步落盘 */
    fun getPbPending(context: Context): String? = prefs(context).getString(KEY_PB_PENDING, null)

    fun setPbPending(context: Context, value: String) {
        prefs(context).edit().putString(KEY_PB_PENDING, value).commit()
    }

    fun clearPbPending(context: Context) {
        prefs(context).edit().remove(KEY_PB_PENDING).commit()
    }

    /** 最近一次已成功播报的 PB 记录 id；-1 = 没有。用于防下次启动重复播同一句 */
    fun getPbLastPlayed(context: Context): Long = prefs(context).getLong(KEY_PB_LAST_PLAYED, -1L)

    fun setPbLastPlayed(context: Context, recordId: Long) {
        prefs(context).edit().putLong(KEY_PB_LAST_PLAYED, recordId).commit()
    }

    // ===== 距离校准 =====
    // 城市/林荫道下 GPS 累计距离通常偏小 1~3%。这里放的是全局系数，默认 1.0（不修正）。
    // TODO(设置页)：接一个 0.95~1.10 的滑杆/输入框，写 setDistanceCalibration，跑者用操场 400m×N 自校准。

    fun getDistanceCalibration(context: Context): Float =
        prefs(context).getFloat(KEY_DISTANCE_CALIB, 1.0f).coerceIn(0.90f, 1.15f)

    fun setDistanceCalibration(context: Context, factor: Float) {
        prefs(context).edit().putFloat(KEY_DISTANCE_CALIB, factor.coerceIn(0.90f, 1.15f)).apply()
    }

    fun hasDistanceCalibration(context: Context): Boolean = prefs(context).contains(KEY_DISTANCE_CALIB)

    // ===== 步频节拍器（默认关闭）=====

    fun getMetronomeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_METRONOME_ON, false)

    fun setMetronomeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_METRONOME_ON, enabled).apply()
    }

    fun getMetronomeBpm(context: Context): Int =
        prefs(context).getInt(KEY_METRONOME_BPM, Metronome.DEFAULT_BPM)
            .coerceIn(Metronome.MIN_BPM, Metronome.MAX_BPM)

    fun setMetronomeBpm(context: Context, bpm: Int) {
        prefs(context).edit().putInt(
            KEY_METRONOME_BPM, bpm.coerceIn(Metronome.MIN_BPM, Metronome.MAX_BPM)
        ).apply()
    }
}
