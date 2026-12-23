package com.wujie.runtrack

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 背景选区页：选图 → 拖动缩放取景 → 裁剪保存 */
class BgPickerActivity : AppCompatActivity() {

    private lateinit var cropView: CropImageView
    private var source: Bitmap? = null
    private var aspect = 0.46f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bg_picker)

        cropView = findViewById(R.id.cropView)
        val size = Point()
        @Suppress("DEPRECATION")
        window.windowManager.defaultDisplay.getSize(size)
        aspect = size.x.toFloat() / size.y.toFloat()

        // 已有自定义背景就先载入，方便微调
        UserPrefs.loadHomeBg(this)?.let { loadBitmap(it) }

        // 支持外部直接带图片打开：优先读文件路径 extra（有存储权限，最稳），其次读 content URI
        val imgPath = intent.getStringExtra("path")
        if (!imgPath.isNullOrBlank()) {
            decodeFile(imgPath)
        } else {
            intent.data?.let { uri ->
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    val maxSide = 1600
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample / 2 >= maxSide) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    contentResolver.openInputStream(uri).use { inp ->
                        BitmapFactory.decodeStream(inp, null, opts)?.let { loadBitmap(it) }
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnPick).setOnClickListener {
            val pick = Intent(Intent.ACTION_PICK, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pick.type = "image/*"
            startActivityForResult(Intent.createChooser(pick, "选择背景图片"), 3001)
        }
        findViewById<Button>(R.id.btnApply).setOnClickListener {
            val bmp = cropView.crop()
            if (bmp == null) {
                Toast.makeText(this, "请先选择一张图片", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (UserPrefs.saveHomeBg(this, bmp)) {
                Toast.makeText(this, "背景已更新", Toast.LENGTH_SHORT).show()
                setResult(Activity.RESULT_OK)
                finish()
            } else {
                Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnResetBg).setOnClickListener {
            UserPrefs.clearHomeBg(this)
            setResult(Activity.RESULT_OK)
            finish()
        }
    }

    private fun decodeFile(path: String) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxSide = 1600
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample / 2 >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)?.let { loadBitmap(it) }
                ?: Toast.makeText(this, "读取图片失败", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadBitmap(src: Bitmap) {
        // 限制最大边 1600，避免裁剪时占内存过大
        val maxSide = 1600
        val s = if (maxOf(src.width, src.height) > maxSide)
            maxSide.toFloat() / maxOf(src.width, src.height) else 1f
        val small = if (s < 1f)
            Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true)
        else src
        source = small
        cropView.setBitmap(small, aspect)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 3001 || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            val maxSide = 1600
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample / 2 >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri).use { inp ->
                val src = BitmapFactory.decodeStream(inp, null, opts) ?: return
                loadBitmap(src)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
