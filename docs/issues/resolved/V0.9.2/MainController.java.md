# 代码审查：MainController.java

- **审查日期**：2026-12-06
- **审查工具**：Gemini
- **审查范围**：便携版首次启动旧版数据导入弹窗检测时机与后台静默更新检查的并发顺序
- **问题总数**：1 个（🔴 0 / 🟠 1 / 🟡 0 / 🟢 0）

### ISSUE-CONTROLLER-018：便携版首次启动时静默更新检查抢先写入配置导致吞掉旧版数据导入弹窗

- **严重程度**：🟠 高
- **类别**：并发 / UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/MainController.java`（联动 `sdk/src/main/java/com/mcworldexplorer/storage/PortableSettings.java`）
- **行号**：419–429（`MainController.java`）；131–142（`PortableSettings.java`）（审查时快照）
- **状态**：已修复

**问题描述**：
`MainController.initialize()` 将 `portableSettings.shouldShowFirstRunImport()` 延后到 `Platform.runLater(...)` 中执行，同时在下一行立刻启动后台线程 `startSilentUpdateCheckIfDue()`。便携版全新目录首次启动时，JavaFX 主线程尚未完成首帧样式与字体初始化，后台线程便已收到线上版本响应并调用 `portableSettings.saveLastUpdateCheckEpochMs(now)` 抢先创建 `config/settings.properties`（仅含 `last_update_check_epoch_ms`）。随后 `Platform.runLater` 执行 `shouldShowFirstRunImport()` 时见文件已存在且无 `first_run_completed=false` 直接返回 `false`，导致首启「导入旧版数据」弹窗静默失效。

**当前代码**（审查时快照）：
```java
        Platform.runLater(() -> {
            try {
                if (portableSettings.shouldShowFirstRunImport()) {
                    showFirstRunImportModal();
                }
            } catch (IOException e) {
                LOGGER.debug("Skipping first-run import check due to I/O error", e);
            }
        });
        startSilentUpdateCheckIfDue();
```

**问题分析**：
1. 首启判定与后台配置写入存在竞态窗口，在正常联网环境下极易复现；
2. 在用户尚未决定是否导入旧版配置前即发起联网更新检查，也会绕过旧版目录中可能存在的 `check_updates_on_startup=false` 用户偏好；
3. `PortableSettings.shouldShowFirstRunImport(Path)` 未区分“仅写入了后台更新时间戳”与“包含真实用户设置的老版目录”。

**建议修改**：
在 `MainController.initialize()` 中于启动后台线程前同步执行 `shouldShowFirstRunImport()` 判定，若需展示首启导入弹窗则延后至用户跳过或完成导入后再启动 `startSilentUpdateCheckIfDue()`；同时在 `PortableSettings.shouldShowFirstRunImport(Path)` 中加固判定：当配置文件存在且未标记 `first_run_completed` 时，若全部键仅限 `last_update_check_epoch_ms`（无任何用户偏好键）仍视为首次启动。

**影响范围**：
所有全新解压运行的 Windows 便携版在联网环境下的首次启动旧版数据迁移引导流程。

- **解决日期**：2026-12-06
- **实际修改**：修改 `MainController.initialize()` 与 `showFirstRunImportModal(Runnable)` 同步判定首启状态并将后台静默更新检查延后至首启导入卡片关闭后触发；在 `PortableSettings.shouldShowFirstRunImport(Path)` 中放行仅含 `last_update_check_epoch_ms` 的配置文件（保留已有用户偏好旧版目录返回 `false` 的兼容性），并在 `LegacyDataImporterTest` 补充覆盖该边界的回归断言。
- **验证证据**：`LegacyDataImporterTest.detectsFirstRunOnlyForFreshPortableDirectories`、双模块离线全量门禁与全新解压 Windows 便携包实机复核全部通过。
