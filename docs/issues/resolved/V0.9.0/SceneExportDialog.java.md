# 代码审查：SceneExportDialog.java

- **审查日期**：2026-12-04
- **审查工具**：Gemini
- **审查范围**：桌面端 3D 场景异步导出配置弹窗、参数校验、生命周期与上下文一致性
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-SCENEEXPORT-001：复用已打开的 3D 导出弹窗时未校验资源与插件规则上下文变化

- **严重程度**：🟡 中
- **类别**：UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/SceneExportDialog.java`
- **行号**：604–619（审查时快照）；`MapViewerController.java` 第 1880–1895 行
- **状态**：已修复

**问题描述**：
1. 非模态导出弹窗 `SceneExportDialog` 打开后，若用户在主窗口切换了客户端资源 JAR、实例目录或启用/停用了模型解析插件，再次对同一区块选区点击“导出…”时，控制器仅凭 `sceneExport.isSameTarget(target)` 即聚焦复用旧弹窗，导致后续导出沿用弹窗创建时固化的旧资源路径或旧插件规则。
2. 当外置模型解析插件子进程意外退出（`needsRestart() == true`）时，三维预览入口会先调用 `recoverForPreview(...)` 恢复进程再继续，而导出弹窗入口及其提交动作之前未对接该恢复前置守卫，也未在导出期间阻塞插件库切换操作。

**当前代码**（审查时快照）：
```java
boolean isSameTarget(ChunkRectangle other) {
    return target.equals(other);
}
```

**问题分析**：
`SceneExportDialog` 以非模态方式持有 `resourcePath`、`resourceInstance` 与 `modelRules` 快照。仅校验选区坐标一致会在同一选区变更贴图模式或解析插件后仍输出旧资源上下文的结果，只有正在执行导出任务期间才应锁定聚焦同选区弹窗，空闲时一旦资源或规则指纹发生变化应重建弹窗；同时，弹窗打开前与点击“开始导出”前若发现外置插件进程需要恢复，应先恢复并刷新 `modelRules` 引用，避免使用已断开的旧插件进程句柄。

**建议修改**：
在 `SceneExportDialog` 增加 `isShowing()`、`isExporting()`、`updateModelRules(...)`、`RulesPreparer` 恢复准备回调、`onStateChanged` 状态通知及 `matchesContext(...)`（与静态无头测试方法 `matchesDialogContext(...)`），在 `MapViewerController.openSceneExportDialog(...)` 与导出点击前检查 `needsRestart()` 并恢复外置插件进程，仅在上下文完全一致或同选区导出中复用聚焦旧弹窗。

**影响范围**：
桌面端非模态 3D 导出弹窗与资源/插件切换联动场景。

- **解决日期**：2026-12-04
- **实际修改**：在 `SceneExportDialog.java` 新增 `isShowing()`、`isExporting()`、`updateModelRules(...)`、`RulesPreparer`、`onStateChanged`、`matchesContext(...)` 与 `matchesDialogContext(...)`；更新 `MapViewerController.openSceneExportDialog(...)` 的复用与插件进程恢复逻辑；在 `SceneExportDialogValidationTest` 新增规则指纹与资源上下文匹配断言。
- **验证证据**：`SceneExportDialogValidationTest` 与 `:mc-world-explorer-app:test` 全量通过。
