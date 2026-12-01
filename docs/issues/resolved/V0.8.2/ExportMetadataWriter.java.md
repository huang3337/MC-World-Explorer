# 代码审查：ExportMetadataWriter.java

- **审查日期**：2026-12-01
- **审查工具**：Gemini
- **审查范围**：导出元数据 sidecar（`*.export.json`）路径隐私边界、坐标系偏移与统计字段溢出防护
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-EXPMETA-001：大选区聚合警告总数使用 `int` 存在溢出风险

- **严重程度**：🟡 中
- **类别**：安全性 / 数据健壮性
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/ExportMetadataWriter.java`
- **行号**：191–222（审查时快照）
- **状态**：已修复

**问题描述**：
`buildStatistics` 与 `buildWarningsSummary` 初版采用 `int` 累加 `MeshWarning.occurrences()`。当大选区同时存在大量降级/缺失提示（或在多次聚合后总数接近或超过 `Integer.MAX_VALUE`）时，`int` 加法可能静默回绕为负数。

**当前代码**（审查时快照）：
```java
int warningTotal = 0;
for (MeshWarning warning : scene.warnings()) {
    warningTotal += warning.occurrences();
}
```

**问题分析**：
虽然单个 `MeshWarning.occurrences()` 合法性受构造器校验为正整数，但跨区块、跨批次数百万次出现的警告在累加时可能超出 32 位有符号整数上限，改用 `long` 累加与 `Map<String, Long>` 可避免静默溢出同时保持 JSON 数值格式不变。

**建议修改**：
将 `warningTotal` 与 `buildWarningsSummary` 聚合值类型提升为 `long` / `Long::sum`。

**影响范围**：
开启 `writeMetadataSidecar` 时导出的 `*.export.json` 统计准确性。

- **解决日期**：2026-12-01
- **实际修改**：将 `buildStatistics` 中 `warningTotal` 改为 `long`，`buildWarningsSummary` 改为 `Map<String, Long>` 并使用 `Long::sum`。
- **验证证据**：`SceneExportAbstractionTest` 与 `:mc-world-explorer-sdk:test` 全量通过。
