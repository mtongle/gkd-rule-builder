# GKD规则工坊（Android APK 工程）

包名：`com.tokay.gkdrulebuilder`  
应用名：`GKD规则工坊`  
依赖：零外部 Maven 依赖（仅使用 Android 原生 SDK + 离线 `assets/index.html`）

## 已内置功能
- `ACTION_SEND` 接收 GKD 分享来的快照 `.zip`，打开即导入
- 本地快照库持久化保存（应用私有目录）
- 可视化点选截图节点、父/子/重叠节点切换、智能属性推荐、实时命中数预览
- 多应用、多规则组 CRUD 与按包名自动合并
- 导出完整 `gkd.json5` 订阅（支持一键复制、`ExportFileProvider` 分享/唤起 GKD、保存到下载目录）
- 内置仅绑定 `127.0.0.1` 的回环订阅 HTTP 服务（`/gkd.json5`），方便 GKD 直接添加为远程订阅
- **GKD 直连抓取**：在「快照库」页粘贴 GKD「设置 → 高级设置 → 外部调用」的 Token（或整条 `am start-foreground-service ...` 命令），选择延迟后点击「切到目标界面并抓取」——应用会最小化、到点调用 `li.gkd.app.service.ExposeService` 的 `capture-snapshot` 抓取当前屏幕，再通过 GKD 的本地 HTTP 服务（默认 `127.0.0.1:8888`，未开启时可自动以 Token 启动）取回快照 JSON 与截图并直接导入。
  - 首次需授予「显示在其他应用上层」权限（切到目标界面后后台启动 GKD 服务所需）。
  - 若不愿自动开 HTTP 服务，可在 GKD 里手动开启后取消勾选「自动开启 GKD HTTP 服务」。

## 方式一：GitHub Actions 一键出 APK（推荐）
1. 在 GitHub 新建一个仓库（私有或公开均可），把本工程解压上传到仓库根目录。
2. 进入仓库的 **Actions** 页面，选择 **Build GKD规则工坊 APK** → 点击 **Run workflow**。
3. 等待约 1～2 分钟构建完成，在 **Artifacts** 下载 `GKD规则工坊-debug-apk` 解压得到可安装 APK。

## 方式二：Android Studio / 命令行
- 直接用 Android Studio 打开本目录，点击 Build → Build APK(s)。
- 或在装有 JDK 17 + Android SDK 的环境下运行：`gradle assembleDebug`。
