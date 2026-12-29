package com.zizhi258.novelsnap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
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

    private var faces: List<FaceItem> = emptyList()
    private var latestImageBytes: ByteArray? = null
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
            .setContentText("任意应用划词或点击悬浮球即可配图")
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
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
            x = 24
            y = 420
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
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val clip = readClipboardText()
                        openPanel(initialText = clip)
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
        bubbleView?.visibility = View.VISIBLE
    }

    private fun readClipboardText(): String {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun openPanel(initialText: String) {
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
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val etExcerpt = view.findViewById<EditText>(R.id.etExcerpt)
        val spFaceLora = view.findViewById<Spinner>(R.id.spFaceLora)
        val ivFaceThumb = view.findViewById<ImageView>(R.id.ivFaceThumb)
        val tvWeight = view.findViewById<TextView>(R.id.tvWeight)
        val sbWeight = view.findViewById<SeekBar>(R.id.sbWeight)
        val spPlan = view.findViewById<Spinner>(R.id.spPlan)
        val btnGenerate = view.findViewById<Button>(R.id.btnGenerate)
        val btnCollapse = view.findViewById<Button>(R.id.btnCollapse)
        val btnPasteClip = view.findViewById<Button>(R.id.btnPasteClip)
        val tvStatus = view.findViewById<TextView>(R.id.tvPanelStatus)
        val ivResult = view.findViewById<ImageView>(R.id.ivResult)
        val rowActions = view.findViewById<LinearLayout>(R.id.rowResultActions)
        val btnSaveAlbum = view.findViewById<Button>(R.id.btnSaveAlbum)
        val btnRegenerate = view.findViewById<Button>(R.id.btnRegenerate)

        if (initialText.isNotBlank()) {
            etExcerpt.setText(initialText)
        }

        // Plan selector
        val planLabels = listOf("方案A · 极速VSR", "方案B · 细节拉满")
        val planValues = listOf("fast", "detail")
        spPlan.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, planLabels)
        val savedPlanIdx = planValues.indexOf(Prefs.getPlan(this)).coerceAtLeast(0)
        spPlan.setSelection(savedPlanIdx)
        spPlan.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                Prefs.setPlan(this@OverlayService, planValues[pos])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // Weight SeekBar (0..30 => 0.00..1.50 step 0.05)
        val savedWeight = Prefs.getFaceWeight(this).coerceIn(0f, 1.5f)
        sbWeight.progress = (savedWeight * 20).toInt()
        tvWeight.text = String.format("权重 %.2f", savedWeight)
        sbWeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val w = progress * 0.05f
                tvWeight.text = String.format("权重 %.2f", w)
                Prefs.setFaceWeight(this@OverlayService, w)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Populate Face LoRA Spinner
        fun bindFaceSpinner(items: List<FaceItem>) {
            val entries = mutableListOf(
                FaceItem("", "随机人脸 LoRA", ""),
                FaceItem("none", "不使用人脸 LoRA", "")
            )
            entries.addAll(items)
            val labels = entries.map { it.label }
            spFaceLora.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            val savedFace = Prefs.getFaceLora(this)
            val idx = entries.indexOfFirst { it.file == savedFace }.coerceAtLeast(0)
            spFaceLora.setSelection(idx)
            spFaceLora.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val chosen = entries[pos]
                    Prefs.setFaceLora(this@OverlayService, chosen.file)
                    if (chosen.previewUrl.isBlank()) {
                        ivFaceThumb.setImageDrawable(null)
                    } else {
                        val base = Prefs.getServerUrl(this@OverlayService)
                        ioExecutor.execute {
                            val bmp = ApiClient.fetchPreviewBitmap(base, chosen.previewUrl)
                            mainHandler.post { ivFaceThumb.setImageBitmap(bmp) }
                        }
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        bindFaceSpinner(faces)
        val serverUrl = Prefs.getServerUrl(this)
        if (faces.isEmpty() && serverUrl.isNotBlank()) {
            ioExecutor.execute {
                try {
                    val fetched = ApiClient.fetchFaces(serverUrl)
                    faces = fetched
                    mainHandler.post { bindFaceSpinner(fetched) }
                } catch (_: Exception) {
                }
            }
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
            val faceFile = Prefs.getFaceLora(this)
            val weight = Prefs.getFaceWeight(this)

            generating = true
            btnGenerate.isEnabled = false
            btnRegenerate.isEnabled = false
            tvStatus.text = "正在提交电脑端 ComfyUI 生成…"

            ioExecutor.execute {
                try {
                    val res = ApiClient.generate(base, excerpt, plan, faceFile, weight)
                    latestImageBytes = res.bytes
                    mainHandler.post {
                        ivResult.setImageBitmap(res.bitmap)
                        ivResult.visibility = View.VISIBLE
                        rowActions.visibility = View.VISIBLE
                        tvStatus.text = "生成完成（${res.elapsed}s · ${res.faceLora} ×${String.format("%.2f", weight)}）"
                        generating = false
                        btnGenerate.isEnabled = true
                        btnRegenerate.isEnabled = true
                    }
                } catch (e: Exception) {
                    mainHandler.post {
                        tvStatus.text = "失败：${e.message}"
                        generating = false
                        btnGenerate.isEnabled = true
                        btnRegenerate.isEnabled = true
                    }
                }
            }
        }

        btnGenerate.setOnClickListener { triggerGenerate() }
        btnRegenerate.setOnClickListener { triggerGenerate() }
        btnCollapse.setOnClickListener { removePanel() }
        btnPasteClip.setOnClickListener {
            val clip = readClipboardText()
            if (clip.isNotBlank()) {
                etExcerpt.setText(clip)
                tvStatus.text = "已贴入剪贴板正文"
            } else {
                tvStatus.text = "剪贴板为空"
            }
        }
        btnSaveAlbum.setOnClickListener {
            val bytes = latestImageBytes ?: return@setOnClickListener
            val ok = saveJpegToGallery(bytes)
            Toast.makeText(this, if (ok) "已保存到相册 NovelSnap" else "保存失败", Toast.LENGTH_SHORT).show()
        }

        wm.addView(view, params)
        panelView = view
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
