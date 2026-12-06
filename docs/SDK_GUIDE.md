# MC World Explorer SDK 使用指南

`:mc-world-explorer-sdk` 是 MC World Explorer 拆出的无 UI、纯 Java 21 只读核心库（详见 [DECISION-025](decisions/DECISION-025.md)）。它不依赖 JavaFX、LWJGL、Ikonli 或特定日志实现，适合在命令行工具、存档转换器或服务端批处理程序中直接读取 Minecraft Java 版存档、生成三维体素网格、导出标准 Khronos glTF 2.0（`.glb` / `.gltf`）与 Wavefront `.obj` / `.mtl` 三维资产，以及渲染无头二维俯视 PNG 地图。

## 能力与只读边界

- **严格只读**：仅读取目标存档目录与可选客户端/实例纯数据，不启动 Minecraft、不加载游戏或 Mod 类、不修改存档目录。
- **支持版本**：支持 Minecraft Java 版 `1.2.1 – 26.x` Anvil 存档（`1.6.1 – 1.12.2` 预扁平化存档及 `1.13+` 现代存档，含主世界、下界、末地及常规 Mod 维度）。
- **依赖纯净**：仅传递依赖 `net.kyori:adventure-nbt`、`com.google.code.gson:gson`、`org.joml:joml` 与 `org.slf4j:slf4j-api`。宿主项目可自行选择任意 SLF4J 实现（如 `logback-classic`、`slf4j-simple` 或 `slf4j-nop`）。
- **开源许可**：与主仓库一致采用 GNU GPL v3.0 许可证（详见根目录 [LICENSE](../LICENSE)）。
- **内置安全边界**：
  - 单次三维选区默认上限为每边 `32` 区块、总计 `256` 区块（`ChunkRectangle.target(...)`）。
  - `ExportGranularity.PER_BLOCK_NODES` 单次逐方块独立节点导出默认上限为 `GltfSceneExporter.MAX_BLOCK_NODES`（`100,000` 个非空气方块）。
  - `ExportGranularity.PER_BLOCK_INSTANCED` 单次逐方块实例化导出默认上限为 `GltfSceneExporter.MAX_INSTANCED_BLOCKS`（`250,000` 个非空气方块）。
  - 单次无头二维地图渲染上限为单边 `4096` 像素、总计 `16,777,216` 像素与最多 `16,384` 个采样区块。
  - 导出文件名与受控相对路径均经 `ExportStaging` / `WavefrontObjExporter.validateBaseName` 校验，仅允许 `[A-Za-z0-9._-]` 且禁止 `..`、路径分隔符与符号链接，防止路径穿越。

## 引入方式

需要 **JDK 21** 及以上环境。

### 方式一：通过 JitPack 引入（Gradle / Maven）

已发布版本标签可通过 JitPack 直接拉取 `:mc-world-explorer-sdk`（仓库根目录已提供 `jitpack.yml`，以下示例以已发布的 `v0.8.1` 正式标签为例）：

**Gradle（Groovy DSL）：**

```groovy
repositories {
    mavenCentral()
    maven { url 'https://jitpack.io' }
}

dependencies {
    implementation 'com.github.huang3337:MC-World-Explorer:v0.8.1'
}
```

**Maven：**

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.github.huang3337</groupId>
        <artifactId>MC-World-Explorer</artifactId>
        <version>v0.8.1</version>
    </dependency>
</dependencies>
```

（当前最新已发布远端正式标签为 `v0.8.1`；`0.9.2` 尚未发布远端标签，如需在本地接入包含 glTF 2.0 四档粒度导出、精确三维方块 AABB 裁剪、增强 PBR 与静态自发光材质的 `0.9.2` 构建，可通过下方方式二执行 `publishToMavenLocal` 或通过方式三直接引入 `build/core-0.9.2/sdk-dist/` 离线 JAR。）

### 方式二：本地构建并发布到本地 Maven 仓库（`~/.m2`）

在仓库根目录执行：

```powershell
.\gradlew.bat :mc-world-explorer-sdk:publishToMavenLocal
```

随后在目标项目中添加 `mavenLocal()` 与依赖：

```groovy
implementation 'com.mcworldexplorer:mc-world-explorer-sdk:0.9.2'
```

### 方式三：直接使用离线分发 JAR

在仓库根目录执行 `.\gradlew.bat assembleSdkDist` 后，可在 `build/core-0.9.2/sdk-dist/` 获取：

- `mc-world-explorer-sdk-0.9.2.jar`
- `mc-world-explorer-sdk-0.9.2-sources.jar`
- `mc-world-explorer-sdk-0.9.2-javadoc.jar`

## 快速开始

### 1. 无客户端 JAR：读取存档并导出纯色三维 `.obj` + `.mtl`

无需任何原版客户端 JAR 即可直接读取存档（包括转换器刚生成的世界）并导出标准 Wavefront `.obj` + `.mtl`：

```java
import com.mcworldexplorer.sdk.McWorld;
import com.mcworldexplorer.sdk.ObjExportResult;
import com.mcworldexplorer.sdk.SceneBuildRequest;
import com.mcworldexplorer.sdk.WorldExplorerSdk;
import com.mcworldexplorer.voxel.data.ChunkRectangle;

