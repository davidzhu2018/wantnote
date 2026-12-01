# 想记（WantNote）Windows 桌面版基础架构与演进路线

> 状态：0.29.3 基础架构预备阶段（已建立独立桌面工程骨架、数据/同步协议契约与桌面端三栏 UI 原型；暂不产出 Windows 安装包）。

## 1. 技术选型与复用策略

- **UI 与运行时**：Kotlin + **Compose Multiplatform for Desktop (JVM 17)**。与 Android 端 Jetpack Compose 保持同一套声明式 UI 心智与主题/底纹 Canvas 渲染能力，后续可直接复用底纹绘制、Markdown 编解码、AI 服务与 WebDAV/S3 同步逻辑。
- **工程隔离**：Windows 工程独立位于仓库 `windows/` 目录（自带 `settings.gradle.kts` 与 `build.gradle.kts`），与 Android 根目录构建完全解耦，零侵入现有 Android CI 与 APK 打包流程。
- **分发形态（后续阶段）**：通过 Compose Desktop `nativeDistributions` + `jpackage` 生成原生 Windows `MSI` / `EXE` 安装包（自带精简 JRE，用户无需预先安装 Java）。

## 2. 目录结构规划

```text
windows/
├── settings.gradle.kts              # 独立桌面工程配置
├── build.gradle.kts                 # Kotlin JVM + Compose Desktop + Windows MSI/EXE 分发配置
├── gradle.properties                # 桌面端构建属性
└── src/main/kotlin/com/davidzhu/wantnote/desktop/
    ├── Main.kt                      # Compose Desktop 入口与三栏主界面骨架（左侧卡片盒 / 中间列表 / 右侧编辑器）
    ├── model/
    │   └── DesktopModels.kt         # 与 Android 端 Room/SyncSnapshot 字段对齐的笔记、卡片盒、标签、同步模型
    ├── storage/
    │   ├── WindowsAppPaths.kt       # 遵循 Windows 规范的 %APPDATA%\WantNote 与 %LOCALAPPDATA%\WantNote 路径管理
    │   └── DesktopNoteStore.kt      # 本地 Markdown + 索引存储接口与文件仓库基础实现
    └── sync/
        └── DesktopCloudSyncGateway.kt # 与 Android 端 wantnote/manifest.json 互通的 WebDAV/S3 增量同步契约
```

## 3. 与 Android 端 100% 数据互通协议

1. **云同步清单格式一致**：继续沿用远端 `wantnote/manifest.json` + `wantnote/media/` + `wantnote/fonts/` 目录结构，Windows 端与 Android 端通过同一套 WebDAV / S3 增量比对规则实现双向无缝同步。
2. **Markdown 与扩展语法一致**：共用标准 Markdown、双链 `[[笔记标题]]`、附件 `[[file:media/xxx|名称]]`、多图图集 ```` ```gallery ```` 与底纹标识 `builtin:01`–`builtin:35`。
3. **Windows 桌面目录规范**：
   - 笔记正文、索引、配置与附件：`%APPDATA%\WantNote\`（可配置自定义同步目录）
   - 临时缓存与日志：`%LOCALAPPDATA%\WantNote\cache\`

## 4. 后续迭代里程碑

- **Phase 1（已完成）**：建立 `windows/` 桌面工程骨架、数据模型、Windows 路径规范、本地存储与云同步契约、三栏主窗口原型。
- **Phase 2（下一步）**：抽离 Android 端纯 JVM 模块（`MarkdownCodec`、`SyncConflictResolver`、`WebDavClient`、`S3Client`、`AiService`）为共享库，打通 Windows 端真实 WebDAV/S3 增量同步与本地 SQLite 持久层。
- **Phase 3**：补齐桌面端全局快捷键（`Ctrl+N` 速记、`Ctrl+K` 全局搜索、`Ctrl+Shift+V` 剪藏）、系统托盘驻留、拖拽附件导入，并启用 Windows CI 自动产出 `WantNote-<version>-x64.msi` 安装包。
