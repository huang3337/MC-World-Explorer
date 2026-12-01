# 代码审查：WavefrontObjExporter.java

- **审查日期**：2026-12-01
- **审查工具**：Gemini
- **审查范围**：导出公共抽象接口接入、三种原点偏移精度与临时文件事务清理
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 0 / 🟢 1）

### ISSUE-OBJEXP-002：`ANCHOR`/`CENTERED` 坐标平移通过 `worldOrigin + (-anchor)` 浮点绕算可能在大坐标下损失精度

- **严重程度**：🟢 低
- **类别**：代码质量 / 数值精度
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/WavefrontObjExporter.java`
- **行号**：410–415（审查时快照）
- **状态**：已修复

**问题描述**：
初版 `writeObj` 直接使用 `chunk.worldOriginX() + originOffset.x()` 计算顶点平移，其中 `originOffset.x()` 为 `-(scene.anchorWorldX() + ...)`。在千万级极端世界坐标下，先转为 `double` 再相加可能损失 `long` 整数差值的精确度；改为对 `ANCHOR` 与 `CENTERED` 先执行整数 `long` 相减 `(double) (chunk.worldOriginX() - scene.anchorWorldX())` 后再减包围盒中心，可与 `0.8.1` 原逻辑保持完全一致的精确差值。

**当前代码**（审查时快照）：
```java
double offsetX = chunk.worldOriginX() + originOffset.x();
double offsetY = originOffset.y();
double offsetZ = chunk.worldOriginZ() + originOffset.z();
```

**问题分析**：
`chunk.worldOriginX()` 与 `scene.anchorWorldX()` 均为 `long`，在选区相对锚点较近但世界坐标极大时，整数相减结果通常在几百格以内，先做 `long` 减法再转 `double` 可彻底消除大坐标相消误差。

**建议修改**：
向 `writeObj` 直接传入 `ExportOriginMode`，对 `ANCHOR` 与 `CENTERED` 显式执行 `(double) (chunk.worldOriginX() - scene.anchorWorldX())` 整数差值计算。

**影响范围**：
远距离存档选区在 `ANCHOR` 与 `CENTERED` 原点模式下的 OBJ 顶点坐标精度。

- **解决日期**：2026-12-01
- **实际修改**：修改 `writeObj` 签名接收 `ExportOriginMode`，按模式分别以精确 `long` 差值或世界坐标计算 `offsetX/Y/Z`。
- **验证证据**：`SceneExportAbstractionTest.originModesTransformVerticesAndComputeExactOriginOffset` 与 `WavefrontObjExporterTest` 全量通过。