import java.nio.file.Path;

public class SolidObjExample {
    public static void main(String[] args) throws Exception {
        McWorld world = WorldExplorerSdk.openWorld(Path.of("path/to/your_world"));
        System.out.println("SDK " + WorldExplorerSdk.version()
                + " | World: " + world.info().getLevelName());

        // 选取 (0,0) 至 (3,3) 共 4x4 区块（或使用 builderForBlockRange）
        SceneBuildRequest request = SceneBuildRequest.of(ChunkRectangle.target(0, 0, 3, 3));
        ObjExportResult result = world.exportWavefrontObj(
                request, Path.of("exports"), "spawn_area");

        System.out.println("OBJ: " + result.objFile());
        System.out.println("MTL: " + result.mtlFile());
        System.out.println("Vertices: " + result.vertexCount() + ", Faces: " + result.faceCount());
    }
}
```

### 2. 带客户端/实例资源：导出含群系着色与双层遮罩烘焙的 `.obj` + `.mtl` + `_atlas.png`

传入对应版本的原版客户端 JAR（以及可选整合包实例目录）后，SDK 会解析标准方块的 JSON/OBJ/`forge:composite`/`neoforge:composite` 模型与群系着色，并将逐顶点群系色与草边双层遮罩按 Porter-Duff `source-over` 烘焙至去重导出图集 `{baseName}_atlas.png`（自动翻转 OBJ `vt` 的 V 轴），可在 Blender、Three.js 或 Windows 3D 查看器中直接打开还原外观：

```java
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.sdk.McWorld;
import com.mcworldexplorer.sdk.ObjExportResult;
import com.mcworldexplorer.sdk.SceneBuildRequest;
import com.mcworldexplorer.sdk.WorldExplorerSdk;

import java.nio.file.Path;

