package com.zizhi258.novelsnap

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * 透明无界面 Activity：
 * 1. 承接系统全局划词菜单（ACTION_PROCESS_TEXT）；
 * 2. 承接 Legado 字典规则或外部快捷跳转 DeepLink（novelsnap://snap?text=...）。
 * 拿到小说片段后立即拉起 OverlayService 在原阅读页上方弹出悬浮生图面板，自身瞬间 finish。
 */
class ProcessTextActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val selectedText = when (intent?.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                (uri?.getQueryParameter("text") ?: uri?.getQueryParameter("q")).orEmpty().trim()
            }
            else -> intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim().orEmpty()
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先给 NovelSnap 授予悬浮窗权限", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            finish()
            return
        }

        val serviceIntent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_OPEN_WITH_TEXT
            putExtra(OverlayService.EXTRA_TEXT, selectedText)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        finish()
    }
}
