package com.wujie.runtrack

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases 更新检查器。
 *
 * 流程：启动时后台查 releases/latest → 版本号比本地新 → 后台静默下载 APK（流量也可，约 42MB）
 * → 下载完发通知；用户点通知进首页才弹安装确认，调起系统安装器。
 * 任何失败（断网、GitHub 抽风、解析失败）都静默跳过，不打扰用户。
 */
object UpdateChecker {
    private const val TAG = "UPDATE_DEBUG"
    private const val API = "https://api.github.com/repos/bjwujie/kuangbu-updates/releases/latest"
    private const val PREF = "runtrack_update"
    private const val KEY_READY_PATH = "ready_path"
    private const val KEY_READY_VER = "ready_ver"
    private const val KEY_PROMPTED_VER = "prompted_ver"
    private const val CHANNEL_ID = "runtrack_update"
    private const val NOTIFY_ID = 7001

    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun getReadyPath(context: Context): String? = prefs(context).getString(KEY_READY_PATH, null)

    fun getReadyVer(context: Context): String = prefs(context).getString(KEY_READY_VER, "新版本") ?: "新版本"

    fun hasReady(context: Context): Boolean {
        val path = getReadyPath(context) ?: return false
        return File(path).exists()
    }

    /** 只在"新版本第一次准备好"时提示一次，之后不反复弹 */
    fun shouldPrompt(context: Context): Boolean {
        if (!hasReady(context)) return false
        return prefs(context).getString(KEY_PROMPTED_VER, "") != getReadyVer(context)
    }

    fun markPrompted(context: Context) {
        prefs(context).edit().putString(KEY_PROMPTED_VER, getReadyVer(context)).apply()
    }

    fun clearReady(context: Context) {
        prefs(context).edit().remove(KEY_READY_PATH).remove(KEY_READY_VER).apply()
    }

    /** 启动页调用，后台线程执行，全程不阻塞界面 */
    fun checkAsync(context: Context) {
        val app = context.applicationContext
        Thread {
            try {
                val conn = URL(API).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "RunTrack-Updater")
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    Log.w(TAG, "api status=$code, skip")
                    conn.disconnect()
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val tag = json.optString("tag_name", "")
                val remoteVer = tag.removePrefix("v")
                val localVer = currentVersion(app)
                Log.d(TAG, "remote=$remoteVer local=$localVer")
                if (!isNewer(remoteVer, localVer)) {
                    Log.d(TAG, "no newer version, skip")
                    return@Thread
                }

                // 找第一个 apk 资源
                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        if (a.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            break
                        }
                    }
                }
                if (apkUrl.isNullOrEmpty()) {
                    Log.w(TAG, "no apk asset in release, skip")
                    return@Thread
                }

                Log.d(TAG, "downloading apk...")
                val file = download(app, apkUrl, remoteVer)
                if (file != null) {
                    prefs(app).edit()
                        .putString(KEY_READY_PATH, file.absolutePath)
                        .putString(KEY_READY_VER, remoteVer)
                        .apply()
                    notifyReady(app, remoteVer)
                    Log.d(TAG, "downloaded ${file.name}, ${file.length()} bytes")
                }
            } catch (e: Exception) {
                // GitHub 偶尔抽风、网络不通、JSON 异常：一律静默
                Log.w(TAG, "check failed: ${e.message}")
            }
        }.start()
    }

    private fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }

    /** "1.4" > "1.3"：逐段比数字，缺段当 0 */
    private fun isNewer(remote: String, local: String): Boolean {
        fun parts(s: String) = s.split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(remote)
        val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun download(context: Context, urlStr: String, ver: String): File? {
        val dir = File(context.filesDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        val out = File(dir, "kuangbu-v$ver.apk")
        // 先写临时文件，完整校验通过才改名为正式包，避免残缺包被当成下载完成
        val tmp = File(dir, "kuangbu-v$ver.apk.tmp")
        if (tmp.exists()) tmp.delete()
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "RunTrack-Updater")
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "download http=$code, skip")
                return null
            }
            val expected = conn.contentLength   // CDN 返回的完整大小，>0 才可比
            var copied = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        copied += n
                    }
                    output.flush()
                }
            }
            if (copied < 1_000_000L) {
                Log.w(TAG, "download too small: $copied bytes")
                tmp.delete()
                return null
            }
            if (expected > 0 && copied != expected.toLong()) {
                Log.w(TAG, "download incomplete: $copied / $expected bytes")
                tmp.delete()
                return null
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                Log.w(TAG, "rename tmp failed")
                tmp.delete()
                return null
            }
            Log.d(TAG, "download complete: $copied bytes")
            return out
        } catch (e: Exception) {
            Log.w(TAG, "download failed: ${e.message}")
            tmp.delete()
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** 调起系统安装器；首次会由系统引导用户授权「安装未知应用」 */
    fun installReady(context: Context) {
        val path = getReadyPath(context) ?: return
        val file = File(path)
        if (!file.exists()) {
            clearReady(context)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "install failed: ${e.message}")
        }
    }

    private fun notifyReady(context: Context, ver: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "版本更新", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "旷步新版本已下载完成"
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            context, 7,
            Intent(context, HomeActivity::class.java).putExtra("update_ready", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(NOTIFY_ID, NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("旷步 $ver 已下载完成")
            .setContentText("点这里安装更新")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build())
    }
}
