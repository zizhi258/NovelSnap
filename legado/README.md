# Legado（阅读 3.0）专属一键划词生图配置

在 Legado 里长按选词时，如果系统扩展菜单里塞满了 ChatGPT、翻译、词典等杂项，推荐按下面 2 步直接把 **NovelSnap** 置顶到干净的字典按钮里：

1. **导入规则**：
   - 打开 Legado → **我的 → 字典规则 → 右上角 `⋮` → 本地导入 / 粘贴导入** `NovelSnap_Legado_DictRules.json`：
     - **`绘·NovelSnap悬浮窗`**（`novelsnap://snap?text={{key}}`）：点一下直接拉起 NovelSnap 全局悬浮画板并自动填入所选小说正文（无需再改 IP）。
     - **`绘·网页快绘`**（`http://<你的电脑局域网IP>:8765/legado?q={{key}}`）：把 `192.168.1.100` 改成 `start_server.ps1` 显示的电脑 IP，点一下直接在 Legado 查词浮窗里选 27 脸、调权重、切模板并出图！
2. **清理多余的 ChatGPT / 翻译菜单**：
   - 在 Legado 阅读页长按选词后，点击「字典」按钮就能直接看到置顶的 **「绘·NovelSnap悬浮窗」**，完全不用去翻后面那一大排系统扩展菜单！
   - 或者在 Legado 里选词点最左边的 **「复制」**，再轻点屏幕边缘的 **NovelSnap 悬浮球**（v0.2.2 已修复 Android 10+ / ColorOS 焦点读取剪贴板，点球即可自动填入刚复制的小说正文）。
