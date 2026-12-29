# NovelSnap · Android 全局划词配图悬浮窗

在手机上看小说（番茄、起点、微信读书、浏览器、SillyTavern 等任意 App）时，**长按划词选中一段正文**，即可通过系统划词菜单或全局悬浮球，**不跳出当前阅读页面**直接浮出画板，调用局域网内电脑上的 **ComfyUI（Krea 2 + 27 张人脸 LoRA 库）** 秒速生成高质感插图。

---

## 核心特性

1. **双触发方式（Android / OPPO ColorOS 友好）**
   - **系统划词直达（`ACTION_PROCESS_TEXT`）**：在任意文本界面长按选中小说段落 → 点菜单里的 **「划词生图」** → 直接弹出半透明悬浮面板，不切换 App。
   - **全局悬浮球（`SYSTEM_ALERT_WINDOW`）**：屏幕边缘常驻半透明可拖动小圆球；遇到禁用了系统划词菜单的阅读器，复制正文后点一下悬浮球即可展开生成。
2. **出图前自由选脸 & 调权重**
   - 自动拉取电脑端人脸 LoRA 预览库（27 张权重 `1.0` 预览图），生成前可随时选脸、滑块调权重（默认 `0.7`）、切换 **方案 B（细节拉满）** / **方案 A（极速 VSR）**。
3. **可选 LLM 自动转画面描述**
   - 电脑端网关支持配置任意 OpenAI 兼容 API（如本地模型或云端快模型），把小说里的对话和心理描写自动提炼成「冷白皮幼态精修」自然语言画面描述；未配置时自动拼接固定质感模板直接交给 Krea 2。
4. **云端自动打包 APK**
   - 内置 `.github/workflows/build-android.yml`，推送代码后 GitHub Actions 自动编译产出可安装的 `NovelSnap-debug.apk`，本机无需安装 Android Studio。

---

## 目录结构

```text
NovelSnap/
├── server/                 # 电脑端局域网网关（纯 Python 标准库 + Pillow）
│   ├── app.py              # REST API：/api/health, /api/faces, /api/generate, /api/preview/*
│   ├── config.example.json # 配置文件模板
│   └── start_server.ps1    # Windows 一键启动并显示局域网 IP
├── workflows/              # 内置 Krea 2 竖图定稿工作流（方案 B / 方案 A）
├── android/                # Android 原生工程（Kotlin + Material 3 + 全局悬浮窗）
└── .github/workflows/      # GitHub Actions 自动编译 Android APK
```

---

## 快速开始

### 1. 启动电脑端网关
1. 确保本机 ComfyUI 已启动并监听 `http://127.0.0.1:8188`。
2. （可选）复制 `server/config.example.json` 为 `server/config.json`，按需填入 LLM 润色接口。
3. 运行：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\server\start_server.ps1
   ```
   终端会输出本机局域网地址（例如 `http://192.168.1.105:8765`）。

### 2. 在 OPPO 手机上安装与授权
1. 从 GitHub Actions 的最新构建产物下载 `NovelSnap-debug.apk` 安装到 OPPO 手机。
2. 打开 **NovelSnap**：
   - 填入电脑局域网地址（如 `http://192.168.1.105:8765`），点 **「测试连接」**。
   - 授权 **「显示在其他应用上层（悬浮窗）」**。
   - **OPPO ColorOS 建议额外开启**（防后台杀悬浮球）：
     - `设置 → 应用 → 应用管理 → NovelSnap → 耗电管理 → 允许完全后台行为`
     - `设置 → 应用 → 自启动 → 开启 NovelSnap`
3. 点 **「开启全局悬浮球」**，然后回到小说 App 划词或复制文本即可体验！
