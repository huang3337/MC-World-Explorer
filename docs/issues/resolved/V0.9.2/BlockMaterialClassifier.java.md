# 代码审查：BlockMaterialClassifier.java

- **审查日期**：2026-12-06
- **审查工具**：Gemini
- **审查范围**：纯静态数据驱动的原版发光方块映射、复合流体液面分类与物理金属度/粗糙度分类表
- **问题总数**：3 个（🔴 0 / 🟠 1 / 🟡 2 / 🟢 0）

### ISSUE-MATCLASS-001：原版静态发光表遗漏火焰、末地传送门系与插蜡烛蛋糕条件发光方块

- **严重程度**：🟡 中
- **类别**：代码质量
- **文件**：`sdk/src/main/java/com/mcworldexplorer/voxel/mesh/BlockMaterialClassifier.java`
- **行号**：19–64、140–146（审查时快照）
- **状态**：已修复

**问题描述**：
`CONSTANT_EMISSION` 与 `vanillaEmission(...)` 未覆盖原版常见自发光方块 `minecraft:fire`（15）、`minecraft:soul_fire`（10）、`minecraft:end_portal`（15）、`minecraft:end_gateway`（15）以及按 `lit="true"` 发光的插蜡烛蛋糕（`candle_cake` / `*_candle_cake`，亮度 3）。

**当前代码**（审查时快照）：
```java
        if ("candle".equals(path) || path.endsWith("_candle")) {
            if (!isTrue(state, "lit")) {
                return 0;
            }
            int count = parseIntProperty(state, "candles", 1, 1, 4);
            return Math.min(12, count * 3);
        }
```

**问题分析**：
火焰、灵魂火、末地传送门及生日蛋糕蜡烛均属于游戏建筑与地形场景中的高频原生光源；遗漏会导致 `ENHANCED_PBR` 导出时此类方块无法产生静态自发光材质。

**建议修改**：
在 `CONSTANT_EMISSION` 补充 `fire`(15)、`soul_fire`(10)、`end_portal`(15)、`end_gateway`(15)，并在 `vanillaEmission(...)` 增加 `candle_cake` / `*_candle_cake` 的 `lit="true" -> 3` 判断。

**影响范围**：
`ExportMaterialProfile.ENHANCED_PBR` 下原版火焰、末地设施及蛋糕蜡烛场景的自发光覆盖度。

- **解决日期**：2026-12-06
- **实际修改**：按建议补充了 `CONSTANT_EMISSION` 的 4 项常亮方块与 `vanillaEmission(...)` 的插蜡烛蛋糕条件发光分支，同步补充单元测试。
- **验证证据**：`GltfPbrMaterialExportTest.classifierCoversVanillaEmissionStatesCustomLightAndPhysicalGroups` 与全套 `:mc-world-explorer-sdk:test` 全部通过。

### ISSUE-MATCLASS-002：含水方块与复合流体液面误按宿主方块分类导致“金属水”“哑光水”及水面误发光

- **严重程度**：🟠 高
- **类别**：代码质量 / 模块耦合
- **文件**：`sdk/src/main/java/com/mcworldexplorer/voxel/mesh/BlockMaterialClassifier.java`（联动 `ChunkMesher.java`、`GltfBlockTypeExporter.java`、`GltfInstancedExporter.java`）
- **行号**：108–121（`BlockMaterialClassifier.java`）；201–202（`ChunkMesher.java`）；412–414（`GltfBlockTypeExporter.java`）；672–673（`GltfInstancedExporter.java`）（审查时快照）
- **状态**：已修复

**问题描述**：
在 `ExportMaterialProfile.ENHANCED_PBR` 模式下，当 `surface.fluid() == true` 的流体液面挂载在非纯流体方块上（如 `waterlogged=true` 的铁活板门 `iron_trapdoor`、铁栅栏 `iron_bars`、灯笼 `lantern`、海泡菜 `sea_pickle`、楼梯、饰纹陶罐、树叶、固有水下植物 `seagrass`/`tall_seagrass`，以及任意含水 Mod 方块）时，三处构网与导出器均直接将宿主方块的 `originalState` 传入 `BlockMaterialClassifier.classify(originalState, surface.emission())`，未区分当前表面是否为流体液面。

**当前代码**（审查时快照）：
```java
// ChunkMesher.java / GltfBlockTypeExporter.java / GltfInstancedExporter.java
BlockMaterialClassifier.MaterialProps props =
        BlockMaterialClassifier.classify(originalState, surface.emission());
```

**问题分析**：
液面错误继承宿主方块的金属度、粗糙度或自发光亮度，会在 Blender Cycles/EEVEE、Three.js、Godot 等真实 PBR 渲染器中产生严重渲染异常并分裂多余流体材质：含水铁活板门/铁栅栏的水面变为 `metallic=0.85, roughness=0.30` 的“金属水”（`tex0_fluid_m850_r300`），含水楼梯/海草/Mod 珊瑚的水面变为 `roughness=0.95` 的“哑光水”（`tex0_fluid_r950`），含水灯笼/海泡菜/发光地衣暴露在水边或 `PER_BLOCK_NODES` 全量导出时甚至使整块水面错误自发光。

