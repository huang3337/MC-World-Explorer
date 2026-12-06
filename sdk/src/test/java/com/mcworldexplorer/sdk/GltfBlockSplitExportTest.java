package com.mcworldexplorer.sdk;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.resource.BlockModelResolver;
import com.mcworldexplorer.voxel.resource.ModelRule;
import com.mcworldexplorer.voxel.resource.ModelRuleRegistry;
import com.mcworldexplorer.voxel.resource.ResourceLocation;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class GltfBlockSplitExportTest {

    @TempDir
    Path tempDir;

    @Test
    void perBlockNodesExportsHierarchyOccludedInteriorSharedMeshesAndMetadata() throws Exception {
        Path worldDir = createSplitTestWorld(tempDir.resolve("nodes_world"));
        Path instanceDir = tempDir.resolve("nodes_instance");
        Files.createDirectories(instanceDir);
        Files.writeString(instanceDir.resolve("options.txt"), "biomeBlendRadius:0\n", StandardCharsets.UTF_8);
        Path clientJar = createSplitClientJar(instanceDir.resolve("client-1.20.4.jar"));
        ModelRuleRegistry rules = ModelRuleRegistry.defaults().with(createCustomPedestalRule());

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);
        SceneBuildRequest req = SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.20.4")
                .instanceDirectory(instanceDir)
                .modelRules(rules)
                .build();

        // 1. Export .glb with BAKED_ATLAS + sidecar metadata
        SceneExportOptions glbOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .textureMode(ExportTextureMode.BAKED_ATLAS)
                .originMode(ExportOriginMode.ANCHOR)
                .writeMetadataSidecar(true)
                .build();
        Path glbDir = tempDir.resolve("nodes_glb");
        SceneExportResult glbRes = world.exportScene(req, glbDir, "split_nodes", GltfSceneExporter.glb(), glbOpts);

        // Chunk (0,0): 26 stone + 1 occluded diamond_block + 2 oak_stairs + 1 grass_block + 1 glass
        //              + 1 oak_leaves + 1 water(still) + 1 water(flowing) + 1 custommod:custom_pedestal = 35
        // Chunk (1,0): 1 grass_block = 1
        // Total = 36 blocks across 8 distinct block IDs
        ParsedGltf glb = parseGlb(Files.readAllBytes(glbRes.primaryFile()));
        verifyGltfCoreCompliance(glb.json(), glb.bin(), false);
        Map<String, List<JsonObject>> childrenByBlockId = verifyBlockNodesHierarchy(glb.json(), 36, 8);

        // Verify occluded center diamond_block at (8, 65, 8) is exported with all 6 faces (24 verts, 36 indices).
        // Under ANCHOR mode, group node rests at minY (64) and child stores relative offset (8, 1, 8).
        JsonObject diamondGroup = findRootGroupNode(glb.json(), "minecraft:diamond_block");
        assertVec3(0.0, 64.0, 0.0, diamondGroup.getAsJsonArray("translation"));
        List<JsonObject> diamondNodes = childrenByBlockId.get("minecraft:diamond_block");
        assertNotNull(diamondNodes);
        assertEquals(1, diamondNodes.size());
        JsonObject diamondNode = diamondNodes.getFirst();
        JsonObject diamondExtras = diamondNode.getAsJsonObject("extras");
        assertEquals("minecraft:diamond_block", diamondExtras.get("blockId").getAsString());
        assertFalse(diamondExtras.has("properties"), "Blocks without properties must omit empty properties map");
        assertEquals(List.of(8L, 65L, 8L), readLongList(diamondExtras.getAsJsonArray("worldPosition")));
        assertVec3(8.0, 1.0, 8.0, diamondNode.getAsJsonArray("translation"));

        JsonObject diamondMesh = glb.json().getAsJsonArray("meshes")
                .get(diamondNode.get("mesh").getAsInt()).getAsJsonObject();
        JsonObject diamondPrim = diamondMesh.getAsJsonArray("primitives").get(0).getAsJsonObject();
        assertEquals(24, glb.json().getAsJsonArray("accessors")
                .get(diamondPrim.getAsJsonObject("attributes").get("POSITION").getAsInt())
                .getAsJsonObject().get("count").getAsInt());
        assertEquals(36, glb.json().getAsJsonArray("accessors")
                .get(diamondPrim.get("indices").getAsInt())
                .getAsJsonObject().get("count").getAsInt());

        // Verify all 26 stone nodes share the exact same mesh index.
        List<JsonObject> stoneNodes = childrenByBlockId.get("minecraft:stone");
        assertNotNull(stoneNodes);
        assertEquals(26, stoneNodes.size());
        Set<Integer> stoneMeshIndices = new HashSet<>();
        for (JsonObject stone : stoneNodes) {
            stoneMeshIndices.add(stone.get("mesh").getAsInt());
            assertFalse(stone.getAsJsonObject("extras").has("properties"));
        }
        assertEquals(1, stoneMeshIndices.size());

        // Verify north & east stairs share parent group block_group_minecraft_oak_stairs but use distinct mesh indices.
        JsonObject stairGroup = findRootGroupNode(glb.json(), "minecraft:oak_stairs");
        assertEquals("block_group_minecraft_oak_stairs", stairGroup.get("name").getAsString());
        assertEquals(2, stairGroup.getAsJsonArray("children").size());
        List<JsonObject> stairChildren = childrenByBlockId.get("minecraft:oak_stairs");
        assertEquals(2, stairChildren.size());
        Set<Integer> stairMeshIndices = new HashSet<>();
        Set<String> stairFacings = new HashSet<>();
        for (JsonObject stair : stairChildren) {
            stairMeshIndices.add(stair.get("mesh").getAsInt());
            JsonObject props = stair.getAsJsonObject("extras").getAsJsonObject("properties");
            assertNotNull(props);
            stairFacings.add(props.get("facing").getAsString());
        }
        assertEquals(2, stairMeshIndices.size());
        assertEquals(Set.of("north", "east"), stairFacings);

        // Verify biome-tinted grass_block carries biomeTintHex and splits across biomes.
        List<JsonObject> grassNodes = childrenByBlockId.get("minecraft:grass_block");
        assertEquals(2, grassNodes.size());
        Set<String> grassHexes = new HashSet<>();
        for (JsonObject grass : grassNodes) {
            grassHexes.add(grass.getAsJsonObject("extras").get("biomeTintHex").getAsString());
        }
        assertEquals(Set.of("#91BD59", "#4C763C"), grassHexes);

        // Verify custom ModelRule block is exported.
        List<JsonObject> customNodes = childrenByBlockId.get("custommod:custom_pedestal");
        assertNotNull(customNodes);
        assertEquals(1, customNodes.size());

        // Verify sidecar metadata statistics.
        JsonObject meta = JsonParser.parseString(
                Files.readString(glbRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject stats = meta.getAsJsonObject("statistics");
        assertEquals(glb.json().getAsJsonArray("meshes").size(), stats.get("prototypeCount").getAsInt());
        assertEquals(36L, stats.get("instanceCount").getAsLong());
        assertEquals(36L, stats.get("blockCount").getAsLong());
        assertEquals(8, stats.get("groupCount").getAsInt());

        // 2. Export .gltf with SEPARATE_TEXTURES
        SceneExportOptions sepOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .writeMetadataSidecar(true)
                .build();
        Path gltfDir = tempDir.resolve("nodes_gltf_sep");
        SceneExportResult gltfRes = world.exportScene(req, gltfDir, "split_nodes_sep", GltfSceneExporter.gltf(), sepOpts);
        ParsedGltf gltfSep = parseGltfFile(gltfRes.primaryFile(), gltfDir);
        verifyGltfCoreCompliance(gltfSep.json(), gltfSep.bin(), false);
        verifyBlockNodesHierarchy(gltfSep.json(), 36, 8);
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/diamond_block.png")));
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/custommod/block/pedestal.png")));

        // 3. yRange clipping filters out Y=64 layer (keeps only Y >= 65)
        SceneExportOptions clippedOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .yRange(65, 80)
                .build();
        Path clippedDir = tempDir.resolve("nodes_clipped");
        SceneExportResult clippedRes = world.exportScene(req, clippedDir, "clipped_nodes", GltfSceneExporter.glb(), clippedOpts);
        ParsedGltf clippedGltf = parseGlb(Files.readAllBytes(clippedRes.primaryFile()));
        Map<String, List<JsonObject>> clippedChildren = verifyBlockNodesHierarchy(clippedGltf.json(), 24, 6);
        assertFalse(clippedChildren.containsKey("minecraft:oak_stairs"));
        assertFalse(clippedChildren.containsKey("custommod:custom_pedestal"));
        assertEquals(Set.of(
                "minecraft:stone",
                "minecraft:diamond_block",
                "minecraft:grass_block",
                "minecraft:glass",
                "minecraft:oak_leaves",
                "minecraft:water"), clippedChildren.keySet());
        for (List<JsonObject> groupList : clippedChildren.values()) {
            for (JsonObject child : groupList) {
                long y = child.getAsJsonObject("extras").getAsJsonArray("worldPosition").get(1).getAsLong();
                assertTrue(y >= 65 && y <= 80);
            }
        }
    }

    @Test
    void perBlockNodesEnforcesMaxBlockNodesLimitAndCancellationCleanup() throws Exception {
        assertEquals(100_000, GltfSceneExporter.MAX_BLOCK_NODES);

        // 2 chunks x 13 uniform stone sections = 26 sections = 106,496 > 100,000
        Path hugeWorldDir = tempDir.resolve("huge_nodes_world");
        Files.createDirectories(hugeWorldDir.resolve("region"));
        writeLevelDat(hugeWorldDir, "Huge Nodes World");
        Path region = hugeWorldDir.resolve("region/r.0.0.mca");
        writeUniformSectionsChunk(region, 0, 0, "minecraft:stone", 0, 12);
        writeUniformSectionsChunk(region, 1, 0, "minecraft:stone", 0, 12);

        McWorld hugeWorld = WorldExplorerSdk.openWorld(hugeWorldDir);
        SceneBuildRequest hugeReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 1, 0)).build();
        SceneExportOptions nodesOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .build();
        Path overLimitDir = tempDir.resolve("nodes_over_limit");
        IOException limitEx = assertThrows(IOException.class,
                () -> hugeWorld.exportScene(hugeReq, overLimitDir, "too_many", GltfSceneExporter.glb(), nodesOpts));
        assertTrue(limitEx.getMessage().contains("100000"));
        assertDirectoryClean(overLimitDir);

        // Cooperative cancellation leaves zero leftovers
        Path smallWorldDir = createSplitTestWorld(tempDir.resolve("nodes_cancel_world"));
        McWorld smallWorld = WorldExplorerSdk.openWorld(smallWorldDir);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Path cancelDir = tempDir.resolve("nodes_cancelled");
        assertThrows(CancellationException.class, () -> smallWorld.exportScene(
                SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 1, 0)).cancellation(cancelled::get).build(),
                cancelDir,
                "aborted",
                GltfSceneExporter.glb(),
                nodesOpts,
                (stage, completed, total, message) -> {
                    if (stage == SceneExportProgress.Stage.BUILDING_MESH && completed >= 1) {
                        cancelled.set(true);
                    }
                }));
        assertDirectoryClean(cancelDir);
    }

    @Test
    void perBlockTypeMatchesMergedSurfaceFaceCountsAcrossOptionsAndFormats() throws Exception {
        Path worldDir = createSplitTestWorld(tempDir.resolve("type_world"));
        Path instanceDir = tempDir.resolve("type_instance");
        Files.createDirectories(instanceDir);
        Files.writeString(instanceDir.resolve("options.txt"), "biomeBlendRadius:0\n", StandardCharsets.UTF_8);
        Path clientJar = createSplitClientJar(instanceDir.resolve("client-1.20.4.jar"));
        ModelRuleRegistry rules = ModelRuleRegistry.defaults().with(createCustomPedestalRule());

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);
        SceneBuildRequest req = SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.20.4")
                .instanceDirectory(instanceDir)
                .modelRules(rules)
                .build();

        // Compare PER_BLOCK_TYPE vs MERGED_SURFACE across option combinations
        List<SceneExportOptions> matrix = List.of(
                SceneExportOptions.builder()
                        .granularity(ExportGranularity.PER_BLOCK_TYPE)
                        .textureMode(ExportTextureMode.BAKED_ATLAS)
                        .writeMetadataSidecar(true)
                        .build(),
                SceneExportOptions.builder()
                        .granularity(ExportGranularity.PER_BLOCK_TYPE)
                        .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                        .capSelectionBoundaries(true)
                        .solidLeaves(true)
                        .excludeBlockId("minecraft:glass")
                        .yRange(65, 72)
                        .writeMetadataSidecar(true)
                        .build());

        for (int idx = 0; idx < matrix.size(); idx++) {
            SceneExportOptions typeOpts = matrix.get(idx);
            SceneExportOptions mergedOpts = SceneExportOptions.builder()
                    .granularity(ExportGranularity.MERGED_SURFACE)
                    .textureMode(typeOpts.textureMode())
                    .capSelectionBoundaries(typeOpts.capSelectionBoundaries())
                    .solidLeaves(typeOpts.solidLeaves())
                    .excludedBlockIds(typeOpts.excludedBlockIds())
                    .writeMetadataSidecar(false)
                    .build();
            if (typeOpts.minY().isPresent() && typeOpts.maxY().isPresent()) {
                mergedOpts = SceneExportOptions.builder()
                        .granularity(ExportGranularity.MERGED_SURFACE)
                        .textureMode(typeOpts.textureMode())
                        .capSelectionBoundaries(typeOpts.capSelectionBoundaries())
                        .solidLeaves(typeOpts.solidLeaves())
                        .excludedBlockIds(typeOpts.excludedBlockIds())
                        .yRange(typeOpts.minY().getAsInt(), typeOpts.maxY().getAsInt())
                        .build();
            }

            boolean isGltf = typeOpts.textureMode() == ExportTextureMode.SEPARATE_TEXTURES;
            GltfSceneExporter exporter = isGltf ? GltfSceneExporter.gltf() : GltfSceneExporter.glb();
            Path typeDir = tempDir.resolve("type_out_" + idx);
            Path mergedDir = tempDir.resolve("merged_out_" + idx);

            SceneExportResult typeRes = world.exportScene(req, typeDir, "by_type", exporter, typeOpts);
            SceneExportResult mergedRes = world.exportScene(req, mergedDir, "merged", exporter, mergedOpts);

            assertEquals(mergedRes.faceCount(), typeRes.faceCount(),
                    "PER_BLOCK_TYPE visible face count must match MERGED_SURFACE for matrix case " + idx);

            ParsedGltf parsed = isGltf
                    ? parseGltfFile(typeRes.primaryFile(), typeDir)
                    : parseGlb(Files.readAllBytes(typeRes.primaryFile()));
            verifyGltfCoreCompliance(parsed.json(), parsed.bin(), true);

            JsonArray rootNodes = parsed.json().getAsJsonArray("scenes").get(0).getAsJsonObject().getAsJsonArray("nodes");
            JsonArray allNodes = parsed.json().getAsJsonArray("nodes");
            assertEquals(allNodes.size(), rootNodes.size());

            Set<String> seenBlockIds = new HashSet<>();
            for (JsonElement el : allNodes) {
                JsonObject node = el.getAsJsonObject();
                String name = node.get("name").getAsString();
                assertTrue(name.startsWith("type_"), "Expected type_ node prefix: " + name);
                assertTrue(node.has("mesh"));
                JsonObject extras = node.getAsJsonObject("extras");
                String blockId = extras.get("blockId").getAsString();
                assertTrue(seenBlockIds.add(blockId), "Duplicate block-type node for " + blockId);
                assertTrue(extras.get("blockCount").getAsLong() > 0L);
            }
            if (idx == 0) {
                // Occluded diamond_block has zero visible faces, so it must NOT emit an empty node.
                assertFalse(seenBlockIds.contains("minecraft:diamond_block"));
                assertTrue(seenBlockIds.contains("minecraft:stone"));
                assertTrue(seenBlockIds.contains("minecraft:glass"));
                assertTrue(seenBlockIds.contains("minecraft:oak_leaves"));
                assertTrue(seenBlockIds.contains("minecraft:grass_block"));
                assertTrue(seenBlockIds.contains("minecraft:water"));
                assertTrue(seenBlockIds.contains("custommod:custom_pedestal"));
            } else {
                assertFalse(seenBlockIds.contains("minecraft:glass"));
                assertFalse(seenBlockIds.contains("minecraft:oak_stairs"));
            }
        }
    }

    @Test
    void supportsAllThreeOriginModesAtMillionChunkCoordinatesForNodesAndType() throws Exception {
        // Chunk (1_000_000, -1_000_000) -> region r.31250.-31250.mca, anchorWorld (16_000_000, -16_000_000)
        int chunkX = 1_000_000;
        int chunkZ = -1_000_000;
        long anchorX = 16_000_000L;
        long anchorZ = -16_000_000L;
        Path worldDir = tempDir.resolve("million_split_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Million Split World");
        writeBlocksInSection(
                worldDir.resolve("region/r." + Math.floorDiv(chunkX, 32) + "." + Math.floorDiv(chunkZ, 32) + ".mca"),
                chunkX, chunkZ,
                Math.floorMod(chunkX, 32), Math.floorMod(chunkZ, 32),
                4,
                "fixture:plains_like",
                Map.of(
                        blockIndex(2, 0, 3), Map.entry("minecraft:stone", Map.of()),  // (16_000_002, 64, -15_999_997)
                        blockIndex(6, 4, 7), Map.entry("minecraft:glass", Map.of())   // (16_000_006, 68, -15_999_993)
                ));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(
                ChunkRectangle.target(chunkX, chunkZ, chunkX, chunkZ)).build();

        for (ExportOriginMode mode : ExportOriginMode.values()) {
            // 1. PER_BLOCK_NODES
            Path nodesDir = tempDir.resolve("million_nodes_" + mode.name());
            SceneExportResult nodesRes = world.exportScene(
                    req,
                    nodesDir,
                    "m_nodes",
                    GltfSceneExporter.glb(),
                    SceneExportOptions.builder()
                            .granularity(ExportGranularity.PER_BLOCK_NODES)
                            .originMode(mode)
                            .writeMetadataSidecar(true)
                            .build());
            ParsedGltf nodesGltf = parseGlb(Files.readAllBytes(nodesRes.primaryFile()));
            JsonObject nodesMeta = JsonParser.parseString(
                    Files.readString(nodesRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject nodesOffset = nodesMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
            double ox = nodesOffset.get("x").getAsDouble();
            double oy = nodesOffset.get("y").getAsDouble();
            double oz = nodesOffset.get("z").getAsDouble();

            for (String blockId : List.of("minecraft:stone", "minecraft:glass")) {
                JsonObject group = findRootGroupNode(nodesGltf.json(), blockId);
                double[] groupTrans = readTranslation(group);
                assertExpectedNodesBaseTranslation(mode, anchorX, 64L, anchorZ, groupTrans);

                int childIdx = group.getAsJsonArray("children").get(0).getAsInt();
                JsonObject child = nodesGltf.json().getAsJsonArray("nodes").get(childIdx).getAsJsonObject();
                double[] childTrans = readTranslation(child);
                JsonArray wp = child.getAsJsonObject("extras").getAsJsonArray("worldPosition");
                long wx = wp.get(0).getAsLong();
                long wy = wp.get(1).getAsLong();
                long wz = wp.get(2).getAsLong();
                if (mode == ExportOriginMode.CENTERED) {
                    assertFalse(group.has("translation"), "CENTERED group node must sit at world origin (0, 0, 0)");
                    assertEquals((double) ((wx - anchorX) - 5L), childTrans[0], 1e-12);
                    assertEquals((double) (wy - 64L), childTrans[1], 1e-12);
                    assertEquals((double) ((wz - anchorZ) - 6L), childTrans[2], 1e-12);
                    for (double v : childTrans) {
                        assertEquals(Math.rint(v), v, 1e-12, "PER_BLOCK_NODES CENTERED child translation must snap to integer grid");
                    }
                } else {
                    assertEquals((double) (wx - anchorX), childTrans[0], 1e-12);
                    assertEquals((double) (wy - 64L), childTrans[1], 1e-12);
                    assertEquals((double) (wz - anchorZ), childTrans[2], 1e-12);
                }
                assertEquals(wx + ox, groupTrans[0] + childTrans[0], 1e-5);
                assertEquals(wy + oy, groupTrans[1] + childTrans[1], 1e-5);
                assertEquals(wz + oz, groupTrans[2] + childTrans[2], 1e-5);
            }
            if (mode == ExportOriginMode.CENTERED) {
                JsonObject nodesBounds = nodesMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds");
                assertVec3(-3.0, 0.0, -3.0, nodesBounds.getAsJsonArray("min"));
                assertVec3(2.0, 5.0, 2.0, nodesBounds.getAsJsonArray("max"));
            }

            // 2. PER_BLOCK_TYPE
            Path typeDir = tempDir.resolve("million_type_" + mode.name());
            SceneExportResult typeRes = world.exportScene(
                    req,
                    typeDir,
                    "m_type",
                    GltfSceneExporter.glb(),
                    SceneExportOptions.builder()
                            .granularity(ExportGranularity.PER_BLOCK_TYPE)
                            .originMode(mode)
                            .writeMetadataSidecar(true)
                            .build());
            ParsedGltf typeGltf = parseGlb(Files.readAllBytes(typeRes.primaryFile()));
            JsonObject typeMeta = JsonParser.parseString(
                    Files.readString(typeRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject typeOffset = typeMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
            double tox = typeOffset.get("x").getAsDouble();
            double toy = typeOffset.get("y").getAsDouble();
            double toz = typeOffset.get("z").getAsDouble();
            JsonObject stoneTypeNode = findTypeNode(typeGltf.json(), "minecraft:stone");
            double[] typeTrans = readTranslation(stoneTypeNode);
            assertExpectedBaseTranslation(mode, anchorX, anchorZ, typeTrans);

            JsonObject meshPrim = typeGltf.json().getAsJsonArray("meshes")
                    .get(stoneTypeNode.get("mesh").getAsInt()).getAsJsonObject()
                    .getAsJsonArray("primitives").get(0).getAsJsonObject();
            JsonArray posMin = typeGltf.json().getAsJsonArray("accessors")
                    .get(meshPrim.getAsJsonObject("attributes").get("POSITION").getAsInt())
                    .getAsJsonObject().getAsJsonArray("min");
            assertEquals(2.0, posMin.get(0).getAsDouble(), 1e-6);
            assertEquals(64.0, posMin.get(1).getAsDouble(), 1e-6);
            assertEquals(3.0, posMin.get(2).getAsDouble(), 1e-6);
            assertEquals((anchorX + 2L) + tox, typeTrans[0] + posMin.get(0).getAsDouble(), 1e-4);
            assertEquals(64L + toy, typeTrans[1] + posMin.get(1).getAsDouble(), 1e-4);
            assertEquals((anchorZ + 3L) + toz, typeTrans[2] + posMin.get(2).getAsDouble(), 1e-4);
        }
    }

    @Test
    void sanitizesCollidingBlockNamesAndRejectsEmptySelectionsCleanly() throws Exception {
        Map<String, Integer> used = new HashMap<>();
        assertEquals("a_b_c", GltfExportSession.allocateUniqueSanitizedName("a:b_c", used));
        assertEquals("a_b_c_2", GltfExportSession.allocateUniqueSanitizedName("a_b:c", used));
        assertEquals("a_b_c_3", GltfExportSession.allocateUniqueSanitizedName("a/b\\c", used));
        assertEquals("block", GltfExportSession.allocateUniqueSanitizedName("", used));

        Path worldDir = tempDir.resolve("empty_split_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Empty Split World");
        writeBlocksInSection(
                worldDir.resolve("region/r.0.0.mca"),
                0, 0, 0, 0, 4,
                "fixture:plains_like",
                Map.of(blockIndex(1, 0, 1), Map.entry("minecraft:stone", Map.of())));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.of(ChunkRectangle.target(0, 0, 0, 0));
        for (ExportGranularity g : List.of(ExportGranularity.PER_BLOCK_NODES, ExportGranularity.PER_BLOCK_TYPE)) {
            Path outDir = tempDir.resolve("empty_out_" + g.name());
            SceneExportOptions opts = SceneExportOptions.builder()
                    .granularity(g)
                    .excludeBlockId("minecraft:stone")
                    .build();
            assertThrows(IOException.class,
                    () -> world.exportScene(req, outDir, "empty", GltfSceneExporter.glb(), opts));
            assertDirectoryClean(outDir);
        }
    }

    @Test
    void perBlockNodesCenteredSnapsNonIntegerBoundsToIntegerGridWithOriginGroups() throws Exception {
        // Blocks spanning X=[1..3] (center 2.0), Y=[67..69] (minY 67), Z=[2..5] (center 3.5 -> round 4)
        // plus one 2px pedestal spanning [2/16..14/16] so raw centerX/centerZ are fractional.
        Path worldDir = tempDir.resolve("fractional_snap_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Fractional Snap World");
        Path instanceDir = tempDir.resolve("fractional_snap_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createSplitClientJar(instanceDir.resolve("client-1.20.4.jar"));
        ModelRuleRegistry rules = ModelRuleRegistry.defaults().with(createCustomPedestalRule());

        writeBlocksInSection(
                worldDir.resolve("region/r.0.0.mca"),
                0, 0, 0, 0, 4,
                "fixture:plains_like",
                Map.of(
                        blockIndex(1, 3, 2), Map.entry("custommod:custom_pedestal", Map.of()),
                        blockIndex(3, 5, 5), Map.entry("minecraft:stone", Map.of())
                ));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.20.4")
                .instanceDirectory(instanceDir)
                .modelRules(rules)
                .build();
        Path outDir = tempDir.resolve("fractional_snap_out");
        SceneExportResult res = world.exportScene(
                req,
                outDir,
                "snap_centered",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .granularity(ExportGranularity.PER_BLOCK_NODES)
                        .originMode(ExportOriginMode.CENTERED)
                        .writeMetadataSidecar(true)
                        .build());
        ParsedGltf parsed = parseGlb(Files.readAllBytes(res.primaryFile()));
        JsonArray rootNodes = parsed.json().getAsJsonArray("scenes").get(0).getAsJsonObject().getAsJsonArray("nodes");
        JsonArray allNodes = parsed.json().getAsJsonArray("nodes");
        for (JsonElement rootIdxEl : rootNodes) {
            JsonObject group = allNodes.get(rootIdxEl.getAsInt()).getAsJsonObject();
            assertFalse(group.has("translation"), "PER_BLOCK_NODES CENTERED group must sit at (0,0,0)");
            for (JsonElement childIdxEl : group.getAsJsonArray("children")) {
                JsonObject child = allNodes.get(childIdxEl.getAsInt()).getAsJsonObject();
                double[] t = readTranslation(child);
                assertEquals(Math.rint(t[0]), t[0], 1e-12);
                assertEquals(Math.rint(t[1]), t[1], 1e-12);
                assertEquals(Math.rint(t[2]), t[2], 1e-12);
                assertTrue(t[1] >= 0.0, "Child Y translation must be anchored at floor >= 0");
            }
        }
    }

    @Test
    void crossChunkBlockBoxClipsPerBlockNodesAndTypeAndBypassesOverLimit() throws Exception {
        // Build cross-chunk 4x3x3 structure spanning X=[14..17], Y=[64..66], Z=[7..9]:
        // inner core X=[15..16], Y=[64..66], Z=[7..9] has 16 stones + 2 diamond_blocks at (15,65,8) and (16,65,8).
        Path worldDir = tempDir.resolve("cross_aabb_split_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Cross AABB Split World");
        Path region = worldDir.resolve("region/r.0.0.mca");

        Map<Integer, Map.Entry<String, Map<String, String>>> c0 = new LinkedHashMap<>();
        Map<Integer, Map.Entry<String, Map<String, String>>> c1 = new LinkedHashMap<>();
        for (int y = 0; y <= 2; y++) {
            for (int z = 7; z <= 9; z++) {
                for (int wx = 14; wx <= 17; wx++) {
                    String id = (y == 1 && z == 8 && (wx == 15 || wx == 16))
                            ? "minecraft:diamond_block"
                            : "minecraft:stone";
                    if (wx < 16) {
                        c0.put(blockIndex(wx, y, z), Map.entry(id, Map.of()));
                    } else {
                        c1.put(blockIndex(wx - 16, y, z), Map.entry(id, Map.of()));
                    }
                }
            }
        }
        c0.put(blockIndex(2, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "north")));
        writeBlocksInSection(region, 0, 0, 0, 0, 4, "fixture:plains_like", c0);
        writeBlocksInSection(region, 1, 0, 1, 0, 4, "fixture:plains_like", c1);
        writeBlocksInSection(region, 2, 0, 2, 0, 4, "fixture:plains_like",
                Map.of(blockIndex(5, 0, 5), Map.entry("minecraft:glass", Map.of())));

        Path instanceDir = tempDir.resolve("cross_aabb_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createSplitClientJar(instanceDir.resolve("client-1.20.4.jar"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        // Select chunks (0,0)..(2,0); clip strictly to X=[15..16], Y=[64..66], Z=[7..9] (chunk (2,0) is outside box)
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 2, 0))
                .clientJar(clientJar, "1.20.4")
                .instanceDirectory(instanceDir)
                .build();

        // 1. PER_BLOCK_NODES exports exactly 18 blocks inside [15..16]x[64..66]x[7..9] and preserves full 6 faces on diamond_block
        SceneExportOptions nodesOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .blockBox(15L, 64, 7L, 16L, 66, 9L)
                .writeMetadataSidecar(true)
                .build();
        SceneExportResult nodesRes = world.exportScene(
                req, tempDir.resolve("cross_nodes_out"), "cross_nodes", GltfSceneExporter.glb(), nodesOpts);
        ParsedGltf nodesGltf = parseGlb(Files.readAllBytes(nodesRes.primaryFile()));
        verifyGltfCoreCompliance(nodesGltf.json(), nodesGltf.bin(), false);
        Map<String, List<JsonObject>> nodesById = verifyBlockNodesHierarchy(nodesGltf.json(), 18, 2);
        assertEquals(16, nodesById.get("minecraft:stone").size());
        assertEquals(2, nodesById.get("minecraft:diamond_block").size());
        for (List<JsonObject> children : nodesById.values()) {
            for (JsonObject child : children) {
                List<Long> wp = readLongList(child.getAsJsonObject("extras").getAsJsonArray("worldPosition"));
                assertTrue(wp.get(0) >= 15L && wp.get(0) <= 16L);
                assertTrue(wp.get(1) >= 64L && wp.get(1) <= 66L);
                assertTrue(wp.get(2) >= 7L && wp.get(2) <= 9L);
            }
        }
        JsonObject diamondMesh = nodesGltf.json().getAsJsonArray("meshes")
                .get(nodesById.get("minecraft:diamond_block").getFirst().get("mesh").getAsInt()).getAsJsonObject();
        assertEquals(24, nodesGltf.json().getAsJsonArray("accessors")
                .get(diamondMesh.getAsJsonArray("primitives").get(0).getAsJsonObject()
                        .getAsJsonObject("attributes").get("POSITION").getAsInt())
                .getAsJsonObject().get("count").getAsInt());

        JsonObject nodesMeta = JsonParser.parseString(
                Files.readString(nodesRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, nodesMeta.getAsJsonObject("selection").get("chunkCount").getAsInt());
        JsonObject nodesMetaOpts = nodesMeta.getAsJsonObject("options");
        assertEquals(15L, nodesMetaOpts.get("minX").getAsLong());
        assertEquals(16L, nodesMetaOpts.get("maxX").getAsLong());
        assertEquals(64, nodesMetaOpts.get("minY").getAsInt());
        assertEquals(66, nodesMetaOpts.get("maxY").getAsInt());
        assertEquals(7L, nodesMetaOpts.get("minZ").getAsLong());
        assertEquals(9L, nodesMetaOpts.get("maxZ").getAsLong());

        // 2. PER_BLOCK_TYPE matches MERGED_SURFACE face counts for both uncapped and capped X/Z cut boundaries
        for (boolean cap : new boolean[]{false, true}) {
            SceneExportOptions typeOpts = SceneExportOptions.builder()
                    .granularity(ExportGranularity.PER_BLOCK_TYPE)
                    .blockBox(15L, 64, 7L, 16L, 66, 9L)
                    .capSelectionBoundaries(cap)
                    .build();
            SceneExportOptions mergedOpts = SceneExportOptions.builder()
                    .granularity(ExportGranularity.MERGED_SURFACE)
                    .blockBox(15L, 64, 7L, 16L, 66, 9L)
                    .capSelectionBoundaries(cap)
                    .build();
            SceneExportResult typeRes = world.exportScene(
                    req, tempDir.resolve("cross_type_" + cap), "cross_type", GltfSceneExporter.glb(), typeOpts);
            SceneExportResult mergedRes = world.exportScene(
                    req, tempDir.resolve("cross_merged_" + cap), "cross_merged", GltfSceneExporter.glb(), mergedOpts);
            assertEquals(mergedRes.faceCount(), typeRes.faceCount(),
                    "PER_BLOCK_TYPE must match MERGED_SURFACE face count for capSelectionBoundaries=" + cap);
            // Notice: X=14 and X=17 outside stones occlude X=15 west (9 faces) and X=16 east (9 faces) when uncapped.
            // With capSelectionBoundaries(true), those 18 block faces (= 36 triangles) are sealed back on!
            if (!cap) {
                assertEquals(24 * 2, typeRes.faceCount()); // (3*2*2 top/bottom + 3*2*2 north/south) = 24 block faces = 48 tris
            } else {
                assertEquals((24 + 18) * 2, typeRes.faceCount()); // + 18 X cut faces = 42 block faces = 84 tris
            }
        }

        // 3. Over-limit world (> 100,000 blocks) succeeds when cropped via cross-chunk blockBox to small 4x4x4 building (64 blocks)
        Path hugeWorldDir = tempDir.resolve("huge_aabb_nodes_world");
        Files.createDirectories(hugeWorldDir.resolve("region"));
        writeLevelDat(hugeWorldDir, "Huge AABB Nodes World");
        Path hugeRegion = hugeWorldDir.resolve("region/r.0.0.mca");
        writeUniformSectionsChunk(hugeRegion, 0, 0, "minecraft:stone", 0, 12);
        writeUniformSectionsChunk(hugeRegion, 1, 0, "minecraft:stone", 0, 12);

        McWorld hugeWorld = WorldExplorerSdk.openWorld(hugeWorldDir);
        SceneBuildRequest hugeReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 1, 0)).build();
        SceneExportOptions smallBoxOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_NODES)
                .blockBox(14L, 0, 7L, 17L, 3, 10L)
                .writeMetadataSidecar(true)
                .build();
        SceneExportResult smallBoxRes = hugeWorld.exportScene(
                hugeReq, tempDir.resolve("huge_cropped_nodes"), "cropped_small", GltfSceneExporter.glb(), smallBoxOpts);
        ParsedGltf smallBoxGltf = parseGlb(Files.readAllBytes(smallBoxRes.primaryFile()));
        verifyBlockNodesHierarchy(smallBoxGltf.json(), 64, 1);
    }

    private static void assertExpectedNodesBaseTranslation(
            ExportOriginMode mode,
            long anchorX,
            long minY,
            long anchorZ,
            double[] actual) {
        switch (mode) {
            case ANCHOR -> {
                assertEquals(0.0, actual[0], 1e-12);
                assertEquals((double) minY, actual[1], 1e-12);
                assertEquals(0.0, actual[2], 1e-12);
            }
            case CENTERED -> {
                assertEquals(0.0, actual[0], 1e-12);
                assertEquals(0.0, actual[1], 1e-12);
                assertEquals(0.0, actual[2], 1e-12);
            }
            case WORLD -> {
                assertEquals((double) anchorX, actual[0], 1e-12);
                assertEquals((double) minY, actual[1], 1e-12);
                assertEquals((double) anchorZ, actual[2], 1e-12);
            }
        }
    }

    private static void assertExpectedBaseTranslation(
            ExportOriginMode mode,
            long anchorX,
            long anchorZ,
            double[] actual) {
        switch (mode) {
            case ANCHOR -> {
                assertEquals(0.0, actual[0], 1e-12);
                assertEquals(0.0, actual[1], 1e-12);
                assertEquals(0.0, actual[2], 1e-12);
            }
            case CENTERED -> {
                assertEquals(-4.5, actual[0], 1e-12);
                assertEquals(-64.0, actual[1], 1e-12);
                assertEquals(-5.5, actual[2], 1e-12);
            }
            case WORLD -> {
                assertEquals((double) anchorX, actual[0], 1e-12);
                assertEquals(0.0, actual[1], 1e-12);
                assertEquals((double) anchorZ, actual[2], 1e-12);
            }
        }
    }

    private static Map<String, List<JsonObject>> verifyBlockNodesHierarchy(
            JsonObject root,
            int expectedTotalChildren,
            int expectedGroupCount) {
        JsonArray sceneNodes = root.getAsJsonArray("scenes").get(0).getAsJsonObject().getAsJsonArray("nodes");
        JsonArray allNodes = root.getAsJsonArray("nodes");
        assertEquals(expectedGroupCount, sceneNodes.size());

        Set<Integer> rootIndexSet = new HashSet<>();
        for (JsonElement el : sceneNodes) {
            rootIndexSet.add(el.getAsInt());
        }
        assertEquals(expectedGroupCount, rootIndexSet.size());

        Set<Integer> seenChildIndices = new HashSet<>();
        Map<String, List<JsonObject>> byBlockId = new HashMap<>();
        for (int rootIdx : rootIndexSet) {
            JsonObject group = allNodes.get(rootIdx).getAsJsonObject();
            assertTrue(group.get("name").getAsString().startsWith("block_group_"));
            assertFalse(group.has("mesh"), "Group node must not carry mesh directly");
            JsonArray children = group.getAsJsonArray("children");
            assertNotNull(children);
            assertTrue(children.size() > 0);
            String groupBlockId = group.getAsJsonObject("extras").get("blockId").getAsString();
            assertEquals(children.size(), group.getAsJsonObject("extras").get("blockCount").getAsInt());

            List<JsonObject> groupChildren = byBlockId.computeIfAbsent(groupBlockId, ignored -> new ArrayList<>());
            for (JsonElement childEl : children) {
                int childIdx = childEl.getAsInt();
                assertFalse(rootIndexSet.contains(childIdx), "Child node must not also appear in scene.nodes");
                assertTrue(seenChildIndices.add(childIdx), "Duplicate child node index in tree");
                JsonObject child = allNodes.get(childIdx).getAsJsonObject();
                assertTrue(child.has("mesh"));
                assertFalse(child.has("children"));
                JsonObject extras = child.getAsJsonObject("extras");
                assertEquals(groupBlockId, extras.get("blockId").getAsString());
                assertEquals(3, extras.getAsJsonArray("worldPosition").size());
                if (extras.has("properties")) {
                    for (String k : extras.getAsJsonObject("properties").keySet()) {
                        assertFalse(k.startsWith("__mcwe_"), "Internal pseudo-property leaked: " + k);
                    }
                }
                groupChildren.add(child);
            }
        }
        assertEquals(expectedTotalChildren, seenChildIndices.size());
        assertEquals(expectedGroupCount + expectedTotalChildren, allNodes.size());
        return byBlockId;
    }

    private static void verifyGltfCoreCompliance(JsonObject root, byte[] bin, boolean verifyColorRange) {
        assertEquals("2.0", root.getAsJsonObject("asset").get("version").getAsString());
        assertFalse(root.has("extensionsRequired"));
        if (root.has("extensionsUsed")) {
            for (JsonElement el : root.getAsJsonArray("extensionsUsed")) {
                assertNotEquals("EXT_mesh_gpu_instancing", el.getAsString(),
                        "PER_BLOCK_NODES and PER_BLOCK_TYPE must not use EXT_mesh_gpu_instancing");
            }
        }

        JsonArray bufferViews = root.getAsJsonArray("bufferViews");
        for (JsonElement el : bufferViews) {
            JsonObject bv = el.getAsJsonObject();
            int off = bv.get("byteOffset").getAsInt();
            int len = bv.get("byteLength").getAsInt();
            assertEquals(0, off % 4, "BufferView byteOffset must be 4-byte aligned");
            assertTrue(off >= 0 && len > 0 && off + len <= bin.length);
        }

        JsonArray accessors = root.getAsJsonArray("accessors");
        for (JsonElement meshEl : root.getAsJsonArray("meshes")) {
            JsonObject mesh = meshEl.getAsJsonObject();
            for (JsonElement primEl : mesh.getAsJsonArray("primitives")) {
                JsonObject attrs = primEl.getAsJsonObject().getAsJsonObject("attributes");
                int posAccIdx = attrs.get("POSITION").getAsInt();
                JsonObject posAcc = accessors.get(posAccIdx).getAsJsonObject();
                float[] pos = readFloatAccessor(root, bin, posAccIdx, 3);
                JsonArray minArr = posAcc.getAsJsonArray("min");
                JsonArray maxArr = posAcc.getAsJsonArray("max");
                double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
                double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < pos.length; i += 3) {
                    minX = Math.min(minX, pos[i]);
                    minY = Math.min(minY, pos[i + 1]);
                    minZ = Math.min(minZ, pos[i + 2]);
                    maxX = Math.max(maxX, pos[i]);
                    maxY = Math.max(maxY, pos[i + 1]);
                    maxZ = Math.max(maxZ, pos[i + 2]);
                }
                assertEquals(minX, minArr.get(0).getAsDouble(), 1e-5);
                assertEquals(minY, minArr.get(1).getAsDouble(), 1e-5);
                assertEquals(minZ, minArr.get(2).getAsDouble(), 1e-5);
                assertEquals(maxX, maxArr.get(0).getAsDouble(), 1e-5);
                assertEquals(maxY, maxArr.get(1).getAsDouble(), 1e-5);
                assertEquals(maxZ, maxArr.get(2).getAsDouble(), 1e-5);

                float[] normals = readFloatAccessor(root, bin, attrs.get("NORMAL").getAsInt(), 3);
                for (int i = 0; i < normals.length; i += 3) {
                    double len = Math.sqrt(normals[i] * normals[i]
                            + normals[i + 1] * normals[i + 1]
                            + normals[i + 2] * normals[i + 2]);
                    assertEquals(1.0, len, 1e-4, "Normal must be unit length");
                }

                if (verifyColorRange && attrs.has("COLOR_0")) {
                    float[] colors = readFloatAccessor(root, bin, attrs.get("COLOR_0").getAsInt(), 3);
                    for (float c : colors) {
                        assertTrue(Float.isFinite(c) && c >= 0.0f && c <= 1.0f,
                                "COLOR_0 linear channel out of [0,1]: " + c);
                    }
                }
            }
        }
    }

    private static JsonObject findRootGroupNode(JsonObject root, String blockId) {
        for (JsonElement idxEl : root.getAsJsonArray("scenes").get(0).getAsJsonObject().getAsJsonArray("nodes")) {
            JsonObject node = root.getAsJsonArray("nodes").get(idxEl.getAsInt()).getAsJsonObject();
            if (blockId.equals(node.getAsJsonObject("extras").get("blockId").getAsString())) {
                return node;
            }
        }
        fail("Missing root group node for " + blockId);
        return null;
    }

    private static JsonObject findTypeNode(JsonObject root, String blockId) {
        for (JsonElement el : root.getAsJsonArray("nodes")) {
            JsonObject node = el.getAsJsonObject();
            if (blockId.equals(node.getAsJsonObject("extras").get("blockId").getAsString())) {
                return node;
            }
        }
        fail("Missing type node for " + blockId);
        return null;
    }

    private static ModelRule createCustomPedestalRule() {
        return new ModelRule() {
            @Override
            public ResourceLocation id() {
                return ResourceLocation.parse("custommod:pedestal_rule");
            }

            @Override
            public String version() {
                return "1.0.0";
            }

            @Override
            public Set<ResourceLocation> loaders() {
                return Set.of(ResourceLocation.parse("custommod:pedestal_loader"));
            }

            @Override
            public Set<String> fields() {
                return Set.of("delegate");
            }

            @Override
            public List<BlockModelResolver.Part> resolve(Context context) throws IOException, Failure {
                return context.child(context.definition().getAsJsonObject("delegate"));
            }
        };
    }

    private static Path createSplitTestWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Split Export Test World");
        Path region = worldDir.resolve("region/r.0.0.mca");

        Map<Integer, Map.Entry<String, Map<String, String>>> c0Blocks = new LinkedHashMap<>();
        // 3x3x3 solid cube at (7..9, 64..66, 7..9), center (8, 65, 8) is diamond_block surrounded by 26 stone blocks.
        for (int y = 0; y < 3; y++) {
            for (int z = 7; z <= 9; z++) {
                for (int x = 7; x <= 9; x++) {
                    String id = (x == 8 && y == 1 && z == 8) ? "minecraft:diamond_block" : "minecraft:stone";
                    c0Blocks.put(blockIndex(x, y, z), Map.entry(id, Map.of()));
                }
            }
        }
        c0Blocks.put(blockIndex(2, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "north")));
        c0Blocks.put(blockIndex(4, 0, 2), Map.entry("minecraft:oak_stairs", Map.of("facing", "east")));
        c0Blocks.put(blockIndex(6, 8, 4), Map.entry("minecraft:grass_block", Map.of()));
        c0Blocks.put(blockIndex(8, 8, 4), Map.entry("minecraft:glass", Map.of()));
        c0Blocks.put(blockIndex(10, 8, 4), Map.entry("minecraft:oak_leaves", Map.of()));
        c0Blocks.put(blockIndex(2, 8, 12), Map.entry("minecraft:water", Map.of("level", "0")));
        c0Blocks.put(blockIndex(3, 8, 12), Map.entry("minecraft:water", Map.of("level", "4")));
        c0Blocks.put(blockIndex(12, 0, 12), Map.entry("custommod:custom_pedestal", Map.of()));
        writeBlocksInSection(region, 0, 0, 0, 0, 4, "fixture:plains_like", c0Blocks);

        Map<Integer, Map.Entry<String, Map<String, String>>> c1Blocks = new LinkedHashMap<>();
        c1Blocks.put(blockIndex(8, 8, 8), Map.entry("minecraft:grass_block", Map.of()));
        writeBlocksInSection(region, 1, 0, 1, 0, 4, "fixture:swamp_like", c1Blocks);

        return worldDir;
    }

    private static Path createSplitClientJar(Path jarPath) throws IOException {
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
        String pedestalModel = """
                {
                  "loader": "custommod:pedestal_loader",
                  "delegate": {
                    "textures": {"all": "custommod:block/pedestal"},
                    "elements": [
                      {"from": [2, 0, 2], "to": [14, 12, 14], "faces": {
                        "down": {"texture": "#all"}, "up": {"texture": "#all"},
                        "north": {"texture": "#all"}, "south": {"texture": "#all"},
                        "west": {"texture": "#all"}, "east": {"texture": "#all"}
                      }}
                    ]
                  }
                }
                """;

        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("version.json", utf8("{\"id\":\"1.20.4\",\"world_version\":3700,\"pack_version\":{\"resource\":22}}"));
        entries.put("assets/minecraft/textures/colormap/grass.png", solidPng(256, 256, 0xFF79C05A));
        entries.put("assets/minecraft/textures/colormap/foliage.png", solidPng(256, 256, 0xFF59AE30));
        entries.put("assets/minecraft/textures/block/stone.png", solidPng(16, 16, 0xFF808080));
        entries.put("assets/minecraft/textures/block/diamond_block.png", solidPng(16, 16, 0xFF4AE3D9));
        entries.put("assets/minecraft/textures/block/oak_planks.png", solidPng(16, 16, 0xFFA2824E));
        entries.put("assets/minecraft/textures/block/dirt.png", solidPng(16, 16, 0xFF8B5A2B));
        entries.put("assets/minecraft/textures/block/grass_block_top.png", solidPng(16, 16, 0xFF949494));
        entries.put("assets/minecraft/textures/block/grass_block_side.png", solidPng(16, 16, 0xFF8B5A2B));
        entries.put("assets/minecraft/textures/block/grass_block_side_overlay.png", halfTransparentPng(0xFFA0A0A0));
        entries.put("assets/minecraft/textures/block/glass.png", halfTransparentPng(0x80E0F8FF));
        entries.put("assets/minecraft/textures/block/oak_leaves.png", halfTransparentPng(0xFF888888));
        entries.put("assets/minecraft/textures/block/water_still.png", solidPng(16, 16, 0xC0FFFFFF));
        entries.put("assets/minecraft/textures/block/water_flow.png", solidPng(16, 16, 0xC0EFEFEF));
        entries.put("assets/custommod/textures/block/pedestal.png", solidPng(16, 16, 0xFFD4A84F));

        entries.put("assets/minecraft/blockstates/stone.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}"));
        entries.put("assets/minecraft/models/block/stone.json",
                utf8(cubeAll.formatted("minecraft:block/stone")));
        entries.put("assets/minecraft/blockstates/diamond_block.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/diamond_block\"}}}"));
        entries.put("assets/minecraft/models/block/diamond_block.json",
                utf8(cubeAll.formatted("minecraft:block/diamond_block")));
        entries.put("assets/minecraft/blockstates/oak_stairs.json",
                utf8("{\"variants\":{\"facing=north\":{\"model\":\"minecraft:block/oak_stairs\"},"
                        + "\"facing=east\":{\"model\":\"minecraft:block/oak_stairs\",\"y\":90}}}"));
        entries.put("assets/minecraft/models/block/oak_stairs.json", utf8(stairsModel));
        entries.put("assets/minecraft/blockstates/grass_block.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/grass_block\"}}}"));
        entries.put("assets/minecraft/models/block/grass_block.json", utf8(grassModel));
        entries.put("assets/minecraft/blockstates/glass.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/glass\"}}}"));
        entries.put("assets/minecraft/models/block/glass.json",
                utf8(cubeAll.formatted("minecraft:block/glass")));
        entries.put("assets/minecraft/blockstates/oak_leaves.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/oak_leaves\"}}}"));
        entries.put("assets/minecraft/models/block/oak_leaves.json",
                utf8(cubeTinted.formatted("minecraft:block/oak_leaves")));
        entries.put("assets/minecraft/blockstates/water.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/water\"}}}"));
        entries.put("assets/minecraft/models/block/water.json",
                utf8("{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"));
        entries.put("assets/custommod/blockstates/custom_pedestal.json",
                utf8("{\"variants\":{\"\":{\"model\":\"custommod:block/custom_pedestal\"}}}"));
        entries.put("assets/custommod/models/block/custom_pedestal.json", utf8(pedestalModel));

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
            Map<Integer, Map.Entry<String, Map<String, String>>> blocks) throws IOException {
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
        CompoundBinaryTag chunkRoot = CompoundBinaryTag.builder()
                .putInt("DataVersion", 3700)
                .putInt("xPos", chunkX)
                .putInt("zPos", chunkZ)
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();

        writeChunkPayloadToRegion(regionPath, localChunkX, localChunkZ, chunkRoot);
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

    private static double[] readTranslation(JsonObject node) {
        if (!node.has("translation")) {
            return new double[]{0.0, 0.0, 0.0};
        }
        JsonArray arr = node.getAsJsonArray("translation");
        return new double[]{
                arr.get(0).getAsDouble(),
                arr.get(1).getAsDouble(),
                arr.get(2).getAsDouble()
        };
    }

    private static void assertVec3(double x, double y, double z, JsonArray actual) {
        assertEquals(x, actual.get(0).getAsDouble(), 1e-6);
        assertEquals(y, actual.get(1).getAsDouble(), 1e-6);
        assertEquals(z, actual.get(2).getAsDouble(), 1e-6);
    }

    private static List<Long> readLongList(JsonArray arr) {
        List<Long> out = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            out.add(el.getAsLong());
        }
        return out;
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
