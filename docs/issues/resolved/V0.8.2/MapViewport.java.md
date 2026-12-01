# 代码审查：MapViewport.java

- **审查日期**：2026-12-01
- **审查工具**：Gemini
- **审查范围**：二维地图视口 `layoutChildren()` 中的画布尺寸同步与缩放/缩窗稳定性
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-VIEWPORT-004：`layoutChildren()` 无条件覆写 `Canvas` 尺寸导致同尺寸布局重绘闪烁

- **严重程度**：🟡 中
- **类别**：UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/MapViewport.java`
- **行号**：743–748（审查时快照）
- **状态**：已修复

**问题描述**：
`MapViewport.layoutChildren()` 每次触发布局时都会无条件调用 `canvas.setWidth(...)` 与 `canvas.setHeight(...)`。当同尺寸下仅因父容器或工具栏触发二次布局脉冲时，重复写入相同宽高会反复失效并重建 Prism 底层画布表面，加剧窗口缩放时的闪动。

**当前代码**（审查时快照）：
```java
@Override
protected void layoutChildren() {
    canvas.setWidth(Math.max(1, getWidth()));
    canvas.setHeight(Math.max(1, getHeight()));
    draw();
}
```

**问题分析**：
JavaFX `Canvas` 的宽高属性写入在硬件渲染管线下会触发渲染缓冲重配置；仅在目标尺寸与当前 `canvas.getWidth()` / `canvas.getHeight()` 确实不等时更新宽高，可避免无效缓冲重配置并降低重排抖动。

**建议修改**：
先计算 `targetWidth = Math.max(1, getWidth())` 与 `targetHeight = Math.max(1, getHeight())`，仅在尺寸变化时调用 `canvas.setWidth` / `canvas.setHeight`。

**影响范围**：
桌面端二维地图视口在窗口缩放、侧栏切换与布局脉冲期间的绘制稳定性。

- **解决日期**：2026-12-01
- **实际修改**：在 `MapViewport.layoutChildren()` 中为 `canvas.setWidth` 与 `canvas.setHeight` 增加宽高变化判断。
- **验证证据**：全量 `:mc-world-explorer-app:test` 与 `ModalOverlayContractTest.mapToolbarPrefHeightStaysSingleRowAcrossCollapseThreshold` 验证通过。
