# 代码审查：SceneExportDialog.java

- **审查日期**：2026-12-06
- **审查工具**：Gemini
- **审查范围**：桌面端 3D 导出弹窗的三轴 Block AABB 裁剪提示、坐标标注与动态内容高度自适应
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-SCENEEXPORT-002：切换粒度提示/进度条显隐时窗口高度未联动自适应且标题未区分区块与方块坐标

- **严重程度**：🟡 中
- **类别**：UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/SceneExportDialog.java`
- **行号**：182–191、213–223（审查时快照）
- **状态**：已修复

**问题描述**：
1. 弹窗仅监听 `statusLabel.textProperty()` 调用 `resizeToContent()`，未监听 `granularityHint` 的文本/可见性变化及 `progressBar.visibleProperty()`。当导出粒度在单行提示（`MERGED_SURFACE`）与三行长提示（`PER_BLOCK_NODES`）间切换时，`statusLabel` 文本保持不变，窗口不会重新计算高度，可能导致底部状态行或操作按钮被挤压。
2. 弹窗顶部 Header 仅以 `（X %d..%d, Z %d..%d）` 展示区块坐标，而下方精确三维方块裁剪（AABB）输入框预填的是方块世界坐标，未显式区分“区块”与“方块”单位，易引起用户输入混淆。

**当前代码**（审查时快照）：
```java
        dialog.setHeaderText(String.format(
                "%s · %s · %d × %d 区块（X %d..%d, Z %d..%d）",
                world.getLevelName(),
                dimension.displayName(),
                target.width(),
                target.depth(),
                target.minX(),
                target.maxX(),
                target.minZ(),
                target.maxZ()));
...
        statusLabel.textProperty().addListener((obs, before, after) -> resizeToContent());
```

**问题分析**：
切换导出粒度或开始/结束导出时内容高度动态增减，缺少对应的窗口重算监听会降低弹窗在不同 DPI 缩放下的可读性；Header 与 AABB 表单同时出现 X/Z 区间却未明确坐标单位，容易让使用者把区块坐标误填入方块裁剪范围并触发无交集报错。

**建议修改**：
提取静态无头可测方法 `formatHeaderText(...)` 同时清晰标注区块坐标与对应方块世界坐标范围（采用 `long` 运算防止千万级极端坐标溢出），并在 `granularityHint.textProperty()`、`granularityHint.visibleProperty()` 与 `progressBar.visibleProperty()` 绑定 `resizeToContent()`。

**影响范围**：
桌面端 3D 资产导出弹窗（`SceneExportDialog`）在所有维度、极端坐标及切换四档导出粒度时的布局稳定性与参数引导清晰度。

- **解决日期**：2026-12-06
- **实际修改**：新增 `SceneExportDialog.formatHeaderText(String, String, ChunkRectangle)` 同时显示区块坐标与方块世界坐标范围，并为 `granularityHint` 的文本/可见性属性及 `progressBar.visibleProperty()` 绑定 `resizeToContent()`。
- **验证证据**：`SceneExportDialogValidationTest.formatHeaderTextIncludesBothChunkAndBlockCoordinateRanges` 与全套 `:mc-world-explorer-app:test` 全部通过（有头桌面窗口目视交互复核仍留待交付前统一人工验收）。