public class TexturedObjExample {
    public static void main(String[] args) throws Exception {
        McWorld world = WorldExplorerSdk.openWorld(Path.of("path/to/your_world"));

        SceneBuildRequest request = SceneBuildRequest
                .builderForBlockRange(-32, -32, 31, 31)
                .dimensionId(WorldDimension.OVERWORLD_ID)
                .clientJar(Path.of("path/to/1.21.5.jar"), "1.21.5")
                // 可选：叠加整合包实例中的 mods 与资源包
                // .instanceDirectory(Path.of("path/to/instance"))
                .build();

        ObjExportResult result = world.exportWavefrontObj(
                request, Path.of("exports"), "textured_spawn");

        System.out.println("OBJ: " + result.objFile());
        System.out.println("MTL: " + result.mtlFile());
        System.out.println("Atlas PNG: " + result.textureFile().orElseThrow());
    }
}
```

### 3. 纯 Java glTF 2.0（`.glb` / `.gltf`）导出：四档粒度、三维 Block AABB 裁剪、增强 PBR 与静态自发光

自 `0.9.0` 起，SDK 提供纯 Java Khronos glTF 2.0 导出器 `GltfSceneExporter`（通过 `SceneExporter.forFormat(SceneExportFormat.GLB)` 或 `SceneExportFormat.GLTF` 获取），在 `0.9.1`–`0.9.2` 扩展支持面向 Blender 拆件与直接渲染的四档粒度、全管线精确三维方块长方体（Block AABB）裁剪及增强 PBR 与静态自发光材质导出：

- **线性顶点色与材质分层**：将逐顶点群系色按 IEC 61966-2-1 sRGB-to-Linear 写入 `COLOR_0`（避免 OBJ 烘焙图集 8192 像素高度上限），双层共面遮罩仅对遮罩三角面在底部追加扩展行合成（不膨胀基础图集），自动映射 `OPAQUE`、`MASK`（`alphaCutoff = 0.5`、`doubleSided = true`）、`BLEND`（`doubleSided = true`）与无光照材质扩展 `KHR_materials_unlit`。
- **双精度大坐标零相消兼容**：`POSITION` 维持锚点/区块/原型局部浮点坐标，绝对坐标或居中平移量按相对锚点差值计算并写入双精度 `node.translation`（`WORLD`、`ANCHOR`、`CENTERED`），在千万格世界坐标下仍保持亚像素几何精度。
- **四档导出粒度（`ExportGranularity`）选型对照**：

| 粒度枚举 | 场景节点组织 | 邻域剔除与内部方块 | glTF 扩展与上限 | 典型用途 |
|---|---|---|---|---|
| `MERGED_SURFACE`（默认） | 按区块分节点（`chunk_<x>_<z>`），按区块流式写出 | 执行邻域面剔除，仅导出可见表面 | 无扩展依赖，受区块选区上限（256 区块）约束 | 大范围地形浏览、低面数合并网格 |
| `PER_BLOCK_TYPE` | 按规范方块 ID 分节点合批（`type_<ns>_<path>`），附 `extras.blockId` 与 `blockCount` | 严格对齐 `ChunkMesher` 邻域剔除、`capSelectionBoundaries` 与 `solidLeaves` | 无扩展依赖 | Blender 中按方块种类统一替换材质、调自发光或显隐 |
| `PER_BLOCK_NODES` | 两级大纲树：顶层 `block_group_<ns>_<path>`（含 `blockId`/`blockCount`），子节点 `<path>_<wx>_<y>_<wz>` 共享唯一原型 `mesh` | **不做跨方块邻域剔除**，保留完整 6 面及被完全遮挡内部方块与流体液面 | **零扩展（不使用 GPU 实例化扩展）**；默认上限 `MAX_BLOCK_NODES = 100,000` | Blender 拆件工作流（大纲直接框选、移动、删改与动画单个方块） |
| `PER_BLOCK_INSTANCED` | 按唯一原型节点输出，附 `EXT_mesh_gpu_instancing`（`TRANSLATION`、`_MCWE_BIOME_RGB`） | **不做跨方块邻域剔除**，保留完整方块原型 | 需支持 `EXT_mesh_gpu_instancing`；默认上限 `MAX_INSTANCED_BLOCKS = 250,000` | Three.js / Godot / 游戏引擎硬件实例化批量渲染 |

  - `PER_BLOCK_NODES` 节点细节：每个子节点 `extras` 挂载 `blockId`、过滤内部 `__mcwe_*` 键后的非空 `properties`、`worldPosition`（`[worldX, y, worldZ]`）及可选 `biomeTintHex`；相同方块 ID 但不同朝向/群系色/流体形态的实例各自共享对应原型 `meshIndex`，并统一归入同一父分组节点的 `children` 下。父分组空物体统一置于场景底部基准高度（避免向地下原点拉出长关系线），其中在 `ExportOriginMode.CENTERED` 下父分组直接位于原点 `(0, 0, 0)` 且水平与垂直偏移均按 `1m` 整格对齐，便于直接导入 Blender 开启网格吸附进行方块对齐移动。
  - 非 `MERGED_SURFACE` 的三档粒度均依赖原始区块状态与真实邻域数据，需通过 `McWorld.exportScene(...)` 调用（直接向 `GltfSceneExporter.exportScene(snapshot, ...)` 传入时将抛出 `UnsupportedOperationException`）。
- **三维方块长方体裁剪（Block AABB `[minX, maxX] × [minY, maxY] × [minZ, maxZ]` 闭区间）**：
  - 可在 `MeshBuildOptions.Builder` 或 `SceneExportOptions.Builder` 上链式调用 `minX(long)` / `maxX(long)` / `xRange(long, long)`、`minY(int)` / `maxY(int)` / `yRange(int, int)`、`minZ(long)` / `maxZ(long)` / `zRange(long, long)` 或便捷方法 `blockBox(minX, minY, minZ, maxX, maxY, maxZ)`；若请求与选项同时配置，由 `McWorld.exportScene(...)` 自动取三轴交集（任一轴空交集或与所选区块范围不相交时立即抛出 `IllegalArgumentException`）。
  - 配合 `PER_BLOCK_NODES` 从单区块或跨区块精确扣出单体建筑时，仅保留盒内非空气方块；在 `MERGED_SURFACE` / `PER_BLOCK_TYPE` / `WAVEFRONT_OBJ` 模式下，开启 `capSelectionBoundaries(true)` 会同步封闭 X/Y/Z 六面切面（包括位于区块内部的切割面），流体液面与模型遮挡仍享有 1 格外部邻域缓冲采样。
- **静态自发光与增强 PBR 材质配置（`ExportMaterialProfile`）**：
  - `ExportMaterialProfile.STANDARD`（默认）：与早期 `0.9.0–0.9.1` 输出 100% 一致（`metallicFactor = 0.0`、`roughnessFactor = 1.0`、无自发光与材质扩展）。
  - `ExportMaterialProfile.ENHANCED_PBR`（通过 `McWorld.exportScene(...)` 启用）：由纯静态分类器 `BlockMaterialClassifier` 与模型面级光照（`light_emission` / `forge_data` / `neoforge_data`）共同驱动，自动区分金属（铁/金/下界合金与按氧化程度分级的铜系列）、光滑/透明（水/冰/玻璃）、宝石矿块与哑光石木材质的 `metallicFactor` / `roughnessFactor`，并为原版静态发光方块（火把、灯笼、萤石、海晶灯、火焰、末地传送门、岩浆及按 `lit` / `charges` / `pickles` / `berries` 条件发光的红石灯、蜡烛、铜灯、重生锚等）与自定义光源模型输出 `emissiveFactor`、同索引 `emissiveTexture` 及标准 **`KHR_materials_emissive_strength`** 扩展（强度默认 `3.0`，支持 `[0.0, 100.0]` 调节，且不污染 `extensionsRequired`）；同时不再对草/花/水面等 `shade=false` 非光源表面附加 `KHR_materials_unlit`，确保在 Blender Cycles/EEVEE 等物理渲染器中正常受光、产生阴影与高光反射。
- **两种贴图模式（`ExportTextureMode`）**：
  - `BAKED_ATLAS`（默认）：使用 `NEAREST` 采样并保留 `1` 像素拉伸边界的单张图集（`.glb` 内嵌至二进制缓冲，`.gltf` 写出 `{baseName}_atlas.png`）。
  - `SEPARATE_TEXTURES`：从源图集提取无 `1` 像素边界的独立方块贴图与独立合成遮罩贴图，使用 `NEAREST_MIPMAP_LINEAR` 采样器以适配引擎 Mipmapping 与高分辨率材质包；`.gltf` 模式写出至 `textures/<namespace>/<path>.png` 相对目录，`.glb` 模式以多段 `image/png` `bufferView` 内嵌。
- **资产级几何选项与元数据清单**：
  - `capSelectionBoundaries(true)`：强制保留选区及三维裁剪盒 X/Y/Z 六面切面，使相邻分块或局部抠出的建筑体可封闭截面。
  - `solidLeaves(true)`：将原版及标准 Mod 树叶（`*_leaves`）转为不透明暗底实心并剔除树冠内部冗余面。
  - `excludedBlockIds(...)`：在读取与邻域剔除阶段过滤指定方块（如水体、基岩或隐形辅助方块），自动露出被遮挡的内壁面。
  - `writeMetadataSidecar(true)`：同事务写出 `{baseName}.export.json`（`schemaVersion = 1`），记录选区范围、`originOffset` 平移向量（满足 `exportedPos = worldPos + originOffset`）、`options`（含 `materialProfile`、`emissiveStrength` 及已配置的 `minX..maxZ`）、相对文件清单、警告汇总及统计信息（`ENHANCED_PBR` 额外输出 `emissiveMaterialCount`；`PER_BLOCK_INSTANCED` 输出 `prototypeCount` 与 `instanceCount`；`PER_BLOCK_NODES` 额外输出 `groupCount`）。
  - 可传入 `SceneExportProgress` 监听 `LOADING_CHUNKS`、`PREPARING_TEXTURES`、`BUILDING_MESH`、`WRITING_EXPORT`、`COMMITTING` 各阶段进度。

```java
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.sdk.ExportGranularity;
import com.mcworldexplorer.sdk.ExportMaterialProfile;
import com.mcworldexplorer.sdk.ExportOriginMode;
import com.mcworldexplorer.sdk.ExportTextureMode;
import com.mcworldexplorer.sdk.McWorld;
import com.mcworldexplorer.sdk.SceneBuildRequest;
import com.mcworldexplorer.sdk.SceneExportFormat;
import com.mcworldexplorer.sdk.SceneExportOptions;
import com.mcworldexplorer.sdk.SceneExportResult;
import com.mcworldexplorer.sdk.SceneExporter;
import com.mcworldexplorer.sdk.WorldExplorerSdk;
import com.mcworldexplorer.voxel.data.ChunkRectangle;

