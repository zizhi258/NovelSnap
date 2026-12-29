package com.zizhi258.novelsnap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val etServerUrl = findViewById<EditText>(R.id.etServerUrl)
        val tvStatus = findViewById<TextView>(R.id.tvStatus)

        etServerUrl.setText(Prefs.getServerUrl(this))

        findViewById<Button>(R.id.btnSaveUrl).setOnClickListener {
            val url = etServerUrl.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "请填写电脑局域网网关地址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.setServerUrl(this, url)
            Toast.makeText(this, "已保存网关地址", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTestConnection).setOnClickListener {
            val url = etServerUrl.text.toString().trim().trimEnd('/')
            Prefs.setServerUrl(this, url)
            tvStatus.text = "状态：连接测试中…"
            ioExecutor.execute {
                try {
                    val info = ApiClient.checkHealth(url)
                    runOnUiThread {
                        val comfy = if (info.comfyReady) "ComfyUI 已就绪" else "ComfyUI 未启动"
                        val llm = if (info.llmEnabled) "LLM 润色已开" else "直连模式"
                        tvStatus.text = "状态：连接成功 · $comfy · ${info.facesCount} 张人脸 · $llm"
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        tvStatus.text = "状态：连接失败（${e.message}）"
                    }
                }
            }
        }

        findViewById<Button>(R.id.btnGrantOverlay).setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "已拥有全局悬浮窗权限", Toast.LENGTH_SHORT).show()
            } else {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        findViewById<Button>(R.id.btnOppoBattery).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener {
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
            Toast.makeText(this, "全局悬浮球已开启", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnStopOverlay).setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            Toast.makeText(this, "已关闭悬浮球", Toast.LENGTH_SHORT).show()
        }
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
