package com.wujie.runtrack

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 我的页（底部 tab）：头像区 + 两张功能卡片。骨架阶段，部分入口先占位。 */
class ProfileActivity : AppCompatActivity() {

    private lateinit var ivAvatar: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profile)

        ivAvatar = findViewById(R.id.ivAvatar)
        // 头像是圆形：真实头像已裁圆，兜底的启动图标也按同样轮廓裁切
        ivAvatar.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        ivAvatar.clipToOutline = true
        refreshProfile()

        // 点头像 → 选图 → 裁剪（沿用原流程）
        ivAvatar.setOnClickListener {
            val pick = Intent(Intent.ACTION_PICK, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pick.type = "image/*"
            startActivityForResult(Intent.createChooser(pick, "选择头像"), 2001)
        }

        // 点昵称 → 弹框改昵称（海报上显示）
        findViewById<View>(R.id.tvNickname).setOnClickListener { showNicknameDialog() }

        // 卡片一：底图 → 浮窗选高德底图样式（标准/卫星/夜间）+ 隐藏地标
        findViewById<View>(R.id.btnMapBg).setOnClickListener { showMapStyleDialog() }
        findViewById<View>(R.id.btnChangeBg).setOnClickListener {
            startActivity(Intent(this, BgPickerActivity::class.java))
        }
        findViewById<View>(R.id.btnPosterShare).setOnClickListener { showPosterSettingsDialog() }

        // 卡片二：历史记录 / 设置 / 关于（都有现成页面，直接接）
        findViewById<View>(R.id.btnHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.btnAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }

        BottomBar.bind(this, "me")
    }

    /** 刷新头像 / 昵称 / 等级 */
    private fun refreshProfile() {
        val bmp = UserPrefs.loadAvatar(this)?.let { toCircle(it) }
        if (bmp != null) ivAvatar.setImageBitmap(bmp)
        else ivAvatar.setImageResource(R.mipmap.ic_launcher)
        findViewById<TextView>(R.id.tvNickname).text = UserPrefs.getNickname(this)
        val records = TrackStore.loadAll(this)
        val totalKm = records.sumOf { it.distance.toDouble() } / 1000.0
        val level = RunnerLevels.of(totalKm, records.isNotEmpty())
        findViewById<TextView>(R.id.tvLevel).apply {
            text = level.coloredLabel()
            background = level.pillBackground(this@ProfileActivity)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshProfile()
    }

    /** 点「海报分享」弹浮窗：选风格 / 背景图 / 分享最近海报 */
    private fun showPosterSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_poster_settings, null)
        val chipDay = view.findViewById<TextView>(R.id.chipDay)
        val chipNight = view.findViewById<TextView>(R.id.chipNight)
        val chipCustom = view.findViewById<TextView>(R.id.chipCustom)
        val customBgRow = view.findViewById<View>(R.id.customBgRow)

        fun applyStyle(style: PosterStyle) {
            UserPrefs.setPosterStyle(this, style.value)
            val chips = listOf(chipDay, chipNight, chipCustom)
            chips.forEach { chip ->
                val on = chip == when (style) {
                    PosterStyle.DAY -> chipDay
                    PosterStyle.NIGHT -> chipNight
                    PosterStyle.CUSTOM -> chipCustom
                }
                chip.setBackgroundResource(
                    if (on) R.drawable.bg_option_row_on else R.drawable.bg_option_row_off
                )
                chip.setTextColor(if (on) 0xFF2E9E6B.toInt() else 0xFF1B3A2E.toInt())
                // 左侧色块固定，右侧勾随选中切换
                val swatch = when (chip) {
                    chipDay -> R.drawable.bg_swatch_day
                    chipNight -> R.drawable.bg_swatch_night
                    else -> R.drawable.bg_swatch_custom
                }
                chip.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    swatch, 0, if (on) R.drawable.ic_check_green else 0, 0
                )
            }
            customBgRow.visibility = if (style == PosterStyle.CUSTOM) View.VISIBLE else View.GONE
        }
        applyStyle(PosterStyle.from(UserPrefs.getPosterStyle(this)))

        chipDay.setOnClickListener { applyStyle(PosterStyle.DAY) }
        chipNight.setOnClickListener { applyStyle(PosterStyle.NIGHT) }
        chipCustom.setOnClickListener { applyStyle(PosterStyle.CUSTOM) }

        view.findViewById<View>(R.id.btnPickPosterBg).setOnClickListener {
            val pick = Intent(Intent.ACTION_PICK, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pick.type = "image/*"
            startActivityForResult(Intent.createChooser(pick, "选择海报背景图"), 4001)
        }
        view.findViewById<View>(R.id.btnClearPosterBg).setOnClickListener {
            UserPrefs.clearPosterBg(this)
            Toast.makeText(this, "已清除海报背景", Toast.LENGTH_SHORT).show()
        }
        view.findViewById<View>(R.id.btnShareLatest).setOnClickListener {
            PosterShare.shareLatest(this)
        }

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.show()
        // 自绘白卡替代系统方角灰底（阴影留白由窗口透明背景让出）
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        )
        view.findViewById<View>(R.id.btnPosterDone).setOnClickListener { dialog.dismiss() }
    }

    /** 点「底图」弹浮窗：选高德底图样式 + 隐藏地标，点选即保存 */
    private fun showMapStyleDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_map_style, null)
        val rg = view.findViewById<android.widget.RadioGroup>(R.id.rgMapStyle)
        val cb = view.findViewById<android.widget.CheckBox>(R.id.cbHideMapText)

        when (UserPrefs.getMapStyle(this)) {
            1 -> rg.check(R.id.rbSatellite)
            2 -> rg.check(R.id.rbNight)
            else -> rg.check(R.id.rbNormal)
        }
        cb.isChecked = UserPrefs.getHideMapText(this)

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        // 点选即存，不用来回点"完成"；宽高给个舒服的尺寸
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        )
        view.findViewById<View>(R.id.btnMapDone).setOnClickListener { dialog.dismiss() }
        rg.setOnCheckedChangeListener { _, checkedId ->
            val style = when (checkedId) {
                R.id.rbSatellite -> 1
                R.id.rbNight -> 2
                else -> 0
            }
            UserPrefs.setMapStyle(this, style)
            Toast.makeText(this, "底图已切换", Toast.LENGTH_SHORT).show()
        }
        cb.setOnCheckedChangeListener { _, checked ->
            UserPrefs.setHideMapText(this, checked)
            Toast.makeText(this, if (checked) "已隐藏地标" else "已显示地标", Toast.LENGTH_SHORT).show()
        }
    }

    /** 点昵称弹编辑框 */
    private fun showNicknameDialog() {
        val input = EditText(this).apply {
            setText(UserPrefs.getNickname(this@ProfileActivity))
            isSingleLine = true
            textSize = 16f
            setPadding(48, 24, 48, 24)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("修改昵称")
            .setMessage("昵称会显示在海报上")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "昵称不能为空", Toast.LENGTH_SHORT).show()
                } else {
                    UserPrefs.setNickname(this, name)
                    findViewById<TextView>(R.id.tvNickname).text = name
                    Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        when (requestCode) {
            4001 -> {
                // 海报背景图：压缩后存本地
                val uri: Uri = data?.data ?: return
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample / 2 >= 1600) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val src = contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
                    if (src == null) {
                        Toast.makeText(this, "读取图片失败", Toast.LENGTH_SHORT).show()
                        return
                    }
                    if (UserPrefs.savePosterBg(this, src)) {
                        Toast.makeText(this, "背景图已更新", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show()
                    }
                    src.recycle()
                } catch (e: Exception) {
                    Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            2001 -> {
                val uri: Uri = data?.data ?: return
                val intent = Intent(this, AvatarCropActivity::class.java).apply {
                    putExtra("uri", uri)
                }
                startActivityForResult(intent, 2002)
            }
            2002 -> {
                refreshProfile()
                Toast.makeText(this, "头像已更新", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 居中正方形裁圆 */
    private fun toCircle(src: Bitmap): Bitmap {
        val side = minOf(src.width, src.height)
        val x = (src.width - side) / 2
        val y = (src.height - side) / 2
        val square = Bitmap.createBitmap(src, x, y, side, side)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        c.drawCircle(side / 2f, side / 2f, side / 2f, circlePaint)
        return out
    }
}
