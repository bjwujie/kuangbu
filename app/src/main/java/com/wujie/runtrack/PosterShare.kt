package com.wujie.runtrack

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * 分享「最近一次记录」的海报，主页分享按钮和「我的」页海报分享入口共用。
 * 海报风格、地图快照、自定义背景都跟结果页一致。
 */
object PosterShare {

    /** 生成并调起系统分享；没有记录时返回 false */
    fun shareLatest(context: Context, allowRepair: Boolean = true): Boolean {
        val records = TrackStore.loadAll(context)
        if (records.isEmpty()) {
            Toast.makeText(context, "还没有记录可以分享，先去跑一圈吧", Toast.LENGTH_SHORT).show()
            return false
        }
        val r = records.first()
        val style = PosterStyle.from(UserPrefs.getPosterStyle(context))
        val snap = MapSnapStore.load(context, r.id)
        if (snap == null) {
            if (allowRepair) {
                // 缺底图快照时绝不静默退化成"照片+自绘轨迹"：
                // 自动进结果页补截地图，成功后自动接着弹出分享
                Toast.makeText(context, "正在补齐地图底图…", Toast.LENGTH_SHORT).show()
                context.startActivity(Intent(context, ResultActivity::class.java)
                    .putExtra("id", r.id)
                    .putExtra("repairShare", true))
                return true
            }
            Toast.makeText(context, "地图底图暂不可用，请打开这次运动详情重试", Toast.LENGTH_SHORT).show()
            return false
        }
        val bmp: Bitmap
        try {
            bmp = PosterGenerator.generate(
                context, r, true,
                snap,
                style,
                UserPrefs.loadPosterBg(context)
            )
        } catch (e: Exception) {
            Toast.makeText(context, "海报生成失败：${e.message}", Toast.LENGTH_SHORT).show()
            return false
        }
        val uri = saveAndGetUri(context, bmp) ?: return false
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "今日${r.type} ${r.distanceText()} 公里，晒晒轨迹~")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "分享到"))
        return true
    }

    private fun saveAndGetUri(context: Context, bitmap: Bitmap): Uri? {
        return try {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Posters")
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "track_${System.currentTimeMillis()}.png")
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        } catch (e: Exception) {
            Toast.makeText(context, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
            null
        }
    }
}
