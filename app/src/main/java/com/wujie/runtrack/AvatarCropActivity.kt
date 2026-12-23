package com.wujie.runtrack

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 头像裁剪页：双指缩放、单指拖动图片，圆形框选区域后确认 */
class AvatarCropActivity : AppCompatActivity() {

    private lateinit var cropView: AvatarCropView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_avatar_crop)

        cropView = findViewById(R.id.avatarCropView)

        // 由 ProfileActivity 传入选中的图片 Uri
        val uri: Uri? = intent.getParcelableExtra<Uri>("uri")
            ?: intent.getStringExtra("uri")?.let { Uri.parse(it) }

        val src: Bitmap? = try {
            uri?.let { contentResolver.openInputStream(it).use { input -> BitmapFactory.decodeStream(input) } }
        } catch (e: Exception) {
            Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
            null
        }
        if (src == null) {
            Toast.makeText(this, "图片无效", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // 限制最大边，避免大图占内存
        val maxSide = 1280
        val scale = if (maxOf(src.width, src.height) > maxSide)
            maxSide.toFloat() / maxOf(src.width, src.height) else 1f
        val small = if (scale < 1f)
            Bitmap.createScaledBitmap(
                src, (src.width * scale).toInt(), (src.height * scale).toInt(), true
            ) else src
        // View 可能还没布局完，post 之后再设图以拿到正确宽高
        cropView.post { cropView.setBitmap(small) }

        findViewById<Button>(R.id.btnCropCancel).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnCropConfirm).setOnClickListener {
            val bmp = cropView.cropCircle()
            if (bmp == null) {
                Toast.makeText(this, "裁剪失败", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // 直接落盘：不把大图塞进 Intent，也不依赖内存暂存。
            // 这样即使页面重建或进程被系统回收，头像也不会丢。
            if (!UserPrefs.saveAvatar(this, bmp)) {
                Toast.makeText(this, "头像保存失败", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setResult(Activity.RESULT_OK)
            finish()
        }
    }
}
