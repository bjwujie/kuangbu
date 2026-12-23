package com.wujie.runtrack

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.CoordinateConverter
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import java.io.File
import kotlin.math.max
import kotlin.math.min

class ResultActivity : AppCompatActivity() {

    private lateinit var mapView: TextureMapView
    private var aMap: AMap? = null

    private lateinit var tvTitle: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvFunFact: TextView
    private lateinit var kmPaceView: KmPaceView
    private lateinit var profileView: ProfileView
    private lateinit var btnPoster: Button
    private lateinit var btnShare: Button
    private lateinit var privacyRow: LinearLayout
    private lateinit var tvPrivacy: TextView
    private lateinit var styleDay: TextView
    private lateinit var styleNight: TextView
    private lateinit var styleCustom: TextView
    private lateinit var customBgRow: LinearLayout
    private lateinit var ivPosterPreview: ImageView
    private var record: TrackRecord? = null
    private var poster: Bitmap? = null
    private var privacy = true

    // 海报三模式：地图截图按海报风格取底图，与资料页底图设置互不干扰
    private var posterStyle = PosterStyle.DAY
    private var mapSnap: Bitmap? = null
    private var customBg: Bitmap? = null
    private var userMapStyle = 0                 // 资料页底图偏好，只决定详情页地图
    private var snapInFlight = false             // 防重复截图
    private var snapRetries = 0                  // 截图失败重试次数
    private var pendingPosterSave = false        // 等快照就绪后再生成并保存海报
    private var repairShare = false              // 从海报分享入口跳来补底图，成功后自动分享
    private val snapTimeout = Runnable {
        if (snapInFlight) {
            android.util.Log.w("RT_DEBUG", "map snap timeout, reset inFlight")
            snapInFlight = false
            retrySnap()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_result)
        // Android 15+ 强制 edge-to-edge：历史页是浅色底，状态栏图标改深色，
        // 配合布局的 fitsSystemWindows，滚动内容不会穿到状态栏底下。
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            ?.isAppearanceLightStatusBars = true

        // 高德 10.x 强制要求：用地图前先声明隐私合规，否则报 555570 鉴权失败、底图全灰。
        // 本 app 完全本地存储，不上传任何数据，直接声明已展示隐私说明且用户同意。
        MapsInitializer.updatePrivacyShow(this, true, true)
        MapsInitializer.updatePrivacyAgree(this, true)

        mapView = findViewById(R.id.mapView)
        mapView.onCreate(savedInstanceState)
        aMap = mapView.map
        // 详情页底图听资料页设置；海报底图另按海报风格选，两者互不干扰
        userMapStyle = UserPrefs.getMapStyle(this)
        aMap?.mapType = mapTypeForStyle(userMapStyle)
        aMap?.uiSettings?.apply {
            isZoomControlsEnabled = false
            isCompassEnabled = false
            isScaleControlsEnabled = false
            isMyLocationButtonEnabled = false
        }
        // 隐藏地图文字标注（区/街道/建筑/POI名称），只留底图与咱们自己的轨迹标记；
        // 海报截图取的就是这张地图，所以开关对地图和海报同时生效。
        aMap?.showMapText(!UserPrefs.getHideMapText(this))

        tvTitle = findViewById(R.id.tvTitle)
        tvStats = findViewById(R.id.tvStats)
        tvFunFact = findViewById(R.id.tvFunFact)
        kmPaceView = findViewById(R.id.kmPaceView)
        profileView = findViewById(R.id.profileView)
        btnPoster = findViewById(R.id.btnPoster)
        btnShare = findViewById(R.id.btnShare)
        privacyRow = findViewById(R.id.privacyRow)
        tvPrivacy = findViewById(R.id.tvPrivacy)
        styleDay = findViewById(R.id.styleDay)
        styleNight = findViewById(R.id.styleNight)
        styleCustom = findViewById(R.id.styleCustom)
        customBgRow = findViewById(R.id.customBgRow)
        ivPosterPreview = findViewById(R.id.ivPosterPreview)

        posterStyle = PosterStyle.from(UserPrefs.getPosterStyle(this))
        customBg = UserPrefs.loadPosterBg(this)
        updateStyleChips()

        val id = intent.getLongExtra("id", -1L)
        repairShare = intent.getBooleanExtra("repairShare", false)

        // 地图快照随记录固化：之前截过就直接拿来当海报底图，不用等地图重新渲染
        if (id > 0) mapSnap = MapSnapStore.load(this, id)

        record = if (id > 0) TrackStore.loadAll(this).find { it.id == id } else null

        val r = record
        if (r == null) {
            tvTitle.text = "还没有记录"
            tvStats.text = "先去记录一次运动吧"
            tvFunFact.text = ""
            btnPoster.isEnabled = false
            btnShare.isEnabled = false
            kmPaceView.setData(emptyList())
            profileView.setData(emptyList(), emptyList())
        } else {
            tvTitle.text = "${r.type} · ${r.dateText()}"
            tvStats.text = "距离 ${r.distanceText()} 公里   配速 ${r.paceText()}   用时 ${r.durationText()}   爬升 ${r.elevationGain.toInt()} 米" +
                if (r.steps > 0) "\n步数 ${r.stepsText()}   步频 ${r.cadenceText()}" else ""
            // 里程趣味换算：跑了多少 ≈ 珠峰/马拉松/港珠澳大桥的多少倍；
            // 后面追加本次标准距离最佳（Best Efforts）与已解锁成就
            tvFunFact.text = funFactText(r)
            drawMap(r)
            kmPaceView.setData(TrackAnalysis.kmSplits(r.points))
            profileView.setData(
                TrackAnalysis.altitudeSeries(r.points),
                TrackAnalysis.paceSeries(r.points)
            )
            // 地图加载完成后截一次图当海报底图；延迟兜底防止回调不来
            aMap?.setOnMapLoadedListener { captureMapSnap() }
            mapView.postDelayed({ if (mapSnap == null) captureMapSnap() }, 1500)
        }

        privacyRow.setOnClickListener {
            privacy = !privacy
            tvPrivacy.text = if (privacy) "隐私保护：开（起终点已模糊）" else "隐私保护：关（显示完整轨迹）"
            record?.let { drawMap(it) }
            mapSnap = null
            captureMapSnap()
            rebuildPreview()
            Toast.makeText(this, if (privacy) "已开启隐私保护" else "已关闭，注意别暴露住址", Toast.LENGTH_SHORT).show()
        }

        styleDay.setOnClickListener { selectStyle(PosterStyle.DAY) }
        styleNight.setOnClickListener { selectStyle(PosterStyle.NIGHT) }
        styleCustom.setOnClickListener { selectStyle(PosterStyle.CUSTOM) }

        findViewById<Button>(R.id.btnPickPosterBg).setOnClickListener {
            val pick = Intent(Intent.ACTION_PICK, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pick.type = "image/*"
            startActivityForResult(Intent.createChooser(pick, "选择海报背景图"), 4001)
        }
        findViewById<Button>(R.id.btnClearPosterBg).setOnClickListener {
            UserPrefs.clearPosterBg(this)
            customBg = null
            rebuildPreview()
            Toast.makeText(this, "已清除海报背景，改用地图底图", Toast.LENGTH_SHORT).show()
        }

        btnPoster.setOnClickListener {
            if (mapSnap == null) {
                pendingPosterSave = true
                captureMapSnap()
                Toast.makeText(this, "正在生成地图底图，马上就好…", Toast.LENGTH_SHORT).show()
            } else {
                rebuildPreview(save = true)
            }
        }

        btnShare.setOnClickListener {
            if (mapSnap == null) captureMapSnap()
            if (poster == null && record != null) rebuildPreview()
            AlertDialog.Builder(this)
                .setTitle("分享与导出")
                .setItems(arrayOf("分享跑步海报", "导出这条记录的 GPX")) { _, which ->
                    when (which) {
                        0 -> sharePoster()
                        1 -> exportGpx()
                    }
                }
                .show()
        }
    }

    /** 趣味换算 + 本次最佳（Best Efforts）+ 已解锁成就，塞进同一块文字区，不动布局 */
    private fun funFactText(r: TrackRecord): String {
        val sb = StringBuilder(FunFactProvider.generate(r.distance))
        val efforts = TrackAnalysis.bestEfforts(r.points)
        if (efforts.isNotEmpty()) {
            val line = efforts.entries.joinToString("    ") {
                "${TrackAnalysis.effortLabel(it.key)} ${TrackAnalysis.effortText(it.value)}"
            }
            sb.append("\n本次最佳：").append(line)
        }
        val ach = UserPrefs.getAchievements(this)
        if (ach.isNotEmpty()) sb.append("\n已解锁成就：").append(ach.joinToString("、"))
        return sb.toString()
    }

    private fun sharePoster() {
        if (mapSnap == null) {
            captureMapSnap()
            Toast.makeText(this, "地图底图还在生成，请稍后再分享", Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = poster ?: return
        val uri = saveAndGetUri(bmp) ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "今日${record?.type} ${record?.distanceText()} 公里，晒晒轨迹~")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "分享到"))
    }

