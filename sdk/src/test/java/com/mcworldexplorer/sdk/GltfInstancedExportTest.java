package com.mcworldexplorer.sdk;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class GltfInstancedExportTest {

    @TempDir
    Path tempDir;

    @Test
    void exportsDeduplicatedPrototypesFullBlockGeometryBiomesEntitiesFluidsAndModBlocks() throws Exception {
        Path worldDir = createRichInstancedWorld(tempDir.resolve("rich_world"));
        Path instanceDir = tempDir.resolve("instance_dir");
        Files.createDirectories(instanceDir);
        Files.writeString(instanceDir.resolve("options.txt"), "biomeBlendRadius:0\n", StandardCharsets.UTF_8);
        Path clientJar = createRichSyntheticClientJar(instanceDir.resolve("client-1.20.4.jar"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);

        SceneBuildRequest req = SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.20.4")
                .instanceDirectory(instanceDir)
                .build();

        // 1. Export .glb with BAKED_ATLAS + sidecar metadata
        SceneExportOptions glbOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .textureMode(ExportTextureMode.BAKED_ATLAS)
                .originMode(ExportOriginMode.ANCHOR)
                .writeMetadataSidecar(true)
                .build();
        Path glbDir = tempDir.resolve("instanced_glb");
        SceneExportResult glbRes = world.exportScene(req, glbDir, "scene_inst", GltfSceneExporter.glb(), glbOpts);

        // Expected total non-air instances:
        // Chunk (0,0): 27 stones (3x3x3) + 1 stairs(north) + 1 stairs(east) + 1 grass_block + 1 oak_leaves
        //            + 1 chest + 1 oak_sign + 1 still water + 1 flowing water + 1 create:andesite_casing = 36
        // Chunk (1,0): 1 grass_block + 1 oak_leaves = 2
        // Total = 38 blocks
        ParsedGltf glb = parseGlb(Files.readAllBytes(glbRes.primaryFile()));
        verifyInstancingContract(glb.json(), glb.bin(), 38);

        // Verify sidecar statistics include prototypeCount and instanceCount.
        JsonObject glbMeta = JsonParser.parseString(
                Files.readString(glbRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject stats = glbMeta.getAsJsonObject("statistics");
        int protoCount = stats.get("prototypeCount").getAsInt();
        long instanceCount = stats.get("instanceCount").getAsLong();
        assertEquals(38L, instanceCount);
        assertEquals(38L, stats.get("blockCount").getAsLong());
        assertEquals(glb.json().getAsJsonArray("nodes").size(), protoCount);
        assertEquals(glbRes.vertexCount(), stats.get("vertexCount").getAsInt());
        assertEquals(glbRes.faceCount(), stats.get("faceCount").getAsInt());
        assertEquals(glbRes.materialCount(), stats.get("materialCount").getAsInt());

        // Verify 3x3x3 stone cluster: interior center block (8, 65, 8) was NOT neighbor-culled and shares 1 prototype.
        JsonObject stoneNode = findSingleNodeByBlockId(glb.json(), "minecraft:stone");
        JsonObject stoneExtras = stoneNode.getAsJsonObject("extras");
        assertEquals(27, stoneExtras.get("instanceCount").getAsInt());
        assertFalse(stoneExtras.has("biomeTintHex"));
        assertTrue(stoneExtras.getAsJsonObject("properties").entrySet().isEmpty());
        assertTrue(containsWorldPos(stoneExtras.getAsJsonArray("worldPositions"), 8, 65, 8),
                "Surrounded interior stone block must still be exported as an instance");

        // Verify full 6-face / 12-triangle prototype mesh for stone (24 vertices, 36 indices).
        JsonObject stoneMesh = glb.json().getAsJsonArray("meshes").get(stoneNode.get("mesh").getAsInt()).getAsJsonObject();
        JsonObject stonePrim = stoneMesh.getAsJsonArray("primitives").get(0).getAsJsonObject();
        assertEquals(24, glb.json().getAsJsonArray("accessors")
                .get(stonePrim.getAsJsonObject("attributes").get("POSITION").getAsInt())
                .getAsJsonObject().get("count").getAsInt());
        assertEquals(36, glb.json().getAsJsonArray("accessors")
                .get(stonePrim.get("indices").getAsInt())
                .getAsJsonObject().get("count").getAsInt());

        // Verify stair orientations split into 2 prototypes with clean properties.
        List<JsonObject> stairNodes = findNodesByBlockId(glb.json(), "minecraft:oak_stairs");
        assertEquals(2, stairNodes.size());
        List<String> stairFacings = stairNodes.stream()
                .map(n -> n.getAsJsonObject("extras").getAsJsonObject("properties").get("facing").getAsString())
                .sorted()
                .toList();
        assertEquals(List.of("east", "north"), stairFacings);

        // Verify cross-biome grass_block splits into 2 prototypes with distinct biome tints and linear COLOR_0 on top only.
        List<JsonObject> grassNodes = findNodesByBlockId(glb.json(), "minecraft:grass_block");
        assertEquals(2, grassNodes.size());
        List<String> grassHexes = grassNodes.stream()
                .map(n -> n.getAsJsonObject("extras").get("biomeTintHex").getAsString())
                .sorted()
                .toList();
        assertEquals(List.of("#4C763C", "#91BD59"), grassHexes);

        for (JsonObject gNode : grassNodes) {
            int expectedRgb = Integer.parseInt(
                    gNode.getAsJsonObject("extras").get("biomeTintHex").getAsString().substring(1), 16);
            int biomeAcc = gNode.getAsJsonObject("extensions")
                    .getAsJsonObject("EXT_mesh_gpu_instancing")
                    .getAsJsonObject("attributes")
                    .get("_MCWE_BIOME_RGB")
                    .getAsInt();
            float[] instRgb = readFloatAccessor(glb.json(), glb.bin(), biomeAcc, 3);
            assertEquals(srgbToLinear((expectedRgb >>> 16) & 0xFF), instRgb[0], 1e-5f);
            assertEquals(srgbToLinear((expectedRgb >>> 8) & 0xFF), instRgb[1], 1e-5f);
            assertEquals(srgbToLinear(expectedRgb & 0xFF), instRgb[2], 1e-5f);

            JsonObject gPrim = glb.json().getAsJsonArray("meshes").get(gNode.get("mesh").getAsInt())
                    .getAsJsonObject().getAsJsonArray("primitives").get(0).getAsJsonObject();
            float[] normals = readFloatAccessor(glb.json(), glb.bin(),
                    gPrim.getAsJsonObject("attributes").get("NORMAL").getAsInt(), 3);
            float[] colors = readFloatAccessor(glb.json(), glb.bin(),
                    gPrim.getAsJsonObject("attributes").get("COLOR_0").getAsInt(), 3);

            boolean sawTintedTop = false;
            boolean sawUntintedBottom = false;
            for (int v = 0; v < normals.length / 3; v++) {
                float ny = normals[v * 3 + 1];
                if (ny > 0.9f) {
                    assertEquals(srgbToLinear((expectedRgb >>> 16) & 0xFF), colors[v * 3], 1e-5f);
                    assertEquals(srgbToLinear((expectedRgb >>> 8) & 0xFF), colors[v * 3 + 1], 1e-5f);
                    assertEquals(srgbToLinear(expectedRgb & 0xFF), colors[v * 3 + 2], 1e-5f);
                    sawTintedTop = true;
                } else if (ny < -0.9f) {
                    assertEquals(1.0f, colors[v * 3], 1e-5f);
                    assertEquals(1.0f, colors[v * 3 + 1], 1e-5f);
                    assertEquals(1.0f, colors[v * 3 + 2], 1e-5f);
                    sawUntintedBottom = true;
                }
            }
            assertTrue(sawTintedTop && sawUntintedBottom);
        }

        // Verify cross-biome oak_leaves splits into 2 prototypes.
        assertEquals(2, findNodesByBlockId(glb.json(), "minecraft:oak_leaves").size());

        // Verify still water & flowing water split into distinct prototypes with distinct fluid geometry.
        List<JsonObject> waterNodes = findNodesByBlockId(glb.json(), "minecraft:water");
        assertEquals(2, waterNodes.size());

        // Verify chest, sign (BlockEntity), and mod block are present without leaking internal __mcwe_* keys.
        assertEquals(1, findNodesByBlockId(glb.json(), "minecraft:chest").size());
        assertEquals(1, findNodesByBlockId(glb.json(), "minecraft:oak_sign").size());
        assertEquals(1, findNodesByBlockId(glb.json(), "create:andesite_casing").size());

        // 2. Export .gltf with SEPARATE_TEXTURES + sidecar metadata
        SceneExportOptions gltfSepOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .originMode(ExportOriginMode.ANCHOR)
                .writeMetadataSidecar(true)
                .build();
        Path gltfDir = tempDir.resolve("instanced_gltf_sep");
        SceneExportResult gltfRes = world.exportScene(req, gltfDir, "scene_sep", GltfSceneExporter.gltf(), gltfSepOpts);
        ParsedGltf gltfSep = parseGltfFile(gltfRes.primaryFile(), gltfDir);
        verifyInstancingContract(gltfSep.json(), gltfSep.bin(), 38);
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/stone.png")));
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/create/block/andesite_casing.png")));
    }

    @Test
    void supportsAllThreeOriginModesAtMillionBlockCoordinates() throws Exception {
        // Chunk (62500, -62500) -> anchorWorld (1_000_000, -1_000_000)
        Path worldDir = tempDir.resolve("million_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Million Instanced World");
        writeBlocksInSection(
                worldDir.resolve("region/r.1953.-1954.mca"),
                62500, -62500,
                Math.floorMod(62500, 32), Math.floorMod(-62500, 32),
                4, // section Y = 4 -> Y = 64..79
                "fixture:plains_like",
                Map.of(
                        blockIndex(2, 0, 3), Map.entry("minecraft:stone", Map.of()),  // (1_000_002, 64, -999_997)
                        blockIndex(6, 4, 7), Map.entry("minecraft:stone", Map.of())   // (1_000_006, 68, -999_993)
                ),
                List.of());

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(62500, -62500, 62500, -62500);
        SceneBuildRequest req = SceneBuildRequest.builder(area).build();

        for (ExportOriginMode mode : ExportOriginMode.values()) {
            Path outDir = tempDir.resolve("million_" + mode.name());
            SceneExportOptions opts = SceneExportOptions.builder()
                    .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                    .originMode(mode)
                    .writeMetadataSidecar(true)
                    .build();
            SceneExportResult res = world.exportScene(req, outDir, "million", GltfSceneExporter.glb(), opts);
            ParsedGltf parsed = parseGlb(Files.readAllBytes(res.primaryFile()));
            JsonObject meta = JsonParser.parseString(
                    Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();

            JsonObject offsetObj = meta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
            double ox = offsetObj.get("x").getAsDouble();
            double oy = offsetObj.get("y").getAsDouble();
            double oz = offsetObj.get("z").getAsDouble();

            JsonObject node = findSingleNodeByBlockId(parsed.json(), "minecraft:stone");
            double nx = 0.0, ny = 0.0, nz = 0.0;
            if (node.has("translation")) {
                JsonArray tr = node.getAsJsonArray("translation");
                nx = tr.get(0).getAsDouble();
                ny = tr.get(1).getAsDouble();
                nz = tr.get(2).getAsDouble();
            } else {
                assertEquals(ExportOriginMode.ANCHOR, mode);
            }

            int transAcc = node.getAsJsonObject("extensions")
                    .getAsJsonObject("EXT_mesh_gpu_instancing")
                    .getAsJsonObject("attributes")
                    .get("TRANSLATION")
                    .getAsInt();
            float[] instTrans = readFloatAccessor(parsed.json(), parsed.bin(), transAcc, 3);
            JsonArray worldPosArr = node.getAsJsonObject("extras").getAsJsonArray("worldPositions");
            assertEquals(6, worldPosArr.size());

            for (int i = 0; i < 2; i++) {
                long wx = worldPosArr.get(i * 3).getAsLong();
                long wy = worldPosArr.get(i * 3 + 1).getAsLong();
                long wz = worldPosArr.get(i * 3 + 2).getAsLong();

                double finalX = nx + instTrans[i * 3];
                double finalY = ny + instTrans[i * 3 + 1];
                double finalZ = nz + instTrans[i * 3 + 2];

                assertEquals(wx + ox, finalX, 1e-5);
                assertEquals(wy + oy, finalY, 1e-5);
                assertEquals(wz + oz, finalZ, 1e-5);
            }
        }
    }

    @Test
    void enforcesMaxInstancedBlocksLimitCancellationCleanupAndSnapshotRejection() throws Exception {
        // 1. Over-limit check: 3 chunks x 22 uniform solid stone sections = 66 sections = 270,336 > 250,000
        Path hugeWorldDir = tempDir.resolve("huge_world");
        Files.createDirectories(hugeWorldDir.resolve("region"));
        writeLevelDat(hugeWorldDir, "Huge World");
        Path hugeRegion = hugeWorldDir.resolve("region/r.0.0.mca");
        for (int cx = 0; cx < 3; cx++) {
            writeUniformSectionsChunk(hugeRegion, cx, 0, "minecraft:stone", -4, 17); // 22 sections per chunk -> 66 total
        }
        McWorld hugeWorld = WorldExplorerSdk.openWorld(hugeWorldDir);
        SceneBuildRequest hugeReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 2, 0)).build();
        SceneExportOptions instOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .build();
        Path overLimitDir = tempDir.resolve("over_limit_out");
        IOException limitEx = assertThrows(IOException.class,
                () -> hugeWorld.exportScene(hugeReq, overLimitDir, "too_big", GltfSceneExporter.glb(), instOpts));
        assertTrue(limitEx.getMessage().contains("250000") || limitEx.getMessage().contains("250_000"));
        assertTrue(limitEx.getMessage().contains("MERGED_SURFACE"));
        assertDirectoryClean(overLimitDir);

        // 2. Snapshot rejection before any I/O
        VoxelSceneSnapshot snapshot = hugeWorld.buildScene(ChunkRectangle.target(0, 0, 0, 0));
        Path snapOutDir = tempDir.resolve("snapshot_rejected");
        assertThrows(UnsupportedOperationException.class,
                () -> GltfSceneExporter.glb().exportScene(snapshot, snapOutDir, "nope", instOpts));
        assertFalse(Files.exists(snapOutDir));

        // 3. Cooperative cancellation mid-collection and mid-writing leaves zero leftovers
        Path smallWorldDir = createRichInstancedWorld(tempDir.resolve("cancel_inst_world"));
        McWorld smallWorld = WorldExplorerSdk.openWorld(smallWorldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);

        AtomicBoolean cancelCollect = new AtomicBoolean(false);
        Path cancelCollectDir = tempDir.resolve("cancel_collect_out");
        assertThrows(CancellationException.class, () -> smallWorld.exportScene(
                SceneBuildRequest.builder(area).cancellation(cancelCollect::get).build(),
                cancelCollectDir,
                "aborted",
                GltfSceneExporter.glb(),
                instOpts,
                (stage, completed, total, msg) -> {
                    if (stage == SceneExportProgress.Stage.BUILDING_MESH && completed >= 1) {
                        cancelCollect.set(true);
                    }
                }));
        assertDirectoryClean(cancelCollectDir);

        AtomicBoolean cancelWrite = new AtomicBoolean(false);
        Path cancelWriteDir = tempDir.resolve("cancel_write_out");
        assertThrows(CancellationException.class, () -> smallWorld.exportScene(
                SceneBuildRequest.builder(area).cancellation(cancelWrite::get).build(),
                cancelWriteDir,
                "aborted_write",
                GltfSceneExporter.gltf(),
                SceneExportOptions.builder()
                        .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                        .writeMetadataSidecar(true)
                        .build(),
                (stage, completed, total, msg) -> {
                    if (stage == SceneExportProgress.Stage.WRITING_EXPORT && completed >= 1) {
                        cancelWrite.set(true);
                    }
                }));
        assertDirectoryClean(cancelWriteDir);
    }

    @Test
    void yRangeClipsInstancedExportAndReducesBlockCountBelowLimit() throws Exception {
        Path worldDir = tempDir.resolve("yrange_inst_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Y Range Instanced World");
        Path region = worldDir.resolve("region/r.0.0.mca");
        // 3 chunks x 22 uniform stone sections (-4..17) = 270,336 blocks (> 250,000 limit without clipping)
        for (int cx = 0; cx < 3; cx++) {
            writeUniformSectionsChunk(region, cx, 0, "minecraft:stone", -4, 17);
        }
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 2, 0)).build();

        // Clip to Y=[0, 31] -> 2 sections per chunk -> 3 * 2 * 4096 = 24,576 blocks
        SceneExportOptions clippedOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .yRange(0, 31)
                .writeMetadataSidecar(true)
                .build();
        Path outDir = tempDir.resolve("yrange_inst_out");
        SceneExportResult res = world.exportScene(req, outDir, "clipped_inst", GltfSceneExporter.glb(), clippedOpts);
        ParsedGltf parsed = parseGlb(Files.readAllBytes(res.primaryFile()));
        verifyInstancingContract(parsed.json(), parsed.bin(), 24_576L);

        JsonObject stoneNode = findSingleNodeByBlockId(parsed.json(), "minecraft:stone");
        JsonArray worldPos = stoneNode.getAsJsonObject("extras").getAsJsonArray("worldPositions");
        for (int i = 0; i < worldPos.size(); i += 3) {
            int y = worldPos.get(i + 1).getAsInt();
            assertTrue(y >= 0 && y <= 31, "Clipped world Y out of [0, 31]: " + y);
        }

        JsonObject meta = JsonParser.parseString(
                Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(0, meta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(31, meta.getAsJsonObject("options").get("maxY").getAsInt());
        assertEquals(24_576L, meta.getAsJsonObject("statistics").get("instanceCount").getAsLong());
    }

    @Test
    void crossChunkBlockBoxClipsInstancedExportAndBypassesOverLimit() throws Exception {
        // Cross-chunk structure across (0,0) and (1,0), plus unrelated chunk (2,0)
        Path worldDir = tempDir.resolve("cross_aabb_inst_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Cross AABB Instanced World");
        Path region = worldDir.resolve("region/r.0.0.mca");

        Map<Integer, Map.Entry<String, Map<String, String>>> c0 = new LinkedHashMap<>();
        Map<Integer, Map.Entry<String, Map<String, String>>> c1 = new LinkedHashMap<>();
        for (int y = 0; y <= 2; y++) {
            for (int z = 7; z <= 9; z++) {
                for (int wx = 14; wx <= 17; wx++) {
                    if (wx < 16) {
                        c0.put(blockIndex(wx, y, z), Map.entry("minecraft:stone", Map.of()));
                    } else {
                        c1.put(blockIndex(wx - 16, y, z), Map.entry("minecraft:stone", Map.of()));
                    }
                }
            }
        }
        c0.put(blockIndex(2, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "north")));
        writeBlocksInSection(region, 0, 0, 0, 0, 4, "fixture:plains_like", c0, List.of());
        writeBlocksInSection(region, 1, 0, 1, 0, 4, "fixture:plains_like", c1, List.of());
        writeBlocksInSection(region, 2, 0, 2, 0, 4, "fixture:plains_like",
                Map.of(blockIndex(4, 0, 4), Map.entry("minecraft:grass_block", Map.of())), List.of());

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 2, 0)).build();
        SceneExportOptions boxOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .blockBox(15L, 64, 7L, 16L, 65, 8L) // 2 x 2 x 2 = 8 blocks across chunks (0,0) & (1,0)
                .writeMetadataSidecar(true)
                .build();
        SceneExportResult res = world.exportScene(
                req, tempDir.resolve("cross_inst_out"), "cross_inst", GltfSceneExporter.glb(), boxOpts);
        ParsedGltf parsed = parseGlb(Files.readAllBytes(res.primaryFile()));
        verifyInstancingContract(parsed.json(), parsed.bin(), 8L);

        JsonObject stoneNode = findSingleNodeByBlockId(parsed.json(), "minecraft:stone");
        JsonArray worldPos = stoneNode.getAsJsonObject("extras").getAsJsonArray("worldPositions");
        assertEquals(24, worldPos.size());
        for (int i = 0; i < worldPos.size(); i += 3) {
            long wx = worldPos.get(i).getAsLong();
            long wy = worldPos.get(i + 1).getAsLong();
            long wz = worldPos.get(i + 2).getAsLong();
            assertTrue(wx >= 15L && wx <= 16L);
            assertTrue(wy >= 64L && wy <= 65L);
            assertTrue(wz >= 7L && wz <= 8L);
        }

        JsonObject meta = JsonParser.parseString(
                Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, meta.getAsJsonObject("selection").get("chunkCount").getAsInt());
        assertEquals(15L, meta.getAsJsonObject("options").get("minX").getAsLong());
        assertEquals(16L, meta.getAsJsonObject("options").get("maxX").getAsLong());
        assertEquals(7L, meta.getAsJsonObject("options").get("minZ").getAsLong());
        assertEquals(8L, meta.getAsJsonObject("options").get("maxZ").getAsLong());

        // Over-limit world (270,336 blocks > 250,000) succeeds when cropped via cross-chunk blockBox to 64 blocks
        Path hugeWorldDir = tempDir.resolve("huge_aabb_inst_world");
        Files.createDirectories(hugeWorldDir.resolve("region"));
        writeLevelDat(hugeWorldDir, "Huge AABB Instanced World");
        Path hugeRegion = hugeWorldDir.resolve("region/r.0.0.mca");
        for (int cx = 0; cx < 3; cx++) {
            writeUniformSectionsChunk(hugeRegion, cx, 0, "minecraft:stone", -4, 17);
        }
        McWorld hugeWorld = WorldExplorerSdk.openWorld(hugeWorldDir);
        SceneBuildRequest hugeReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 2, 0)).build();
        SceneExportOptions hugeBoxOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .blockBox(14L, 0, 6L, 17L, 3, 9L)
                .writeMetadataSidecar(true)
                .build();
        SceneExportResult hugeBoxRes = hugeWorld.exportScene(
                hugeReq, tempDir.resolve("huge_cropped_inst"), "cropped_inst", GltfSceneExporter.glb(), hugeBoxOpts);
        ParsedGltf hugeParsed = parseGlb(Files.readAllBytes(hugeBoxRes.primaryFile()));
        verifyInstancingContract(hugeParsed.json(), hugeParsed.bin(), 64L);
    }

    private static void verifyInstancingContract(JsonObject root, byte[] bin, long expectedTotalInstances) {
        assertEquals("2.0", root.getAsJsonObject("asset").get("version").getAsString());
        assertFalse(root.has("extensionsRequired"));
        JsonArray extUsed = root.getAsJsonArray("extensionsUsed");
        assertNotNull(extUsed);
        List<String> usedList = new ArrayList<>();
        for (JsonElement e : extUsed) {
            usedList.add(e.getAsString());
        }
        assertTrue(usedList.contains("EXT_mesh_gpu_instancing"));

        JsonArray bufferViews = root.getAsJsonArray("bufferViews");
        JsonArray accessors = root.getAsJsonArray("accessors");
        JsonArray nodes = root.getAsJsonArray("nodes");
        assertTrue(nodes.size() > 0);

        long countedInstances = 0;
        for (JsonElement el : nodes) {
            JsonObject node = el.getAsJsonObject();
            assertTrue(node.has("mesh"));
            JsonObject instExt = node.getAsJsonObject("extensions").getAsJsonObject("EXT_mesh_gpu_instancing");
            JsonObject attrs = instExt.getAsJsonObject("attributes");
            int transAccIdx = attrs.get("TRANSLATION").getAsInt();
            int biomeAccIdx = attrs.get("_MCWE_BIOME_RGB").getAsInt();

            // Instance attribute bufferViews MUST NOT have "target".
            JsonObject transAcc = accessors.get(transAccIdx).getAsJsonObject();
            JsonObject biomeAcc = accessors.get(biomeAccIdx).getAsJsonObject();
            assertEquals("VEC3", transAcc.get("type").getAsString());
            assertEquals(5126, transAcc.get("componentType").getAsInt());
            assertTrue(transAcc.has("min") && transAcc.has("max"));
            assertFalse(bufferViews.get(transAcc.get("bufferView").getAsInt()).getAsJsonObject().has("target"),
                    "Instance TRANSLATION bufferView must omit target");

            assertEquals("VEC3", biomeAcc.get("type").getAsString());
            assertEquals(5126, biomeAcc.get("componentType").getAsInt());
            assertFalse(bufferViews.get(biomeAcc.get("bufferView").getAsInt()).getAsJsonObject().has("target"),
                    "Instance _MCWE_BIOME_RGB bufferView must omit target");

            JsonObject extras = node.getAsJsonObject("extras");
            assertTrue(extras.has("blockId"));
            assertTrue(extras.has("properties"));
            JsonObject props = extras.getAsJsonObject("properties");
            for (String propKey : props.keySet()) {
                assertFalse(propKey.startsWith("__mcwe_"), "Internal pseudo-property leaked: " + propKey);
            }
            int instCount = extras.get("instanceCount").getAsInt();
            assertEquals(instCount, transAcc.get("count").getAsInt());
            assertEquals(instCount, biomeAcc.get("count").getAsInt());
            assertEquals(instCount * 3, extras.getAsJsonArray("worldPositions").size());
            countedInstances += instCount;
        }
        assertEquals(expectedTotalInstances, countedInstances);

        for (JsonElement el : bufferViews) {
            JsonObject bv = el.getAsJsonObject();
            int off = bv.get("byteOffset").getAsInt();
            int len = bv.get("byteLength").getAsInt();
            assertEquals(0, off % 4);
            assertTrue(off >= 0 && len > 0 && off + len <= bin.length);
        }
    }

    private static JsonObject findSingleNodeByBlockId(JsonObject root, String blockId) {
        List<JsonObject> matches = findNodesByBlockId(root, blockId);
        assertEquals(1, matches.size(), "Expected single prototype node for " + blockId + ", got " + matches.size());
        return matches.getFirst();
    }

    private static List<JsonObject> findNodesByBlockId(JsonObject root, String blockId) {
        List<JsonObject> matches = new ArrayList<>();
        for (JsonElement el : root.getAsJsonArray("nodes")) {
            JsonObject node = el.getAsJsonObject();
            if (blockId.equals(node.getAsJsonObject("extras").get("blockId").getAsString())) {
                matches.add(node);
            }
        }
        return matches;
    }

    private static boolean containsWorldPos(JsonArray worldPositions, long x, long y, long z) {
        for (int i = 0; i < worldPositions.size(); i += 3) {
            if (worldPositions.get(i).getAsLong() == x
                    && worldPositions.get(i + 1).getAsLong() == y
                    && worldPositions.get(i + 2).getAsLong() == z) {
                return true;
            }
        }
        return false;
    }

    private static Path createRichInstancedWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Rich Instanced World");
        Path region = worldDir.resolve("region/r.0.0.mca");

        Map<Integer, Map.Entry<String, Map<String, String>>> c0Blocks = new LinkedHashMap<>();
        // 3x3x3 solid stone cube at (7..9, 64..66, 7..9) -> local Y=0..2 in section Y=4
        for (int y = 0; y < 3; y++) {
            for (int z = 7; z <= 9; z++) {
                for (int x = 7; x <= 9; x++) {
                    c0Blocks.put(blockIndex(x, y, z), Map.entry("minecraft:stone", Map.of()));
                }
            }
        }
        c0Blocks.put(blockIndex(2, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "north")));
        c0Blocks.put(blockIndex(4, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "east")));
        c0Blocks.put(blockIndex(6, 8, 4), Map.entry("minecraft:grass_block", Map.of()));
        c0Blocks.put(blockIndex(8, 8, 4), Map.entry("minecraft:oak_leaves", Map.of()));
        c0Blocks.put(blockIndex(10, 0, 4), Map.entry("minecraft:chest", Map.of("facing", "north", "type", "single")));
        c0Blocks.put(blockIndex(12, 0, 4), Map.entry("minecraft:oak_sign", Map.of("rotation", "0")));
        c0Blocks.put(blockIndex(2, 8, 12), Map.entry("minecraft:water", Map.of("level", "0")));
        c0Blocks.put(blockIndex(3, 8, 12), Map.entry("minecraft:water", Map.of("level", "4")));
        c0Blocks.put(blockIndex(12, 0, 12), Map.entry("create:andesite_casing", Map.of()));

        CompoundBinaryTag signEntity = CompoundBinaryTag.builder()
                .putString("id", "minecraft:oak_sign")
                .putInt("x", 12)
                .putInt("y", 64)
                .putInt("z", 4)
                .put("front_text", CompoundBinaryTag.builder()
                        .put("messages", ListBinaryTag.builder(BinaryTagTypes.STRING)
                                .add(net.kyori.adventure.nbt.StringBinaryTag.stringBinaryTag("\"Instanced\""))
                                .build())
                        .build())
                .build();

        writeBlocksInSection(region, 0, 0, 0, 0, 4, "fixture:plains_like", c0Blocks, List.of(signEntity));

        Map<Integer, Map.Entry<String, Map<String, String>>> c1Blocks = new LinkedHashMap<>();
        c1Blocks.put(blockIndex(8, 8, 8), Map.entry("minecraft:grass_block", Map.of()));
        c1Blocks.put(blockIndex(10, 8, 8), Map.entry("minecraft:oak_leaves", Map.of()));
        writeBlocksInSection(region, 1, 0, 1, 0, 4, "fixture:swamp_like", c1Blocks, List.of());

        return worldDir;
    }

    private static Path createRichSyntheticClientJar(Path jarPath) throws IOException {
        String cubeAll = "{\"textures\":{\"all\":\"%s\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
                + "\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},"
                + "\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},"
                + "\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},"
                + "\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},"
                + "\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},"
                + "\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        String cubeTinted = "{\"textures\":{\"all\":\"%s\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
                + "\"down\":{\"texture\":\"#all\",\"cullface\":\"down\",\"tintindex\":0},"
                + "\"up\":{\"texture\":\"#all\",\"cullface\":\"up\",\"tintindex\":0},"
                + "\"north\":{\"texture\":\"#all\",\"cullface\":\"north\",\"tintindex\":0},"
                + "\"south\":{\"texture\":\"#all\",\"cullface\":\"south\",\"tintindex\":0},"
                + "\"west\":{\"texture\":\"#all\",\"cullface\":\"west\",\"tintindex\":0},"
                + "\"east\":{\"texture\":\"#all\",\"cullface\":\"east\",\"tintindex\":0}}}]}";
        String grassModel = """
                {
                  "textures": {
                    "bottom": "minecraft:block/dirt",
                    "top": "minecraft:block/grass_block_top",
                    "side": "minecraft:block/grass_block_side",
                    "overlay": "minecraft:block/grass_block_side_overlay"
                  },
                  "elements": [{
                    "from": [0, 0, 0],
                    "to": [16, 16, 16],
                    "faces": {
                      "down": {"texture": "#bottom", "cullface": "down"},
                      "up": {"texture": "#top", "cullface": "up", "tintindex": 0},
                      "north": {"texture": "#side", "cullface": "north"},
                      "south": {"texture": "#side", "cullface": "south"},
                      "west": {"texture": "#side", "cullface": "west"},
                      "east": {"texture": "#side", "cullface": "east"}
                    }
                  }, {
                    "from": [0, 0, 0],
                    "to": [16, 16, 16],
                    "faces": {
                      "north": {"texture": "#overlay", "cullface": "north", "tintindex": 0},
                      "south": {"texture": "#overlay", "cullface": "south", "tintindex": 0},
                      "west": {"texture": "#overlay", "cullface": "west", "tintindex": 0},
                      "east": {"texture": "#overlay", "cullface": "east", "tintindex": 0}
                    }
                  }]
                }
                """;
        String stairsModel = """
                {
                  "textures": {"all": "minecraft:block/oak_planks"},
                  "elements": [
                    {"from": [0, 0, 0], "to": [16, 8, 16], "faces": {
                      "down": {"texture": "#all"}, "up": {"texture": "#all"},
                      "north": {"texture": "#all"}, "south": {"texture": "#all"},
                      "west": {"texture": "#all"}, "east": {"texture": "#all"}
                    }},
                    {"from": [0, 8, 8], "to": [16, 16, 16], "faces": {
                      "down": {"texture": "#all"}, "up": {"texture": "#all"},
                      "north": {"texture": "#all"}, "south": {"texture": "#all"},
                      "west": {"texture": "#all"}, "east": {"texture": "#all"}
                    }}
                  ]
                }
                """;

        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("version.json", utf8("{\"id\":\"1.20.4\",\"world_version\":3700,\"pack_version\":{\"resource\":22}}"));
        entries.put("assets/minecraft/textures/colormap/grass.png", solidPng(256, 256, 0xFF79C05A));
        entries.put("assets/minecraft/textures/colormap/foliage.png", solidPng(256, 256, 0xFF59AE30));

        entries.put("assets/minecraft/textures/block/stone.png", solidPng(16, 16, 0xFF808080));
        entries.put("assets/minecraft/textures/block/oak_planks.png", solidPng(16, 16, 0xFFA2824E));
        entries.put("assets/minecraft/textures/block/dirt.png", solidPng(16, 16, 0xFF8B5A2B));
        entries.put("assets/minecraft/textures/block/grass_block_top.png", solidPng(16, 16, 0xFF949494));
        entries.put("assets/minecraft/textures/block/grass_block_side.png", solidPng(16, 16, 0xFF8B5A2B));
        entries.put("assets/minecraft/textures/block/grass_block_side_overlay.png", halfTransparentPng(0xFFA0A0A0));
        entries.put("assets/minecraft/textures/block/oak_leaves.png", halfTransparentPng(0xFF888888));
        entries.put("assets/minecraft/textures/block/water_still.png", solidPng(16, 16, 0xC0FFFFFF));
        entries.put("assets/minecraft/textures/block/water_flow.png", solidPng(16, 16, 0xC0EFEFEF));
        entries.put("assets/minecraft/textures/entity/chest/normal.png", solidPng(64, 64, 0xFF9C6B30));
        entries.put("assets/minecraft/textures/entity/signs/oak.png", solidPng(64, 32, 0xFFB08A52));
        entries.put("assets/create/textures/block/andesite_casing.png", solidPng(16, 16, 0xFF9A9A9A));

        entries.put("assets/minecraft/blockstates/stone.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}"));
        entries.put("assets/minecraft/models/block/stone.json",
                utf8(cubeAll.formatted("minecraft:block/stone")));

        entries.put("assets/minecraft/blockstates/oak_stairs.json",
                utf8("{\"variants\":{\"facing=north\":{\"model\":\"minecraft:block/oak_stairs\"},"
                        + "\"facing=east\":{\"model\":\"minecraft:block/oak_stairs\",\"y\":90}}}"));
        entries.put("assets/minecraft/models/block/oak_stairs.json", utf8(stairsModel));

        entries.put("assets/minecraft/blockstates/grass_block.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/grass_block\"}}}"));
        entries.put("assets/minecraft/models/block/grass_block.json", utf8(grassModel));

        entries.put("assets/minecraft/blockstates/oak_leaves.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/oak_leaves\"}}}"));
        entries.put("assets/minecraft/models/block/oak_leaves.json",
                utf8(cubeTinted.formatted("minecraft:block/oak_leaves")));

        entries.put("assets/minecraft/blockstates/water.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/water\"}}}"));
        entries.put("assets/minecraft/models/block/water.json",
                utf8("{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"));

        entries.put("assets/create/blockstates/andesite_casing.json",
                utf8("{\"variants\":{\"\":{\"model\":\"create:block/andesite_casing\"}}}"));
        entries.put("assets/create/models/block/andesite_casing.json",
                utf8(cubeAll.formatted("create:block/andesite_casing")));

        entries.put("data/fixture/worldgen/biome/plains_like.json",
                utf8("{\"temperature\":0.8,\"downfall\":0.4,\"effects\":{\"grass_color\":9551193,\"foliage_color\":7842608,\"water_color\":4159204}}"));
        entries.put("data/fixture/worldgen/biome/swamp_like.json",
                utf8("{\"temperature\":0.8,\"downfall\":0.9,\"effects\":{\"grass_color\":5011004,\"foliage_color\":6975545,\"water_color\":6388580}}"));

        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return jarPath;
    }

    private static void writeLevelDat(Path worldDir, String levelName) throws IOException {
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.20.4")
                .putInt("Id", 3700)
                .build();
        CompoundBinaryTag overworldDim = CompoundBinaryTag.builder()
                .put("type", CompoundBinaryTag.builder()
                        .putInt("min_y", -64)
                        .putInt("height", 384)
                        .build())
                .build();
        CompoundBinaryTag worldGen = CompoundBinaryTag.builder()
                .putLong("seed", 0L)
                .put("dimensions", CompoundBinaryTag.builder()
                        .put("minecraft:overworld", overworldDim)
                        .build())
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", levelName)
                .putInt("GameType", 1)
                .putInt("SpawnX", 0)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 0)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .put("WorldGenSettings", worldGen)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);
    }

    private static void writeBlocksInSection(
            Path regionPath,
            int chunkX,
            int chunkZ,
            int localChunkX,
            int localChunkZ,
            int sectionY,
            String biomeId,
            Map<Integer, Map.Entry<String, Map<String, String>>> blocks,
            List<CompoundBinaryTag> blockEntities) throws IOException {
        List<Map.Entry<String, Map<String, String>>> palette = new ArrayList<>();
        palette.add(Map.entry("minecraft:air", Map.of()));
        for (Map.Entry<String, Map<String, String>> entry : blocks.values()) {
            if (!palette.contains(entry)) {
                palette.add(entry);
            }
        }
        ListBinaryTag.Builder<CompoundBinaryTag> paletteTag = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        for (Map.Entry<String, Map<String, String>> entry : palette) {
            CompoundBinaryTag.Builder b = CompoundBinaryTag.builder().putString("Name", entry.getKey());
            if (!entry.getValue().isEmpty()) {
                CompoundBinaryTag.Builder props = CompoundBinaryTag.builder();
                entry.getValue().forEach(props::putString);
                b.put("Properties", props.build());
            }
            paletteTag.add(b.build());
        }
        long[] packed = new long[256];
        for (Map.Entry<Integer, Map.Entry<String, Map<String, String>>> entry : blocks.entrySet()) {
            int idx = entry.getKey();
            int paletteIdx = palette.indexOf(entry.getValue());
            packed[idx / 16] |= (long) paletteIdx << ((idx % 16) * 4);
        }

        CompoundBinaryTag biomesTag = CompoundBinaryTag.builder()
                .put("palette", ListBinaryTag.builder(BinaryTagTypes.STRING)
                        .add(net.kyori.adventure.nbt.StringBinaryTag.stringBinaryTag(biomeId))
                        .build())
                .build();
        CompoundBinaryTag section = CompoundBinaryTag.builder()
                .putInt("Y", sectionY)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", paletteTag.build())
                        .putLongArray("data", packed)
                        .build())
                .put("biomes", biomesTag)
                .build();
        CompoundBinaryTag.Builder chunkRoot = CompoundBinaryTag.builder()
                .putInt("DataVersion", 3700)
                .putInt("xPos", chunkX)
                .putInt("zPos", chunkZ)
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build());
        if (!blockEntities.isEmpty()) {
            ListBinaryTag.Builder<CompoundBinaryTag> beList = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
            blockEntities.forEach(beList::add);
            chunkRoot.put("block_entities", beList.build());
        }

        writeChunkPayloadToRegion(regionPath, localChunkX, localChunkZ, chunkRoot.build());
    }

    private static void writeUniformSectionsChunk(
            Path regionPath,
            int chunkX,
            int chunkZ,
            String blockId,
            int minSectionY,
            int maxSectionY) throws IOException {
        ListBinaryTag.Builder<CompoundBinaryTag> sections = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        ListBinaryTag palette = ListBinaryTag.builder(BinaryTagTypes.COMPOUND)
                .add(CompoundBinaryTag.builder().putString("Name", blockId).build())
                .build();
        for (int sy = minSectionY; sy <= maxSectionY; sy++) {
            sections.add(CompoundBinaryTag.builder()
                    .putInt("Y", sy)
                    .put("block_states", CompoundBinaryTag.builder().put("palette", palette).build())
                    .build());
        }
        CompoundBinaryTag chunkRoot = CompoundBinaryTag.builder()
                .putInt("DataVersion", 3700)
                .putInt("xPos", chunkX)
                .putInt("zPos", chunkZ)
                .put("sections", sections.build())
                .build();
        writeChunkPayloadToRegion(regionPath, Math.floorMod(chunkX, 32), Math.floorMod(chunkZ, 32), chunkRoot);
    }

    private static void writeChunkPayloadToRegion(
            Path regionPath, int localChunkX, int localChunkZ, CompoundBinaryTag chunkRoot) throws IOException {
        ByteArrayOutputStream nbtOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(chunkRoot, nbtOut, BinaryTagIO.Compression.NONE);
        byte[] payload = nbtOut.toByteArray();

        byte[] existing = Files.exists(regionPath) ? Files.readAllBytes(regionPath) : new byte[2 * 4096];
        int alignedSectors = ((payload.length + 5) + 4095) / 4096;
        int startSector = existing.length / 4096;
        byte[] grown = java.util.Arrays.copyOf(existing, existing.length + alignedSectors * 4096);
        ByteBuffer buf = ByteBuffer.wrap(grown);
        int slot = localChunkX + localChunkZ * 32;
        buf.putInt(slot * 4, (startSector << 8) | alignedSectors);
        buf.putInt(4096 + slot * 4, 1);
        buf.position(startSector * 4096);
        buf.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(regionPath, grown);
    }

    private static int blockIndex(int x, int y, int z) {
        return y * 256 + z * 16 + x;
    }

    private static void assertDirectoryClean(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            List<Path> entries = stream.filter(p -> !p.equals(dir)).toList();
            assertTrue(entries.isEmpty(), "Expected clean directory, found: " + entries);
        }
    }

    private record ParsedGltf(JsonObject json, byte[] bin) {
    }

    private static ParsedGltf parseGlb(byte[] glbBytes) {
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(12);
        int jsonLen = buf.getInt();
        assertEquals(0x4E4F534A, buf.getInt());
        byte[] jsonBytes = new byte[jsonLen];
        buf.get(jsonBytes);
        JsonObject root = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();

        byte[] bin = new byte[0];
        if (buf.hasRemaining()) {
            int binLen = buf.getInt();
            assertEquals(0x004E4942, buf.getInt());
            bin = new byte[binLen];
            buf.get(bin);
        }
        return new ParsedGltf(root, bin);
    }

    private static ParsedGltf parseGltfFile(Path gltfFile, Path dir) throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(gltfFile, StandardCharsets.UTF_8)).getAsJsonObject();
        byte[] bin = new byte[0];
        if (root.has("buffers")) {
            JsonObject bufObj = root.getAsJsonArray("buffers").get(0).getAsJsonObject();
            bin = Files.readAllBytes(dir.resolve(bufObj.get("uri").getAsString()));
        }
        return new ParsedGltf(root, bin);
    }

    private static float[] readFloatAccessor(JsonObject root, byte[] bin, int accessorIndex, int components) {
        JsonObject acc = root.getAsJsonArray("accessors").get(accessorIndex).getAsJsonObject();
        int bvIdx = acc.get("bufferView").getAsInt();
        int count = acc.get("count").getAsInt();
        int offset = root.getAsJsonArray("bufferViews").get(bvIdx).getAsJsonObject().get("byteOffset").getAsInt();
        ByteBuffer buf = ByteBuffer.wrap(bin, offset, count * components * 4).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[count * components];
        for (int i = 0; i < out.length; i++) {
            out[i] = buf.getFloat();
        }
        return out;
    }

    private static float srgbToLinear(int channel8) {
        double c = channel8 / 255.0;
        return (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] solidPng(int w, int h, int argb) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, argb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static byte[] halfTransparentPng(int argb) throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, y < 8 ? argb : 0x00000000);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
