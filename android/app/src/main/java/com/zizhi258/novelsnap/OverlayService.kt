package com.zizhi258.novelsnap

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW_BUBBLE = "com.zizhi258.novelsnap.SHOW_BUBBLE"
        const val ACTION_OPEN_WITH_TEXT = "com.zizhi258.novelsnap.OPEN_WITH_TEXT"
        const val EXTRA_TEXT = "selected_text"
        private const val CHANNEL_ID = "novelsnap_overlay_channel"
        private const val NOTIF_ID = 2026
    }

    private lateinit var wm: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newFixedThreadPool(2)

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var zoomView: View? = null

    private var latestImageBytes: ByteArray? = null
    private var latestBitmap: Bitmap? = null
    private var generating = false

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForeground(NOTIF_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureBubble()
        if (intent?.action == ACTION_OPEN_WITH_TEXT) {
            val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
            openPanel(initialText = text)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        removeZoom()
        removePanel()
        removeBubble()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NovelSnap 悬浮球服务",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NovelSnap 划词生图运行中")
            .setContentText("任意小说长按选「划词生图」或轻点悬浮球配图")
            .setSmallIcon(R.drawable.ic_sparkle)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun screenWidth(): Int = resources.displayMetrics.widthPixels

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun ensureBubble() {
        if (bubbleView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth() - dp(60)
            y = dp(240)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    wm.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    if (!moved) {
                        // Android 10+ 必须在悬浮面板挂载并获取窗口焦点后才能读取剪贴板
                        openPanel(initialText = "", autoPasteClipboard = true)
                    } else {
                        snapBubbleToEdge(view, params)
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(view, params)
        bubbleView = view
        bubbleParams = params
    }

    /** 松手自动平滑吸附到屏幕左/右边缘，不遮挡小说正文。 */
    private fun snapBubbleToEdge(view: View, params: WindowManager.LayoutParams) {
        val margin = dp(10)
        val width = screenWidth()
        val bubbleW = view.width.takeIf { it > 0 } ?: dp(48)
        val targetX = if (params.x + bubbleW / 2 < width / 2) margin else width - bubbleW - margin
        val anim = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                if (bubbleView == null) return@addUpdateListener
                params.x = va.animatedValue as Int
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Exception) {
                }
            }
        }
        anim.start()
    }

    private fun removeBubble() {
        bubbleView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
    }

    private fun removePanel() {
        panelView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        panelView = null
        panelParams = null
        bubbleView?.visibility = View.VISIBLE
    }

    private fun removeZoom() {
        zoomView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        zoomView = null
    }

    private fun readClipboardText(): String {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun openPanel(initialText: String, autoPasteClipboard: Boolean = false) {
        if (panelView != null) {
            val et = panelView?.findViewById<EditText>(R.id.etExcerpt)
            if (initialText.isNotBlank()) et?.setText(initialText)
            return
        }

        bubbleView?.visibility = View.GONE
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_panel, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(56)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        // 支持按住顶部把手自由上下拖动整个面板
        val dragBar = view.findViewById<View>(R.id.panelDragBar)
        var pDownX = 0f
        var pDownY = 0f
        var pStartX = 0
        var pStartY = 0
        dragBar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    pDownX = event.rawX
                    pDownY = event.rawY
                    pStartX = params.x
                    pStartY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = pStartX + (event.rawX - pDownX).toInt()
                    params.y = (pStartY + (event.rawY - pDownY).toInt()).coerceAtLeast(dp(12))
                    wm.updateViewLayout(view, params)
                    true
                }
                else -> false
            }
        }

        val etExcerpt = view.findViewById<EditText>(R.id.etExcerpt)
        val btnClearText = view.findViewById<View>(R.id.btnClearText)
        val rowFacePickerToggle = view.findViewById<View>(R.id.rowFacePickerToggle)
        val ivFaceThumb = view.findViewById<ImageView>(R.id.ivFaceThumb)
        val tvFaceThumbPlaceholder = view.findViewById<TextView>(R.id.tvFaceThumbPlaceholder)
        val tvFaceTitle = view.findViewById<TextView>(R.id.tvFaceTitle)
        val tvFaceSubtitle = view.findViewById<TextView>(R.id.tvFaceSubtitle)
        val tvToggleFaceBtn = view.findViewById<TextView>(R.id.tvToggleFaceBtn)
        val rvOverlayFaces = view.findViewById<RecyclerView>(R.id.rvOverlayFaces)

        val tvWeight = view.findViewById<TextView>(R.id.tvWeight)
        val sbWeight = view.findViewById<SeekBar>(R.id.sbWeight)
        val quickWeights = listOf(
            0.5f to view.findViewById<TextView>(R.id.qw05),
            0.7f to view.findViewById<TextView>(R.id.qw07),
            0.85f to view.findViewById<TextView>(R.id.qw085),
            1.0f to view.findViewById<TextView>(R.id.qw10),
        )
        val templateChips = listOf(
            "standard" to view.findViewById<TextView>(R.id.tplOvStandard),
            "cinematic" to view.findViewById<TextView>(R.id.tplOvCinematic),
            "nsfw" to view.findViewById<TextView>(R.id.tplOvNsfw),
            "pov_allure" to view.findViewById<TextView>(R.id.tplOvPov),
        )

        val chipPlanFast = view.findViewById<TextView>(R.id.chipPlanFast)
        val chipPlanDetail = view.findViewById<TextView>(R.id.chipPlanDetail)
        val btnGenerateWrap = view.findViewById<View>(R.id.btnGenerateWrap)
        val pbGenerating = view.findViewById<ProgressBar>(R.id.pbGenerating)
        val tvGenerateBtn = view.findViewById<TextView>(R.id.tvGenerateBtn)

        val btnCollapse = view.findViewById<View>(R.id.btnCollapse)
        val btnPasteClip = view.findViewById<View>(R.id.btnPasteClip)
        val tvStatus = view.findViewById<TextView>(R.id.tvPanelStatus)
        val resultWrap = view.findViewById<View>(R.id.resultWrap)
        val ivResult = view.findViewById<ImageView>(R.id.ivResult)
        val rowActions = view.findViewById<LinearLayout>(R.id.rowResultActions)
        val btnSaveAlbum = view.findViewById<View>(R.id.btnSaveAlbum)
        val btnPickFaceAgain = view.findViewById<View>(R.id.btnPickFaceAgain)
        val btnRegenerate = view.findViewById<View>(R.id.btnRegenerate)

        if (initialText.isNotBlank()) etExcerpt.setText(initialText)
        btnClearText.setOnClickListener { etExcerpt.setText("") }

        // 方案切换分段胶囊
        fun updatePlanUi() {
            val fast = Prefs.getPlan(this) != "detail"
            chipPlanFast.setBackgroundResource(if (fast) R.drawable.bg_chip_active else R.drawable.bg_chip)
            chipPlanFast.setTextColor(
                if (fast) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
            )
            chipPlanDetail.setBackgroundResource(if (!fast) R.drawable.bg_chip_active else R.drawable.bg_chip)
            chipPlanDetail.setTextColor(
                if (!fast) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
            )
        }
        updatePlanUi()
        chipPlanFast.setOnClickListener {
            Prefs.setPlan(this, "fast")
            updatePlanUi()
        }
        chipPlanDetail.setOnClickListener {
            Prefs.setPlan(this, "detail")
            updatePlanUi()
        }

        // 权重滑块 + 4 档快捷胶囊
        fun updateWeightUi(w: Float, updateSeekBar: Boolean = true) {
            val clamped = w.coerceIn(0f, 1.5f)
            tvWeight.text = String.format("权重 %.2f", clamped)
            if (updateSeekBar) sbWeight.progress = (clamped * 20).toInt()
            for ((preset, tv) in quickWeights) {
                val on = abs(preset - clamped) < 0.01f
                tv.setBackgroundResource(if (on) R.drawable.bg_chip_active else R.drawable.bg_chip)
                tv.setTextColor(
                    if (on) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
                )
            }
        }
        updateWeightUi(Prefs.getFaceWeight(this))
        sbWeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val w = progress * 0.05f
                Prefs.setFaceWeight(this@OverlayService, w)
                updateWeightUi(w, updateSeekBar = false)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        for ((preset, tv) in quickWeights) {
            tv.setOnClickListener {
                Prefs.setFaceWeight(this, preset)
                updateWeightUi(preset)
            }
        }

        // 提示词模板胶囊
        fun updateTemplateUi() {
            val cur = Prefs.getTemplate(this)
            for ((id, tv) in templateChips) {
                val on = id == cur
                tv.setBackgroundResource(if (on) R.drawable.bg_chip_active else R.drawable.bg_chip)
                tv.setTextColor(
                    if (on) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
                )
            }
        }
        updateTemplateUi()
        for ((id, tv) in templateChips) {
            tv.setOnClickListener {
                Prefs.setTemplate(this, id)
                updateTemplateUi()
            }
        }

        // 当前人脸预览行刷新
        fun updateCurrentFacePreview() {
            val file = Prefs.getFaceLora(this)
            val base = Prefs.getServerUrl(this)
            when (file) {
                "" -> {
                    tvFaceTitle.text = "随机人脸 LoRA"
                    tvFaceSubtitle.text = "每次按随机种子抽取 · 点击展开图鉴"
                    ivFaceThumb.setImageDrawable(null)
                    tvFaceThumbPlaceholder.text = "✦"
                    tvFaceThumbPlaceholder.visibility = View.VISIBLE
                }
                "none" -> {
                    tvFaceTitle.text = "不使用人脸 LoRA"
                    tvFaceSubtitle.text = "纯底模生成 · 点击展开图鉴"
                    ivFaceThumb.setImageDrawable(null)
                    tvFaceThumbPlaceholder.text = "✕"
                    tvFaceThumbPlaceholder.visibility = View.VISIBLE
                }
                else -> {
                    val item = BitmapCache.cachedFaces.firstOrNull { it.file.equals(file, true) }
                    tvFaceTitle.text = item?.label ?: file.removeSuffix(".safetensors")
                    tvFaceSubtitle.text = item?.tags?.ifBlank { file } ?: file
                    val previewUrl = item?.previewUrl.orEmpty()
                    if (previewUrl.isNotBlank() && base.isNotBlank()) {
                        tvFaceThumbPlaceholder.visibility = View.GONE
                        BitmapCache.load(base, previewUrl) { _, bmp ->
                            if (bmp != null) {
                                ivFaceThumb.setImageBitmap(bmp)
                            } else {
                                tvFaceThumbPlaceholder.visibility = View.VISIBLE
                            }
                        }
                    } else {
                        ivFaceThumb.setImageDrawable(null)
                        tvFaceThumbPlaceholder.text = "✦"
                        tvFaceThumbPlaceholder.visibility = View.VISIBLE
                    }
                }
            }
        }

        var faceGridExpanded = false
        fun setFaceGridVisible(visible: Boolean) {
            faceGridExpanded = visible
            rvOverlayFaces.visibility = if (visible) View.VISIBLE else View.GONE
            tvToggleFaceBtn.text = if (visible) "收起 ▴" else "换脸 ▾"
            if (visible) {
                resultWrap.visibility = View.GONE
                rowActions.visibility = View.GONE
            } else if (latestBitmap != null) {
                resultWrap.visibility = View.VISIBLE
                rowActions.visibility = View.VISIBLE
            }
        }

        rvOverlayFaces.layoutManager = GridLayoutManager(this, 3)
        val gridAdapter = FaceGridAdapter(
            baseUrlProvider = { Prefs.getServerUrl(this) },
            onSelect = { chosen ->
                Prefs.setFaceLora(this, chosen.file)
                updateCurrentFacePreview()
                setFaceGridVisible(false)
            },
        )
        rvOverlayFaces.adapter = gridAdapter

        fun buildGridEntries(list: List<FaceItem>): List<FaceItem> {
            val entries = mutableListOf(
                FaceItem("", "随机人脸", "", "按种子随机"),
                FaceItem("none", "不使用", "", "纯底模"),
            )
            entries.addAll(list)
            return entries
        }

        gridAdapter.submit(buildGridEntries(BitmapCache.cachedFaces), Prefs.getFaceLora(this))
        updateCurrentFacePreview()

        val serverUrl = Prefs.getServerUrl(this)
        if (BitmapCache.cachedFaces.isEmpty() && serverUrl.isNotBlank()) {
            ioExecutor.execute {
                try {
                    val fetched = ApiClient.fetchFaces(serverUrl)
                    BitmapCache.cachedFaces = fetched
                    mainHandler.post {
                        gridAdapter.submit(buildGridEntries(fetched), Prefs.getFaceLora(this))
                        updateCurrentFacePreview()
                    }
                } catch (_: Exception) {
                }
            }
        }

        rowFacePickerToggle.setOnClickListener { setFaceGridVisible(!faceGridExpanded) }
        btnPickFaceAgain.setOnClickListener { setFaceGridVisible(true) }

        fun setGeneratingUi(running: Boolean) {
            generating = running
            btnGenerateWrap.isEnabled = !running
            btnGenerateWrap.alpha = if (running) 0.7f else 1f
            pbGenerating.visibility = if (running) View.VISIBLE else View.GONE
            tvGenerateBtn.text = if (running) "正在绘制…" else "✦ 生成插图"
        }

        fun triggerGenerate() {
            if (generating) return
            val excerpt = etExcerpt.text.toString().trim()
            if (excerpt.isEmpty()) {
                tvStatus.text = "请先划词或粘贴小说片段"
                return
            }
            val base = Prefs.getServerUrl(this)
            if (base.isBlank()) {
                tvStatus.text = "请先在 App 主页填写电脑局域网网关地址"
                return
            }
            val plan = Prefs.getPlan(this)
            val template = Prefs.getTemplate(this)
            val faceFile = Prefs.getFaceLora(this)
            val weight = Prefs.getFaceWeight(this)

            setFaceGridVisible(false)
            setGeneratingUi(true)
            tvStatus.text = "正在提交本机 ComfyUI（${if (plan == "detail") "方案B 精修" else "方案A 极速"} · $template）…"

            ioExecutor.execute {
                try {
                    val res = ApiClient.generate(base, excerpt, plan, template, faceFile, weight)
                    latestImageBytes = res.bytes
                    latestBitmap = res.bitmap
                    mainHandler.post {
                        ivResult.setImageBitmap(res.bitmap)
                        resultWrap.visibility = View.VISIBLE
                        rowActions.visibility = View.VISIBLE
                        tvStatus.text = "完成 · ${res.elapsed}s · ${res.faceLora} ×${String.format("%.2f", weight)}"
                        setGeneratingUi(false)
                    }
                } catch (e: Exception) {
                    mainHandler.post {
                        tvStatus.text = "出图失败：${e.message}"
                        setGeneratingUi(false)
                    }
                }
            }
        }

        btnGenerateWrap.setOnClickListener { triggerGenerate() }
        btnRegenerate.setOnClickListener { triggerGenerate() }
        btnCollapse.setOnClickListener { removePanel() }
        btnPasteClip.setOnClickListener {
            view.requestFocus()
            etExcerpt.requestFocus()
            mainHandler.postDelayed({
                val clip = readClipboardText()
                if (clip.isNotBlank()) {
                    etExcerpt.setText(clip)
                    tvStatus.text = "已贴入剪贴板正文"
                } else {
                    tvStatus.text = "未读到剪贴板内容，请先复制一段小说正文"
                }
            }, 80)
        }
        ivResult.setOnClickListener {
            latestBitmap?.let { openZoomOverlay(it) }
        }
        btnSaveAlbum.setOnClickListener {
            val bytes = latestImageBytes ?: return@setOnClickListener
            val ok = saveJpegToGallery(bytes)
            Toast.makeText(this, if (ok) "已保存到相册 Pictures/NovelSnap" else "保存失败", Toast.LENGTH_SHORT).show()
        }

        wm.addView(view, params)
        panelView = view
        panelParams = params

        // Android 10+ / OPPO ColorOS：必须等悬浮窗真正拿到窗口焦点后才能读取系统剪贴板
        if (autoPasteClipboard && initialText.isBlank()) {
            var pasted = false
            val tryAutoPaste = {
                if (!pasted && panelView === view) {
                    val clip = readClipboardText()
                    if (clip.isNotBlank()) {
                        pasted = true
                        etExcerpt.setText(clip)
                        tvStatus.text = "已自动填入刚复制的小说正文"
                    }
                }
            }
            val focusListener = object : ViewTreeObserver.OnWindowFocusChangeListener {
                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    if (hasFocus) {
                        view.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                        mainHandler.postDelayed({ tryAutoPaste() }, 50)
                    }
                }
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            etExcerpt.requestFocus()
            mainHandler.postDelayed({ tryAutoPaste() }, 220)
        }
    }

    private fun openZoomOverlay(bmp: Bitmap) {
        removeZoom()
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_zoom, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        view.findViewById<ImageView>(R.id.ivZoomImage).setImageBitmap(bmp)
        view.findViewById<View>(R.id.zoomBackdrop).setOnClickListener { removeZoom() }
        view.findViewById<View>(R.id.btnZoomClose).setOnClickListener { removeZoom() }
        view.findViewById<View>(R.id.btnZoomSave).setOnClickListener {
            val bytes = latestImageBytes ?: return@setOnClickListener
            val ok = saveJpegToGallery(bytes)
            Toast.makeText(this, if (ok) "已保存到相册 Pictures/NovelSnap" else "保存失败", Toast.LENGTH_SHORT).show()
        }
        wm.addView(view, params)
        zoomView = view
    }

    private fun saveJpegToGallery(bytes: ByteArray): Boolean {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "NovelSnap_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NovelSnap")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }
}
