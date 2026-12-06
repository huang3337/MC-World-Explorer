# 代码审查：GltfInstancedExporter.java

- **审查日期**：2026-12-06
- **审查工具**：Gemini
- **审查范围**：`PER_BLOCK_NODES` / `PER_BLOCK_INSTANCED` 全量方块收集上限防护与错误提示文案
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-GLTFINST-002：方块数超限异常提示仍停留在仅提示 `minY/maxY` 高度裁剪的旧指引

- **严重程度**：🟡 中
- **类别**：错误处理 / 代码质量
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/GltfInstancedExporter.java`
- **行号**：561–576（审查时快照）
- **状态**：已修复

**问题描述**：
`0.9.2` 已将 `PER_BLOCK_NODES` 与 `PER_BLOCK_INSTANCED` 全管线升级为精确三维方块长方体（Block AABB `[minX, maxX] × [minY, maxY] × [minZ, maxZ]`）裁剪，但 `CollectionState.recordInstance(...)` 在触发 `maxBlockLimit` 时抛出的 `IOException` 消息仍只建议“启用 minY/maxY 高度裁剪”，未能引导调用方通过 X/Y/Z 精确 AABB 裁剪缩小局部建筑范围。

**当前代码**（审查时快照）：
```java
                if (granularity == ExportGranularity.PER_BLOCK_NODES) {
                    throw new IOException(
                            "Block node export count exceeds limit of "
                                    + maxBlockLimit
                                    + " non-air blocks; reduce the selection area, enable minY/maxY height cropping, or switch to ExportGranularity.PER_BLOCK_TYPE / ExportGranularity.PER_BLOCK_INSTANCED");
                }
                throw new IOException(
                        "Instanced export block count exceeds limit of "
                                + maxBlockLimit
                                + " non-air blocks; reduce the selection area or switch to ExportGranularity.MERGED_SURFACE");
```

**问题分析**：
在全区块包含密集地下或景观结构时，单独依靠 `minY/maxY` 往往不足以将局部单体建筑控制在 100,000 / 250,000 块上限内；过时的异常消息无法准确传达新版三维 AABB 裁剪能力。

**建议修改**：
同步更新两处 `IOException` 提示，明确指引通过三维方块 AABB 裁剪（`minX/maxX/minY/maxY/minZ/maxZ`）缩小导出边界。

**影响范围**：
`ExportGranularity.PER_BLOCK_NODES` 与 `ExportGranularity.PER_BLOCK_INSTANCED` 触发容量保护时的诊断可读性。

- **解决日期**：2026-12-06
- **实际修改**：已更新 `CollectionState.recordInstance(...)` 中两处上限异常信息为提示 `enable 3D block AABB cropping (minX/maxX/minY/maxY/minZ/maxZ)`。
- **验证证据**：`GltfInstancedExportTest`、`GltfBlockSplitExportTest` 与全套 `:mc-world-explorer-sdk:test` 全部通过。
