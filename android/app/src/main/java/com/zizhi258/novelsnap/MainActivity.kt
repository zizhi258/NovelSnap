package com.zizhi258.novelsnap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()

    private lateinit var etServerUrl: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvTopBadge: TextView
    private lateinit var tvPermOverlayState: TextView
    private lateinit var tvMainSelectedFace: TextView
    private lateinit var tvMainWeight: TextView
    private lateinit var sbMainWeight: SeekBar
    private lateinit var tvMainFacesHint: TextView
    private lateinit var chipMainPlanFast: TextView
    private lateinit var chipMainPlanDetail: TextView
    private lateinit var tvMainTemplateDesc: TextView
    private lateinit var faceAdapter: FaceGridAdapter
    private lateinit var quickWeightViews: List<Pair<Float, TextView>>
    private lateinit var templateViews: List<Triple<String, String, TextView>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etServerUrl = findViewById(R.id.etServerUrl)
        tvStatus = findViewById(R.id.tvStatus)
        tvTopBadge = findViewById(R.id.tvTopBadge)
        tvPermOverlayState = findViewById(R.id.tvPermOverlayState)
        tvMainSelectedFace = findViewById(R.id.tvMainSelectedFace)
        tvMainWeight = findViewById(R.id.tvMainWeight)
        sbMainWeight = findViewById(R.id.sbMainWeight)
        tvMainFacesHint = findViewById(R.id.tvMainFacesHint)
        chipMainPlanFast = findViewById(R.id.chipMainPlanFast)
        chipMainPlanDetail = findViewById(R.id.chipMainPlanDetail)
        tvMainTemplateDesc = findViewById(R.id.tvMainTemplateDesc)

        quickWeightViews = listOf(
            0.5f to findViewById(R.id.qwMain05),
            0.7f to findViewById(R.id.qwMain07),
            0.85f to findViewById(R.id.qwMain085),
            1.0f to findViewById(R.id.qwMain10),
        )
        templateViews = listOf(
            Triple("standard", "标准剧情（柏宝绘默认：唯一景别 + 忠于正文 + 精细补全）", findViewById(R.id.tplMainStandard)),
            Triple("cinematic", "电影镜头（柏宝绘内置：机位纵深 + 戏剧光影 + 根治站桩）", findViewById(R.id.tplMainCinematic)),
            Triple("nsfw", "涩图特化（柏宝绘内置：半褪遮掩 + 失态神态 + 反委婉化）", findViewById(R.id.tplMainNsfw)),
            Triple("pov_allure", "POV 暧昧（第一人称近距互动 + 眼神拉扯 + 冷白皮精修）", findViewById(R.id.tplMainPov)),
        )

        etServerUrl.setText(Prefs.getServerUrl(this))

        val rvFaces = findViewById<RecyclerView>(R.id.rvMainFaces)
        rvFaces.layoutManager = GridLayoutManager(this, 3)
        faceAdapter = FaceGridAdapter(
            baseUrlProvider = { Prefs.getServerUrl(this) },
            onSelect = { item ->
                Prefs.setFaceLora(this, item.file)
                refreshSummary()
                Toast.makeText(this, "已设为默认：${item.label}", Toast.LENGTH_SHORT).show()
            },
        )
        rvFaces.adapter = faceAdapter

        bindActions()
        refreshPlanChips()
        refreshTemplateChips()
        refreshWeightUi(Prefs.getFaceWeight(this))
        refreshSummary()
        refreshOverlayPermissionBadge()

        // 若已保存非默认空地址，自动静默同步一次状态与 27 张人脸图鉴
        val saved = Prefs.getServerUrl(this)
        if (saved.isNotBlank()) {
            testAndLoadFaces(saved, silentError = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshOverlayPermissionBadge()
        refreshPlanChips()
        refreshTemplateChips()
        refreshWeightUi(Prefs.getFaceWeight(this))
        faceAdapter.setSelected(Prefs.getFaceLora(this))
        refreshSummary()
    }

    private fun bindActions() {
        findViewById<View>(R.id.btnSaveUrl).setOnClickListener {
            val url = etServerUrl.text.toString().trim().trimEnd('/')
            if (url.isEmpty()) {
                Toast.makeText(this, "请填写电脑局域网网关地址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.setServerUrl(this, url)
            Toast.makeText(this, "已保存网关地址", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnTestConnection).setOnClickListener {
            val url = etServerUrl.text.toString().trim().trimEnd('/')
            if (url.isEmpty()) {
                Toast.makeText(this, "请先填写网关地址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.setServerUrl(this, url)
            testAndLoadFaces(url, silentError = false)
        }

        findViewById<View>(R.id.rowPermOverlay).setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "全局悬浮窗权限已开启", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }

        findViewById<View>(R.id.rowOppoBattery).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }

        findViewById<View>(R.id.btnStartOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "请先授予全局悬浮窗权限", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return@setOnClickListener
            }
            requestNotificationIfNeeded()
            val intent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_SHOW_BUBBLE
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "全局悬浮球已开启，切去小说即可划词生图", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnStopOverlay).setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "已关闭悬浮球", Toast.LENGTH_SHORT).show()
        }

        chipMainPlanFast.setOnClickListener {
            Prefs.setPlan(this, "fast")
            refreshPlanChips()
        }

        chipMainPlanDetail.setOnClickListener {
            Prefs.setPlan(this, "detail")
            refreshPlanChips()
        }

        sbMainWeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val w = progress * 0.05f
                Prefs.setFaceWeight(this@MainActivity, w)
                refreshWeightUi(w, updateSeekBar = false)
                refreshSummary()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        for ((w, view) in quickWeightViews) {
            view.setOnClickListener {
                Prefs.setFaceWeight(this, w)
                refreshWeightUi(w)
                refreshSummary()
            }
        }

        for ((id, _, view) in templateViews) {
            view.setOnClickListener {
                Prefs.setTemplate(this, id)
                refreshTemplateChips()
            }
        }
    }

    private fun refreshTemplateChips() {
        val current = Prefs.getTemplate(this)
        for ((id, desc, tv) in templateViews) {
            val active = id == current
            tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
            tv.setTextColor(
                if (active) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
            )
            if (active) tvMainTemplateDesc.text = "当前模板：$desc"
        }
    }

    private fun testAndLoadFaces(url: String, silentError: Boolean) {
        tvStatus.text = "正在连接局域网网关并同步 27 张人脸图鉴…"
        ioExecutor.execute {
            try {
                val info = ApiClient.checkHealth(url)
                val faces = ApiClient.fetchFaces(url)
                BitmapCache.cachedFaces = faces
                runOnUiThread {
                    val comfy = if (info.comfyReady) "ComfyUI 就绪" else "ComfyUI 未开"
                    val llm = if (info.llmEnabled) "LLM 润色开" else "直出模式"
                    tvTopBadge.text = if (info.comfyReady) "● 已连接 · ${faces.size} 脸" else "● 网关在线"
                    tvTopBadge.setTextColor(
                        ContextCompat.getColor(
                            this,
                            if (info.comfyReady) R.color.ns_ok else R.color.ns_warn
                        )
                    )
                    tvStatus.text = "连接成功 · $comfy · 已同步 ${faces.size} 张人脸预览 · $llm"
                    tvMainFacesHint.text = "点击任意美少女卡片设为默认人脸（悬浮窗里也可随时切换）"
                    faceAdapter.submit(buildGridItems(faces), Prefs.getFaceLora(this))
                    refreshSummary()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvTopBadge.text = "未连接"
                    tvTopBadge.setTextColor(ContextCompat.getColor(this, R.color.ns_text_secondary))
                    if (!silentError) {
                        tvStatus.text = "连接失败：${e.message}（请确认手机与电脑同 Wi-Fi 且电脑已启动 start_server.ps1）"
                    }
                }
            }
        }
    }

    private fun buildGridItems(faces: List<FaceItem>): List<FaceItem> {
        val list = mutableListOf(
            FaceItem("", "随机人脸", "", "按种子随机"),
            FaceItem("none", "不使用", "", "纯底模"),
        )
        list.addAll(faces)
        return list
    }

    private fun refreshOverlayPermissionBadge() {
        val granted = Settings.canDrawOverlays(this)
        if (granted) {
            tvPermOverlayState.text = "已开启"
            tvPermOverlayState.setBackgroundResource(R.drawable.bg_chip)
            tvPermOverlayState.setTextColor(ContextCompat.getColor(this, R.color.ns_ok))
        } else {
            tvPermOverlayState.text = "去开启"
            tvPermOverlayState.setBackgroundResource(R.drawable.bg_chip_active)
            tvPermOverlayState.setTextColor(0xFFFFFFFF.toInt())
        }
    }

    private fun refreshPlanChips() {
        val fast = Prefs.getPlan(this) != "detail"
        chipMainPlanFast.setBackgroundResource(if (fast) R.drawable.bg_chip_active else R.drawable.bg_chip)
        chipMainPlanFast.setTextColor(
            if (fast) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
        )
        chipMainPlanDetail.setBackgroundResource(if (!fast) R.drawable.bg_chip_active else R.drawable.bg_chip)
        chipMainPlanDetail.setTextColor(
            if (!fast) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
        )
    }

    private fun refreshWeightUi(weight: Float, updateSeekBar: Boolean = true) {
        val w = weight.coerceIn(0f, 1.5f)
        tvMainWeight.text = String.format("权重 %.2f", w)
        if (updateSeekBar) sbMainWeight.progress = (w * 20).toInt()
        for ((preset, tv) in quickWeightViews) {
            val active = abs(preset - w) < 0.01f
            tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
            tv.setTextColor(
                if (active) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this, R.color.ns_text_secondary)
            )
        }
    }

    private fun refreshSummary() {
        val file = Prefs.getFaceLora(this)
        val weight = Prefs.getFaceWeight(this)
        val label = when (file) {
            "" -> "随机人脸"
            "none" -> "不使用人脸"
            else -> BitmapCache.cachedFaces.firstOrNull { it.file.equals(file, true) }?.label
                ?: file.removeSuffix(".safetensors")
        }
        tvMainSelectedFace.text = if (file == "none") label else String.format("%s · ×%.2f", label, weight)
    }

    private fun requestNotificationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdownNow()
    }
}