import java.nio.file.Path;
import java.util.List;

public class GltfExportExample {
    public static void main(String[] args) throws Exception {
        McWorld world = WorldExplorerSdk.openWorld(Path.of("path/to/your_world"));
        SceneBuildRequest request = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 1, 1))
                .dimensionId(WorldDimension.OVERWORLD_ID)
                .clientJar(Path.of("path/to/1.21.5.jar"), "1.21.5")
                .build();

        // 示例 A：Blender 拆件工作流（逐方块独立节点 + 精确三维 Block AABB 局部扣取 + 增强 PBR 自发光）
        SceneExportOptions nodesOptions = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .textureMode(ExportTextureMode.BAKED_ATLAS)
                .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                .emissiveStrength(4.0)
                .blockBox(4, 64, 4, 24, 90, 24)
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult nodesResult = world.exportScene(
                request,
                Path.of("exports"),
                "spawn_blender_nodes",
                SceneExporter.forFormat(SceneExportFormat.GLB),
                nodesOptions,
                (stage, completed, total, message) ->
                        System.out.printf("[%s %d/%d] %s%n", stage, completed, total, message));

        // 示例 B：按方块类型分节点合批 + 独立贴图目录 + 六面边界封口 + 增强 PBR 材质
        SceneExportOptions typeOptions = SceneExportOptions.builder()
                .originMode(ExportOriginMode.ANCHOR)
                .granularity(ExportGranularity.PER_BLOCK_TYPE)
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                .emissiveStrength(3.0)
                .capSelectionBoundaries(true)
                .solidLeaves(true)
                .yRange(60, 140)
                .excludedBlockIds(List.of("minecraft:water", "minecraft:flowing_water", "minecraft:bedrock"))
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult typeResult = world.exportScene(
                request,
                Path.of("exports/by_type"),
                "spawn_by_type",
                SceneExporter.forFormat(SceneExportFormat.GLTF),
                typeOptions);

        // 示例 C：引擎 GPU 实例化 .glb（EXT_mesh_gpu_instancing + node.extras）
        SceneExportOptions instancedOptions = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult instancedResult = world.exportScene(
                request,
                Path.of("exports"),
                "spawn_instanced",
                SceneExporter.forFormat(SceneExportFormat.GLB),
                instancedOptions);

        System.out.println("Blender Nodes GLB: " + nodesResult.primaryFile());
        System.out.println("Block Type GLTF: " + typeResult.primaryFile() + " (aux=" + typeResult.auxiliaryFiles().size() + ")");
        System.out.println("Instanced GLB: " + instancedResult.primaryFile());
    }
}
```

> 注：`WavefrontObjExporter` 已完整支持 `ExportOriginMode`（`ANCHOR`/`CENTERED`/`WORLD`）、`[minX, maxX] × [minY, maxY] × [minZ, maxZ]` 精确三维裁剪、`capSelectionBoundaries`、`solidLeaves`、`excludedBlockIds`、`writeMetadataSidecar` 与 `SceneExportProgress`；在传入非 `MERGED_SURFACE` 粒度、`ExportTextureMode.SEPARATE_TEXTURES` 或非 `ExportMaterialProfile.STANDARD` 材质配置时会立即抛出 `UnsupportedOperationException`（fail-fast），避免静默忽略配置。

### 4. 无头二维地图 PNG 导出

直接从 Region 文件无头采样并渲染带高度阴影的二维俯视图，不写入任何磁盘缓存：

```java
import com.mcworldexplorer.preview.PreviewLayer;
import com.mcworldexplorer.sdk.MapRenderRequest;
import com.mcworldexplorer.sdk.McWorld;
import com.mcworldexplorer.sdk.WorldExplorerSdk;

import java.nio.file.Path;

public class MapPngExample {
    public static void main(String[] args) throws Exception {
        McWorld world = WorldExplorerSdk.openWorld(Path.of("path/to/your_world"));

        MapRenderRequest request = MapRenderRequest.builder(-256, -256, 255, 255)
                .layer(PreviewLayer.surfaceOverview())
                .blocksPerPixel(1)
                .build();

        Path png = world.exportMapPng(request, Path.of("exports/overworld_map.png"));
        System.out.println("Map PNG: " + png);
    }
}
```

### 5. 直接访问三维网格数据（`VoxelSceneSnapshot`）

如需自行接入其他渲染引擎或格式转换器，可调用 `world.buildScene(request)` 获取不可变的 `VoxelSceneSnapshot`，按区块遍历 `ChunkMeshSnapshot` 与 `MeshBatch`（含顶点坐标、法线、索引、基础 UV、逐顶点群系 RGB 以及可选双层遮罩 UV 与 RGB）。
