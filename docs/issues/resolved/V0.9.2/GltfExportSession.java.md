# 代码审查：GltfExportSession.java

- **审查日期**：2026-12-06
- **审查工具**：Gemini
- **审查范围**：glTF 2.0 材质键构造、`materialName()` 命名规则及 `KHR_materials_emissive_strength` / `KHR_materials_unlit` 扩展一致性
- **问题总数**：2 个（🔴 0 / 🟠 1 / 🟡 1 / 🟢 0）

### ISSUE-GLTFEXP-002：`emissiveStrength=0.0` 时材质键未归零合并且自发光材质名仍带误导性 `_unlit` 后缀

- **严重程度**：🟡 中
- **类别**：代码质量 / 模块耦合
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/GltfExportSession.java`
- **行号**：945–956、1879–1892（审查时快照）
- **状态**：已修复

**问题描述**：
1. 在 `materialKeyForBatch(...)` 中，当 `options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR` 时，无论 `options.emissiveStrength()` 是否为 `0.0`，均直接将 `batch.emissionLevel()` 写入 `MaterialKey`，导致全局自发光关闭时仍按亮度级拆分出多个语义重复的材质及 `_e*` 材质名称。
2. 在 `MaterialKey.materialName()` 中，未判断 `emissionLevel == 0`，仅按 `shaded ? "" : "_unlit"` 拼装后缀，使携带模型元素光照（`light_emission > 0`，解析管线会关闭 `shade`）的自发光材质在不输出 `KHR_materials_unlit` 时仍被命名为 `*_unlit`。

**当前代码**（审查时快照）：
```java
        if (options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR) {
            return new MaterialKey(
                    textured,
                    textureIndex,
                    batch.layer(),
                    rgb,
                    alphaMilli,
                    batch.shaded(),
                    batch.emissionLevel(),
                    Math.round(batch.metallicFactor() * 1000.0f),
                    Math.round(batch.roughnessFactor() * 1000.0f));
        }
...
        String materialName() {
            String layerName = layer.name().toLowerCase(Locale.ROOT);
            String shadeTag = shaded ? "" : "_unlit";
```

**问题分析**：
重复材质会增加图元与材质状态切换开销并破坏下游在 Blender 中的材质分组预期；`*_unlit` 后缀与实际扩展集合不一致会给资产检查与着色器管线带来命名歧义。

**建议修改**：
在 `materialKeyForBatch(...)` 中按 `options.emissiveStrength() > 0.0 ? batch.emissionLevel() : 0` 归一化有效发光等级；在 `MaterialKey.materialName()` 中仅当 `!shaded && emissionLevel == 0` 时附加 `_unlit` 后缀。

**影响范围**：
`ENHANCED_PBR` 模式下全部 4 档粒度与两种贴图模式的 glTF 材质数量、去重合并及材质命名规范。

- **解决日期**：2026-12-06
- **实际修改**：在 `GltfExportSession.materialKeyForBatch(...)` 对 `emissiveStrength == 0.0` 将 `effectiveEmission` 归零，并将 `MaterialKey.materialName()` 的 `shadeTag` 改为 `(!shaded && emissionLevel == 0) ? "_unlit" : ""`。
- **验证证据**：`GltfPbrMaterialExportTest`（验证 `emissiveStrength=0.0` 下 `minecraft:stone` 与 `minecraft:glowstone` 合并为 1 个材质，且 `light_emission=12` 的自发光材质名不含 `_unlit` 并保留 `_e12`）及全套 `:mc-world-explorer-sdk:test` 全部通过。

### ISSUE-GLTFEXP-003：`ENHANCED_PBR` 模式仍对 `shade=false` 表面输出 `KHR_materials_unlit` 并产生同名重复材质

- **严重程度**：🟠 高
- **类别**：代码质量 / 模块耦合
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/GltfExportSession.java`（联动 `ChunkMesher.java`、`GltfBlockTypeExporter.java`、`GltfInstancedExporter.java`）
- **行号**：945–957、1559–1580（审查时快照）
- **状态**：已修复

**问题描述**：
在 `ExportMaterialProfile.ENHANCED_PBR` 模式下，管线仍将 Minecraft 模型用于关闭六方向固定明暗差的 `"shade": false`（如交叉植物草/花/小麦以及内置流体水面）原样保留至 `MaterialKey.shaded()`，导致：
1. 非发光的草、花、农作物与水体在 glTF 2.0 中被打上 `KHR_materials_unlit` 扩展；进入 Blender Cycles/EEVEE 等物理渲染器后，这类非光源方块被映射为恒定亮度的无光照节点，在低环境光/夜景下错误发亮并屏蔽了水体（`roughnessFactor = 0.12`）的物理反射。
2. 同一自发光方块同时包含 `shade=true` 与 `shade=false` 元素（例如原版灯笼箱体与提链）时，因 `MaterialKey` 仍区分 `shaded` 而 `materialName()` 已省略 `_unlit`，导出出两个完全同名的重复自发光材质。

**当前代码**（审查时快照）：
```java
        if (options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR) {
            int effectiveEmission = options.emissiveStrength() > 0.0 ? batch.emissionLevel() : 0;
            return new MaterialKey(
                    textured,
                    textureIndex,
                    batch.layer(),
                    rgb,
                    alphaMilli,
                    batch.shaded(),
                    effectiveEmission,
                    Math.round(batch.metallicFactor() * 1000.0f),
                    Math.round(batch.roughnessFactor() * 1000.0f));
        }
```

**问题分析**：
`ENHANCED_PBR` 面向真实物理光照渲染器，表面明暗应完全由渲染器光源与阴影接管；仅真实发光方块应通过 `emissiveFactor` / `emissiveTexture` / `KHR_materials_emissive_strength` 发光，不应再混用 `KHR_materials_unlit`。同时在构网侧（`ChunkMesher` / `GltfBlockTypeExporter` / `GltfInstancedExporter`）与写出侧统一将 `ENHANCED_PBR` 下的 `shaded` 归一化为 `true`，可同步消除冗余图元与重复材质。

**建议修改**：
在 `GltfExportSession.materialKeyForBatch(...)` 以及三处构网器启用 `enhancedMaterials` 时统一将 `shaded` 固定为 `true`（`STANDARD` 模式保持原样向后兼容）。

**影响范围**：
`ExportMaterialProfile.ENHANCED_PBR` 模式下全部 4 档粒度与两种贴图模式的植被/水体受光表现、水体高光反射与发光方块材质去重。

- **解决日期**：2026-12-06
- **实际修改**：在 `GltfExportSession.materialKeyForBatch(...)` 将 `ENHANCED_PBR` 的 `MaterialKey.shaded` 固定为 `true`，并在 `ChunkMesher`、`GltfBlockTypeExporter`、`GltfInstancedExporter` 的增强材质分支同步归一化 `shaded = true`；在 `GltfPbrMaterialExportTest` 补充 `minecraft:short_grass`（`shade: false`）与混合 `shade` 的 `minecraft:lantern` 模型，断言全 4 档粒度 × 双贴图模式下零 `KHR_materials_unlit` 且全部材质名唯一。
- **验证证据**：`GltfPbrMaterialExportTest`、真实原版/整合包存档 12 组 glTF 2.0 体检与全套离线构建门禁全部通过。
