# 代码审查：MapToolbar.java

- **审查日期**：2026-12-01
- **审查工具**：Gemini
- **审查范围**：地图工具栏窄窗口收纳逻辑、测量高度一致性与窗口缩小瞬态跳变防护
- **问题总数**：1 个（🔴 0 / 🟠 1 / 🟡 0 / 🟢 0）

### ISSUE-MAPTOOLBAR-001：未覆写 `computePrefHeight` 导致窄窗口缩小时工具栏出现单帧双行换行高度跳变

- **严重程度**：🟠 高
- **类别**：UI 健壮性
- **文件**：`app/src/main/java/com/mcworldexplorer/ui/MapToolbar.java`
- **行号**：27–45（审查时快照）
- **状态**：已修复

**问题描述**：
`MapToolbar` 仅在 `layoutChildren()` 中将超宽时的「资源与插件…」按钮隐藏并压缩维度下拉框宽度，但未覆写 `computePrefHeight(double forWidth)`。当窗口沿水平方向缩窄跨过折叠阈值时，父容器 `VBox` 在布局前先按 `FlowPane.computePrefHeight(forWidth)` 测量高度，由于此时 `resources` 仍处于 `visible = true` 且 `dimension` 仍为展开宽度，测量返回两行换行高度，导致下方地图区域下移并在下一脉冲布局收纳后再弹回，造成画面闪烁。

**当前代码**（审查时快照）：
```java
@Override
protected void layoutChildren() {
    if (resources != null) {
        double fullWidth = snappedLeftInset() + snappedRightInset();
        for (Node control : getChildren()) {
            fullWidth += snapSizeX(control.prefWidth(-1));
        }
        fullWidth += (getChildren().size() - 1) * snapSpaceX(getHgap());
        fullWidth += snapSizeX(expandedDimensionWidth) - snapSizeX(dimension.getPrefWidth());
        boolean fits = fullWidth <= getWidth();
        if (!fits && resources.isFocused()) tools.requestFocus();
        resources.setVisible(fits);
        double compactWidth = fullWidth - snapSizeX(resources.prefWidth(-1)) - snapSpaceX(getHgap());
        double shortage = Math.max(0, compactWidth - getWidth());
        dimension.setPrefWidth(Math.max(dimension.getMinWidth(), expandedDimensionWidth - Math.ceil(shortage)));
    }
    super.layoutChildren();
}
```

**问题分析**：
JavaFX 容器的测量阶段先于 `layoutChildren()` 执行，且测量方法不应改变节点属性。未覆写 `computePrefHeight(double)` 会让父级 `VBox` 先分配 2 行高度，再于后续脉冲回退到 1 行高度，触发 `MapViewport` 高度与画布尺寸往复重排与重绘闪动；同时无条件调用 `setVisible` 与 `setPrefWidth` 也会在宽高未变化时重复标记布局脏状态。

**建议修改**：
覆写 `computePrefHeight(double forWidth)`，在不修改节点属性的前提下提前按目标宽度估算折叠与压缩后是否保持单行并返回对应单行高度；并在 `layoutChildren()` 中仅在值确实发生变化时再更新 `resources.setVisible(...)` 与 `dimension.setPrefWidth(...)`。

**影响范围**：
桌面端主窗口在折叠临界宽度附近横向拖拽缩小时工具栏与二维地图视口的视觉稳定性。

- **解决日期**：2026-12-01
- **实际修改**：在 `MapToolbar` 新增 `computePrefHeight(double)` 预测单行高度（抽离 `measureFullWidth()` 与 `singleRowHeight(boolean)`），并在 `layoutChildren()` 为状态变更增加相等性保护。
- **验证证据**：`ModalOverlayContractTest.mapToolbarPrefHeightStaysSingleRowAcrossCollapseThreshold` 与全量 `:mc-world-explorer-app:test` 验证通过。