    /** 单条 GPX 导出：落到外部目录，随后拉起系统分享 */
    private fun exportGpx() {
        val r = record ?: return
        val f = GpxStore.exportRecord(this, r)
        if (f == null) {
            Toast.makeText(this, "GPX 导出失败", Toast.LENGTH_SHORT).show()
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
        startActivity(Intent.createChooser(send, "导出 GPX"))
    }

    private fun updateStyleChips() {
        val chips = listOf(styleDay, styleNight, styleCustom)
        chips.forEachIndexed { i, chip ->
            val on = i == posterStyle.value
            chip.background = ContextCompat.getDrawable(
                this, if (on) R.drawable.bg_poster_chip_on else R.drawable.bg_poster_chip_off
            )
            chip.setTextColor(if (on) Color.WHITE else Color.rgb(27, 94, 32))
        }
        customBgRow.visibility = if (posterStyle == PosterStyle.CUSTOM) View.VISIBLE else View.GONE
    }

    private fun selectStyle(style: PosterStyle) {
        posterStyle = style
        UserPrefs.setPosterStyle(this, style.value)
        updateStyleChips()
        if (style == PosterStyle.CUSTOM && customBg == null) {
            Toast.makeText(this, "点下方「选择背景图」挑一张，照片会淡淡铺在地图下", Toast.LENGTH_LONG).show()
        }
        // 海报风格只决定卡片/配色/自定义照片，地图底图由底图设置决定；
        // 切风格直接重绘即可，不必重截地图。仅在快照还没有时补截
        if (mapSnap == null) captureMapSnap()
        rebuildPreview()
    }

    /** 底图设置（标准/卫星/夜间）→ 高德地图类型，详情页与海报快照共用 */
    private fun mapTypeForStyle(style: Int): Int = when (style) {
        1 -> com.amap.api.maps.AMap.MAP_TYPE_SATELLITE
        2 -> com.amap.api.maps.AMap.MAP_TYPE_NIGHT
        else -> com.amap.api.maps.AMap.MAP_TYPE_NORMAL
    }

    /** 直接截取当前详情页地图作为海报底图（底图类型与地标显隐都听底图设置） */
    private fun captureMapSnap() {
        if (snapInFlight) return
        if (aMap == null) return
        snapInFlight = true
        mapView.removeCallbacks(snapTimeout)
        mapView.postDelayed(snapTimeout, 3000L)
        doMapCapture()
    }

    private fun doMapCapture() {
        val map = aMap ?: return
        try {
            map.getMapScreenShot(object : AMap.OnMapScreenShotListener {
                override fun onMapScreenShot(p0: Bitmap?) = finishMapSnap(p0, 0)
                override fun onMapScreenShot(p0: Bitmap?, p1: Int) = finishMapSnap(p0, p1)
            })
        } catch (e: Exception) {
            snapInFlight = false
            mapView.removeCallbacks(snapTimeout)
            android.util.Log.w("RT_DEBUG", "map snap error: ${e.message}")
            retrySnap()
        }
    }

    /** 没有有效快照时限次重试，避免地图刚加载完就永久退化成无底图 */
    private fun retrySnap() {
        if (mapSnap == null && snapRetries < 2) {
            snapRetries++
            mapView.postDelayed({ captureMapSnap() }, 900L)
        }
    }

    private fun finishMapSnap(bmp: Bitmap?, status: Int = 0) {
        snapInFlight = false
        mapView.removeCallbacks(snapTimeout)
        val ok = status == 0 && bmp != null && bmp.width > 0 && bmp.height > 0
        if (ok) {
            snapRetries = 0
            mapSnap = bmp
            // 快照随记录固化：首页/历史再次分享海报时直接复用这张图，不用重新渲染地图
            val r = record
            if (r != null) MapSnapStore.save(this, r.id, bmp!!)
        } else {
            android.util.Log.w("RT_DEBUG", "map snap failed: status=$status bmp=$bmp")
            retrySnap()
        }
        runOnUiThread {
            rebuildPreview(save = pendingPosterSave && ok)
            pendingPosterSave = false
            if (ok && repairShare) {
                repairShare = false
                PosterShare.shareLatest(this, allowRepair = false)
            }
        }
    }

    /** 按当前风格重绘海报预览；save=true 时同时落一份到相册 */
    private fun rebuildPreview(save: Boolean = false) {
        val r = record ?: return
        try {
            val b = PosterGenerator.generate(this, r, privacy, mapSnap, posterStyle, customBg)
            poster = b
            ivPosterPreview.setImageBitmap(b)
            ivPosterPreview.visibility = View.VISIBLE
            btnShare.isEnabled = true
            if (save) {
                saveToGallery(b)
                Toast.makeText(this, "海报已生成，可在相册查看或分享", Toast.LENGTH_SHORT).show()
            }
        } catch (e: OutOfMemoryError) {
            Toast.makeText(this, "图片太大，生成失败，试试换个背景图", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "海报生成失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 4001 || resultCode != RESULT_OK) return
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
                customBg = UserPrefs.loadPosterBg(this)
                rebuildPreview()
                Toast.makeText(this, "背景图已更新", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
            src.recycle()
        } catch (e: Exception) {
            Toast.makeText(this, "读取图片失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 在地图上画按配速变色的轨迹、公里数字气泡、起终点标记，并把视野缩放到全程 */
    private fun drawMap(r: TrackRecord) {
        val map = aMap ?: return
        map.clear()
        val src = if (privacy) trimEnds(r.points) else r.points
        if (src.size < 2) return

        // Android 定位给出的是 WGS84，高德底图用 GCJ-02，必须转换，否则整体偏移几百米
        val converter = CoordinateConverter(this)
        converter.from(CoordinateConverter.CoordType.GPS)
        val amapPts = src.map { p -> converter.coord(LatLng(p.lat, p.lng)).convert() }
        // 原始点（含起终点）也转一份：隐私时给遮罩定位、并让视野包含起终点，遮罩才看得见
        val rawPts = r.points.map { p -> converter.coord(LatLng(p.lat, p.lng)).convert() }

        val segs = TrackColors.segments(src)
        if (segs.isEmpty()) {
            map.addPolyline(PolylineOptions().addAll(amapPts).width(12f).color(Color.rgb(46, 125, 50)))
        } else {
            segs.forEachIndexed { idx, s ->
                val from = max(0, s.start)
                val to = min(amapPts.size - 1, s.end + 1)
                if (to > from) {
                    map.addPolyline(
                        PolylineOptions().addAll(amapPts.subList(from, to)).width(12f).color(s.color)
                    )
                }
                val badgeIdx = min(s.end, amapPts.size - 1)
                addBadge(map, amapPts[badgeIdx], (idx + 1).toString(), Color.rgb(48, 60, 76))
            }
        }

        if (privacy) {
            // 隐私开：不画"始/终"标记，改用马赛克遮罩盖住原始起终点周围底图（住址/单位）
            if (rawPts.isNotEmpty()) addBlurMask(map, rawPts.first())
            if (rawPts.size > 1) addBlurMask(map, rawPts.last())
        } else if (amapPts.isNotEmpty()) {
            addBadge(map, amapPts.first(), "始", Color.rgb(46, 175, 90))
            addBadge(map, amapPts.last(), "终", Color.rgb(240, 69, 58))
        }

        // 隐私时也用原始点算视野，确保起终点落在屏幕内、遮罩可见
        val boundsPts = if (privacy && rawPts.size >= 2) rawPts else amapPts
        val builder = LatLngBounds.builder().apply { boundsPts.forEach { include(it) } }
        // 南向（终点一侧）额外留白：海报截图时终点气泡不会贴住下方白色数据卡
        val minLat = boundsPts.minByOrNull { it.latitude }!!.latitude
        val maxLat = boundsPts.maxByOrNull { it.latitude }!!.latitude
        val midLng = (boundsPts.minByOrNull { it.longitude }!!.longitude +
                      boundsPts.maxByOrNull { it.longitude }!!.longitude) / 2.0
        builder.include(LatLng(minLat - maxOf((maxLat - minLat) * 0.14, 0.0006), midLng))
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), 90))
    }

    /** 隐私遮罩：灰白雾面 + 马赛克噪点，盖住起终点附近的街道底图 */
    private fun makeBlurMask(): Bitmap {
        val size = 260
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size / 2f, size / 2f, size / 2f,
                intArrayOf(Color.rgb(158, 166, 176), Color.rgb(158, 166, 176), Color.argb(0, 158, 166, 176)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
        }
        c.drawCircle(size / 2f, size / 2f, size / 2f, p)
        val rnd = java.util.Random(7)
        val block = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(70) {
            val x = rnd.nextFloat() * size
            val y = rnd.nextFloat() * size
            if (Math.hypot((x - size / 2.0), (y - size / 2.0)) > size * 0.42) return@repeat
            val g = 120 + rnd.nextInt(70)
            block.color = Color.argb(70, g, g, g + 6)
            c.drawRect(x, y, x + 20f, y + 20f, block)
        }
        return bmp
    }

    private fun addBlurMask(map: AMap, pos: LatLng) {
        map.addMarker(
            MarkerOptions().position(pos)
                .icon(BitmapDescriptorFactory.fromBitmap(makeBlurMask()))
                .anchor(0.5f, 0.5f)
                .title("隐私模糊")
        )
    }

    private fun addBadge(map: AMap, pos: LatLng, text: String, bg: Int) {
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg; style = Paint.Style.FILL }
        c.drawCircle(size / 2f, size / 2f, size / 2f - 2f, p)
        p.color = Color.WHITE
        p.textSize = if (text.length > 1) 30f else 40f
        p.textAlign = Paint.Align.CENTER
        c.drawText(text, size / 2f, size / 2f + 14f, p)
        map.addMarker(
            MarkerOptions().position(pos)
                .icon(BitmapDescriptorFactory.fromBitmap(bmp))
                .anchor(0.5f, 0.5f)
                .title(text)
        )
    }

    /** 隐私模式：裁掉首尾各 8%（至少 1 点），让起终点不落在轨迹上 */
    private fun trimEnds(pts: List<TrackPoint>): List<TrackPoint> {
        if (pts.size < 3) return pts
        val cut = max(1, (pts.size * 0.08).toInt())
        return if (pts.size - cut * 2 >= 2) pts.subList(cut, pts.size - cut)
               else pts.subList(1, pts.size - 1)
    }

    private fun saveToGallery(bitmap: Bitmap) {
        try {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Posters")
            if (!dir.exists()) dir.mkdirs()
            val name = when (posterStyle) {
                PosterStyle.NIGHT -> "旷步_夜跑_"
                PosterStyle.CUSTOM -> "旷步_自定义_"
                else -> "旷步_日跑_"
            }
            val f = File(dir, "${name}${System.currentTimeMillis()}.png")
            f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            android.util.Log.w("RT_DEBUG", "saveToGallery failed: ${e.message}")
        }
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

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        mapView.onDestroy()
        super.onDestroy()
    }
}