**建议修改**：
保留 `BlockMaterialClassifier.classify(BlockState, int)` 向后兼容，新增 `classifySurface(BlockState state, boolean fluidSurface, int surfaceEmission)`，当 `fluidSurface == true` 时按 `SavedFluid.of(state)` 对应的流体本体（`WATER` 按 `minecraft:water`、`LAVA` 按 `minecraft:lava`）分类 PBR 参数与发光等级，并同步替换三处构网与导出器的调用点。

**影响范围**：
`ExportMaterialProfile.ENHANCED_PBR` 模式下全部 4 档粒度与两种贴图模式中所有原版及 Mod 含水方块的流体液面渲染表现与材质去重。

- **解决日期**：2026-12-06
- **实际修改**：在 `BlockMaterialClassifier` 新增 `classifySurface(BlockState state, boolean fluidSurface, int surfaceEmission)`，当 `fluidSurface` 为 `true` 时按 `SavedFluid.of(state)` 分别委托至 `minecraft:water` / `minecraft:lava` 分类（不继承宿主金属度、粗糙度与发光亮度），并将 `ChunkMesher`、`GltfBlockTypeExporter`、`GltfInstancedExporter` 的纹理面分类统一改为调用 `classifySurface(originalState, surface.fluid(), surface.emission())`。
- **验证证据**：`GltfPbrMaterialExportTest.waterloggedFluidSurfacesDoNotInheritHostMetallicRoughnessOrEmissionAcrossAllGranularities` 覆盖全部 4 档粒度 × 双贴图模式并通过；`1.20.1` 真实整合包 6 组样本刷新后，`tex0_fluid_m850_r300`、`tex0_fluid_r950` 及 `SEPARATE_TEXTURES` 下 4 项错配流体材质全部清零，所有含水方块与水体统一共享平滑反光水体材质（`m=0.0, r=0.12`，零自发光）。

### ISSUE-MATCLASS-003：原版静态表遗漏熔岩炼药锅发光、气泡柱光滑水体及粗铜块粗金属分组

- **严重程度**：🟡 中
- **类别**：代码质量
- **文件**：`sdk/src/main/java/com/mcworldexplorer/voxel/mesh/BlockMaterialClassifier.java`
- **行号**：27–28、199–212（审查时快照）
- **状态**：已修复

**问题描述**：
1. `minecraft:lava_cauldron` 已在 `vanillaSurfacePbr` 中登记为铸铁物理分组 `(0.70, 0.45)`，但 `CONSTANT_EMISSION` 未登记其原版 15 级发光亮度。
2. `minecraft:bubble_column` 在 `SavedFluid.of(...)` 中归类为 `WATER`，但 `vanillaSurfacePbr` 水/冰组遗漏该方块，导致直接分类或纯色回退时退化为 `roughness=0.95`。
3. `minecraft:raw_copper_block` 未与同族 `raw_iron_block` / `raw_gold_block` 一同登记在粗金属组 `(0.70, 0.45)`（亦不在氧化铜系列中），退化为非金属哑光石材。

**当前代码**（审查时快照）：
```java
            case "raw_iron_block", "raw_gold_block", "anvil", "chipped_anvil", "damaged_anvil",
                    "hopper", "cauldron", "water_cauldron", "lava_cauldron", "powder_snow_cauldron" -> {
                return pack(0.70f, 0.45f);
            }
...
            case "water", "flowing_water", "ice", "packed_ice", "blue_ice", "frosted_ice" -> {
                return pack(0.0f, 0.12f);
            }
```

**问题分析**：
同族原版方块在发光与物理分组上存在缺口，会导致熔岩炼药锅在夜景中不发光、粗铜块与粗铁/粗金块金属表现割裂，以及气泡柱在纯色回退或直接调用 `classify(...)` 时粗糙度与水体不一致。

**建议修改**：
在 `CONSTANT_EMISSION` 补充 `lava_cauldron`（15），在 `vanillaSurfacePbr` 粗金属组补充 `raw_copper_block`、水/冰组补充 `bubble_column`。

**影响范围**：
`ExportMaterialProfile.ENHANCED_PBR` 下原版熔岩炼药锅、气泡柱及粗铜块的自发光与物理质感一致性。

- **解决日期**：2026-12-06
- **实际修改**：按建议补充了 `lava_cauldron` 15 级发光、`raw_copper_block` 粗金属分组与 `bubble_column` 光滑水体分组，并补充单元测试断言。
- **验证证据**：`GltfPbrMaterialExportTest.classifierCoversVanillaEmissionStatesCustomLightAndPhysicalGroups` 与全套 `:mc-world-explorer-sdk:test` 全部通过。
