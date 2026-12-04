# 代码审查：GltfExportSession.java

- **审查日期**：2026-12-04
- **审查工具**：Gemini
- **审查范围**：纯 Java glTF 2.0（`.glb` / `.gltf`）二进制写入会话、图集合成、缓冲暂存提交与数据合法性校验
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-GLTFEXP-001：空缓冲 GLTF 导出残留 0 字节 `.bin` 文件且缺少图集维度上限与非有限几何拦截

- **严重程度**：🟡 中
- **类别**：资源管理 / 安全性
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/GltfExportSession.java`
- **行号**：405–415、874–905、941–958、1004–1036、1560–1621、1649–1675（审查时快照）
- **状态**：已修复

**问题描述**：
1. 在 `SceneExportFormat.GLTF` 模式下，`open(...)` 预先暂存了 `{baseName}.bin`；若传入空几何快照导致 `paddedBinLength == 0`，`finish(...)` 虽未在 `.gltf` JSON 中写入 `buffers`，却仍通过 `staging.commitAll(...)` 在目标目录提交了一个 0 字节的孤儿 `.bin` 文件。
2. `OverlayAtlasExtension` 计算扩展图集高度及分配 `new int[finalW * finalH]` 时未做维度上限与整数乘法溢出防护，`SeparateTextureRegistry.registerOverlay` 也缺少 `w < 1 || h < 1` 防御。
3. 写入 `POSITION`、`TEXCOORD_0` 与实例化 `TRANSLATION` 二进制浮点载荷时未校验 `Float.isFinite(...)`，上游若传入 `NaN`/`Infinity` 会写出非法 glTF 缓冲及非合法 JSON `min`/`max`。

**当前代码**（审查时快照）：
```java
if (format == SceneExportFormat.GLTF) {
    if (paddedBinLength > 0) {
        auxiliaryFiles.add(0, binTargetPath);
    }
    Path stagedGltf = staging.stage(primaryTarget, safeName + "_gltf");
    ...
}
```

**问题分析**：
1. 遗留未被 `.gltf` 引用的 0 字节 `.bin` 文件会造成产物目录污染并使资产包校验工具困惑。
2. 极端分辨率叠加层扩展行在无维度上限保护下可能导致 `int` 像素总数溢出为负值并触发 `NegativeArraySizeException` 或巨额内存分配。
3. 非有限浮点值进入二进制缓冲会破坏 glTF 2.0 规范并引发下游渲染器/校验器失败。

**建议修改**：
在 `ExportStaging` 新增包内方法 `unstage(Path targetFile)` 并在 `paddedBinLength == 0` 时取消暂存 `.bin`；为 `OverlayAtlasExtension` 施加 `16384` 单边及总像素上限保护与 `Math.multiplyExact` 检查，并在 `SeparateTextureRegistry.registerOverlay` 增加尺寸下限检查；在二进制顶点、UV 与实例平移写入路径校验 `Float.isFinite(...)` 并立即 fail-fast 抛出 `IOException`。

**影响范围**：
glTF 2.0 导出文件完整性、大图集内存安全与二进制访问器数据规范性。

- **解决日期**：2026-12-04
- **实际修改**：在 `ExportStaging.java` 新增 `unstage(Path)`；在 `GltfExportSession.java` 增加空缓冲 `.bin` 解暂存、`MAX_ATLAS_DIMENSION = 16_384` / `MAX_ATLAS_PIXELS` 上限检查、覆盖层尺寸下限校验与 `requireFiniteVec3` / UV 有限浮点检查；在 `GltfSceneExporterTest` 新增 `rejectsNonFiniteGeometryAndAvoidsZeroByteBinFileOnEmptySnapshot` 单测。
- **验证证据**：`GltfSceneExporterTest`、`:mc-world-explorer-sdk:test` 及真实存档 12 份 `.glb`/`.gltf` 规范校验全量通过。
