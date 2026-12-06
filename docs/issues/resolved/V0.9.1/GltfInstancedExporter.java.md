# 代码审查：GltfInstancedExporter.java

- **审查日期**：2026-12-05
- **审查工具**：Gemini
- **审查范围**：`ExportGranularity.PER_BLOCK_INSTANCED` 与 `ExportGranularity.PER_BLOCK_NODES` 全量原型收集与层级构建逻辑
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-GLTFINST-001：损坏跳过区块提前计入统计、降级方块表面缓存穿透及流体邻域缺少游标复用

- **严重程度**：🟡 中
- **类别**：错误处理 / 代码质量
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/GltfInstancedExporter.java`
- **行号**：292–441（审查时快照）
- **状态**：已修复

**问题描述**：
1. `collectChunk(...)` 在遍历区段前即调用 `summaryBuilder.recordInstancedChunk(coordinate)`，若区块解码中途抛出 `ChunkDecodeException` 并被外层忽略，仍会导致元数据错误计入该受损区块。
2. `surfaceCache.computeIfAbsent(renderState, textures::surfaces)` 对返回 `null` 的简化颜色/降级方块不记录缓存条目，在含大量降级 Mod 方块的整合包选区中会反复重复查询。
3. 流体方块计算 `FluidGeometry` 时通过非游标的 `BlockNeighborhood.query(...)` 逐次构造 `ChunkCoordinate` 查询区段。

**当前代码**（审查时快照）：
```java
        void collectChunk(ChunkCoordinate coordinate, VoxelChunk chunk) throws ChunkDecodeException, IOException {
            summaryBuilder.recordInstancedChunk(coordinate);
            ...
            List<BlockTextureSet.Surface> texturedFaces = surfaceCache.computeIfAbsent(renderState, textures::surfaces);
```

**问题分析**：
损坏区块提前入账会使导出侧边栏统计失真；非命中缓存和重复对象分配会拖慢高方块密度选区的 `PER_BLOCK_NODES` 与 `PER_BLOCK_INSTANCED` 原型收集速度。

**建议修改**：
将 `summaryBuilder.recordInstancedChunk(coordinate)` 移至 `collectChunk(...)` 末尾，改用 `containsKey` + `put` 缓存 `null` 降级表面列表，并将 `neighborhood` 升级为 `BlockNeighborhood.Cursor`。

**影响范围**：
`ExportGranularity.PER_BLOCK_NODES` 与 `ExportGranularity.PER_BLOCK_INSTANCED` 的区块统计准确度与原型收集性能。

- **解决日期**：2026-12-05
- **实际修改**：在 `GltfInstancedExporter.java` 中改用 `BlockNeighborhood.Cursor`、显式 `containsKey` 缓存 `surfaceCache` 的 `null` 降级条目，并将 `summaryBuilder.recordInstancedChunk(coordinate)` 移至 `collectChunk` 所有区段正常完成后执行。
- **验证证据**：`GltfInstancedExportTest`、`GltfBlockSplitExportTest`、`:mc-world-explorer-sdk:test` 与真实原版/整合包存档实测全部通过。
