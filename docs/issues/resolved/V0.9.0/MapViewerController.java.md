# 代码审查：MapViewerController.java

- **审查日期**：2026-12-04
- **审查工具**：Gemini
- **审查范围**：二维地图与三维预览协调、已加载区域列表忙碌态守卫、3D 视口重定位与导出弹窗入口
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-MAPVIEW-010：“已加载区域”列表与重定位失败路径存在忙碌态状态不一致风险

- **严重程度**：🟡 中
- **类别**：UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/MapViewerController.java`
- **行号**：917–962、1140、1191–1252、1354–1385、1522–1535、1863–1895（审查时快照）
- **状态**：已修复

**问题描述**：
1. `updateViewerAreaList`、`setViewerTaskUi`、`reopenViewerArea` 与 `removeViewerAreas` 仅以 `viewerTaskRunning`（或再加 `cacheMaintenanceInProgress`）控制“已加载区域”列表按钮禁用态与回调守卫，未覆盖 `viewerResourceLookup != null`、`pluginOperationRunning()` 与 `shuttingDown`，且在资源查找、插件操作和缓存清理状态切换时未刷新区域列表禁用态；同时 `modelPluginLibrary` 守卫未包含后台 3D 导出运行态 `sceneExportRunning()`，导出期间存在并发变更插件进程的风险。
2. `handleViewerRelocateRequest` 先将 3D 窗口 HUD 置为加载状态，再调用 `startViewerTask(true)`；若因需重启插件进程之外的原因未真正启动预览任务，HUD 将停留在“正在准备重定位…”状态。

**当前代码**（审查时快照）：
```java
private void updateViewerAreaList(List<ViewerCachedArea> areas) {
    ...
    viewerAreaList.setAreas(areas, viewerProfile, viewerTaskRunning);
}

private void reopenViewerArea(ViewerCachedArea area) {
    if (world == null || dimension == null || viewerTaskRunning || cacheMaintenanceInProgress
            || !area.key().world().equals(world.getFolderPath().toAbsolutePath().normalize())
            || !area.key().dimensionId().equals(dimension.id())
            || !viewerProfile.allows(area.key().target())) return;
    ...
}
```

**问题分析**：
在资源查找、缓存清理或模型插件操作执行期间，若用户在已加载区域面板点击“重新打开”、“导出…”或“删除”，可能与后台资源切换、缓存清理或插件重启并发竞争，导致使用过期资源配置或触发不可预期状态；而重定位被拒绝未复位 HUD 会造成界面卡在加载提示。

**建议修改**：
抽取统一状态守卫 `viewerAreasBusy()` 与列表刷新辅助方法 `refreshViewerAreaBusyState()`，在状态变化节点同步刷新面板并应用于所有回调入口；在 `handleViewerRelocateRequest` 调用 `startViewerTask(true)` 后补充未启动时的 HUD 复位兜底；同时在 `ViewerAreaList.setAreas` 中增加空集合与空档位防御。

**影响范围**：
桌面端“已加载区域”叠加面板交互与 3D 视口重定位状态一致性。

- **解决日期**：2026-12-04
- **实际修改**：在 `MapViewerController.java` 新增 `viewerAreasBusy()`、`sceneExportRunning()` 与 `refreshViewerAreaBusyState()`，统一守卫 `reopenViewerArea`、`removeViewerAreas`、`exportViewerArea`、`openSceneExportDialog` 及 `modelPluginLibrary` 操作入口（含 `ModelPluginLibraryController.recover(...)` 恢复失败显式回调），在 `acceptPluginLibrarySnapshot(...)` 同步处理空闲导出弹窗规则更新或重置，并在 `refreshResourceSettings()`、`cancelViewerResourceLookup()`、`startViewerResourceLookup(...)` 与 `setViewerTaskUi(...)` 中同步刷新区域列表忙碌态；补充 `handleViewerRelocateRequest(...)` 的 HUD 状态兜底复位；同步加固 `ViewerAreaList.setAreas(...)` 参数空安全处理。
- **验证证据**：`:mc-world-explorer-app:test` 全量通过。
