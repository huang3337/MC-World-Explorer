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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class GltfStreamingExportTest {

    @TempDir
    Path tempDir;

    @Test
    void streamingAndSnapshotExportsProduceIdenticalGeometryMaterialsBoundsAndMetadata() throws Exception {
        Path worldDir = createMultiChunkWorld(tempDir.resolve("streaming_world"));
        Path clientJar = createSyntheticClientJar(tempDir.resolve("client-1.21.1.jar"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(-1, -1, 0, 0);

        // 1. Untextured solid color multi-chunk comparison (GLB + CENTERED + sidecar)
        SceneBuildRequest solidReq = SceneBuildRequest.builder(area).build();
        SceneExportOptions solidOpts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .capSelectionBoundaries(true)
                .writeMetadataSidecar(true)
                .build();

        Path streamSolidDir = tempDir.resolve("stream_solid");
        Path snapSolidDir = tempDir.resolve("snap_solid");
        SceneExportResult streamSolid = world.exportScene(solidReq, streamSolidDir, "scene", GltfSceneExporter.glb(), solidOpts);
        VoxelSceneSnapshot builtSolid = world.buildScene(SceneBuildRequest.builder(area)
                .meshBuildOptions(com.mcworldexplorer.voxel.mesh.MeshBuildOptions.builder().capSelectionBoundaries(true).build())
                .build());
        SceneExportResult snapSolid = GltfSceneExporter.glb().exportScene(builtSolid, snapSolidDir, "scene", solidOpts);

        assertResultsAndMetadataMatch(streamSolid, snapSolid, true);
        assertGlbNodesAndBoundsMatch(streamSolid.primaryFile(), snapSolid.primaryFile());

        // 2. Textured multi-chunk comparison with separate textures + GLTF + WORLD origin + sidecar
        SceneBuildRequest texReq = SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.21.1")
                .build();
        SceneExportOptions texOpts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.WORLD)
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .solidLeaves(true)
                .writeMetadataSidecar(true)
                .build();

        Path streamTexDir = tempDir.resolve("stream_tex");
        Path snapTexDir = tempDir.resolve("snap_tex");
        SceneExportResult streamTex = world.exportScene(texReq, streamTexDir, "tex_scene", GltfSceneExporter.gltf(), texOpts);
        VoxelSceneSnapshot builtTex = world.buildScene(SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.21.1")
                .meshBuildOptions(com.mcworldexplorer.voxel.mesh.MeshBuildOptions.builder().solidLeaves(true).build())
                .build());
        SceneExportResult snapTex = GltfSceneExporter.gltf().exportScene(builtTex, snapTexDir, "tex_scene", texOpts);

        assertResultsAndMetadataMatch(streamTex, snapTex, false);
        assertGltfNodesMatch(streamTex.primaryFile(), snapTex.primaryFile());
        assertTrue(Files.isRegularFile(streamTexDir.resolve("textures/minecraft/block/stone.png")));
        assertTrue(Files.isRegularFile(streamTexDir.resolve("textures/minecraft/block/oak_leaves_solid.png")));
    }

    @Test
    void cancellationDuringStreamingMeshBuildOrWriteLeavesZeroLeftovers() throws Exception {
        Path worldDir = createMultiChunkWorld(tempDir.resolve("cancel_world"));
        Path clientJar = createSyntheticClientJar(tempDir.resolve("cancel-client.jar"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(-1, -1, 0, 0);

        // Case 1: Cancel mid-way through BUILDING_MESH after first chunk completes.
        AtomicBoolean meshCancelled = new AtomicBoolean(false);
        AtomicInteger builtChunks = new AtomicInteger(0);
        CancellationSignal meshSignal = meshCancelled::get;
        SceneBuildRequest meshCancelReq = SceneBuildRequest.builder(area)
                .cancellation(meshSignal)
                .build();
        Path meshCancelDir = tempDir.resolve("cancel_during_mesh");
        assertThrows(CancellationException.class, () -> world.exportScene(
                meshCancelReq,
                meshCancelDir,
                "aborted_mesh",
                GltfSceneExporter.glb(),
                SceneExportOptions.defaults(),
                (stage, completed, total, message) -> {
                    if (stage == SceneExportProgress.Stage.BUILDING_MESH && completed >= 1 && builtChunks.incrementAndGet() >= 1) {
                        meshCancelled.set(true);
                    }
                }));
        assertDirectoryClean(meshCancelDir);

        // Case 2: Cancel during WRITING_EXPORT with SEPARATE_TEXTURES (nested subdirectories staged).
        AtomicBoolean writeCancelled = new AtomicBoolean(false);
        CancellationSignal writeSignal = writeCancelled::get;
        SceneBuildRequest writeCancelReq = SceneBuildRequest.builder(area)
                .clientJar(clientJar, "1.21.1")
                .cancellation(writeSignal)
                .build();
        SceneExportOptions sepOpts = SceneExportOptions.builder()
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .writeMetadataSidecar(true)
                .build();
        Path writeCancelDir = tempDir.resolve("cancel_during_write");
        assertThrows(CancellationException.class, () -> world.exportScene(
                writeCancelReq,
                writeCancelDir,
                "aborted_write",
                GltfSceneExporter.gltf(),
                sepOpts,
                (stage, completed, total, message) -> {
                    if (stage == SceneExportProgress.Stage.WRITING_EXPORT && completed >= 1) {
                        writeCancelled.set(true);
                    }
                }));
        assertDirectoryClean(writeCancelDir);
    }

    @Test
    void emptyAirChunkDoesNotPullHighAltitudeCenteredOriginDownToZero() throws Exception {
        Path worldDir = tempDir.resolve("high_altitude_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "High Altitude World");

        // Chunk (0,0): pure air section at Y=0..15 -> vertexCount=0, indexCount=0, bounds=(0..0).
        writeSingleChunkRegion(worldDir.resolve("region/r.0.0.mca"), 0, 0, "minecraft:air", 0);
        // Chunk (1,0): single blocks at Y=120..124 inside section Y=7 (112..127).
        writeBlocksInSectionRegion(worldDir.resolve("region/r.0.0.mca"), 1, 0, 7, Map.of(
                blockIndex(2, 8, 3), "minecraft:stone",   // world Y = 120
                blockIndex(2, 12, 3), "minecraft:stone")); // world Y = 124

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);
        VoxelSceneSnapshot snapshot = world.buildScene(SceneBuildRequest.builder(area).build());
        assertEquals(120.0, snapshot.bounds().minY(), 1e-6);
        assertEquals(125.0, snapshot.bounds().maxY(), 1e-6);

        SceneExportOptions centeredOpts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .writeMetadataSidecar(true)
                .build();
        SceneExportOptions centeredInstancedOpts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .writeMetadataSidecar(true)
                .build();

        SceneBuildRequest req = SceneBuildRequest.builder(area).build();
        SceneExportResult objRes = world.exportScene(req, tempDir.resolve("high_obj"), "high", WavefrontObjExporter.instance(), centeredOpts);
        SceneExportResult glbRes = world.exportScene(req, tempDir.resolve("high_glb"), "high", GltfSceneExporter.glb(), centeredOpts);
        SceneExportResult instRes = world.exportScene(req, tempDir.resolve("high_inst"), "high", GltfSceneExporter.glb(), centeredInstancedOpts);

        for (SceneExportResult res : List.of(objRes, glbRes, instRes)) {
            JsonObject meta = JsonParser.parseString(
                    Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject coordSys = meta.getAsJsonObject("coordinateSystem");
            assertEquals(-120.0, coordSys.getAsJsonObject("originOffset").get("y").getAsDouble(), 1e-6);
            JsonArray minArr = coordSys.getAsJsonObject("bounds").getAsJsonArray("min");
            JsonArray maxArr = coordSys.getAsJsonObject("bounds").getAsJsonArray("max");
            assertEquals(0.0, minArr.get(1).getAsDouble(), 1e-6);
            assertEquals(5.0, maxArr.get(1).getAsDouble(), 1e-6);
        }

        JsonObject glbJson = readGlbJson(Files.readAllBytes(glbRes.primaryFile()));
        double nodeTransY = glbJson.getAsJsonArray("nodes").get(0).getAsJsonObject()
                .getAsJsonArray("translation").get(1).getAsDouble();
        assertEquals(-120.0, nodeTransY, 1e-6);
    }

    @Test
    void fullyExcludedSelectionThrowsIoExceptionAndLeavesZeroFilesAcrossAllExporters() throws Exception {
        Path worldDir = tempDir.resolve("excluded_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Excluded World");
        writeSingleChunkRegion(worldDir.resolve("region/r.0.0.mca"), 0, 0, "minecraft:stone", 4);

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 0, 0);
        SceneBuildRequest req = SceneBuildRequest.builder(area).build();

        SceneExportOptions objOpts = SceneExportOptions.builder()
                .excludeBlockId("minecraft:stone")
                .writeMetadataSidecar(true)
                .build();
        SceneExportOptions gltfMergedOpts = SceneExportOptions.builder()
                .excludeBlockId("minecraft:stone")
                .writeMetadataSidecar(true)
                .build();
        SceneExportOptions gltfInstancedOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .excludeBlockId("minecraft:stone")
                .writeMetadataSidecar(true)
                .build();

        Path objDir = tempDir.resolve("excl_obj");
        Path glbDir = tempDir.resolve("excl_glb");
        Path instDir = tempDir.resolve("excl_inst");

        assertThrows(IOException.class, () -> world.exportScene(req, objDir, "empty", WavefrontObjExporter.instance(), objOpts));
        assertThrows(IOException.class, () -> world.exportScene(req, glbDir, "empty", GltfSceneExporter.glb(), gltfMergedOpts));
        assertThrows(IOException.class, () -> world.exportScene(req, instDir, "empty", GltfSceneExporter.glb(), gltfInstancedOpts));

        assertDirectoryClean(objDir);
        assertDirectoryClean(glbDir);
        assertDirectoryClean(instDir);
    }

    @Test
    void yRangeClipsStreamingAndSnapshotGltfIdenticallyAndRejectsEmptyRange() throws Exception {
        Path worldDir = tempDir.resolve("yrange_stream_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Y Range Streaming World");

        Path region = worldDir.resolve("region/r.0.0.mca");
        // Section 0 (Y=0..15): stone at Y=4; Section 4 (Y=64..79): oak_planks at Y=68
        writeBlocksInSectionRegion(region, 0, 0, 0, Map.of(blockIndex(3, 4, 3), "minecraft:stone"));
        writeBlocksInSectionRegion(region, 0, 0, 4, Map.of(blockIndex(5, 4, 5), "minecraft:oak_planks"));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 0, 0);

        SceneBuildRequest req = SceneBuildRequest.builder(area).build();
        SceneExportOptions yOpts = SceneExportOptions.builder()
                .yRange(64, 80)
                .originMode(ExportOriginMode.ANCHOR)
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult streamRes = world.exportScene(
                req, tempDir.resolve("yrange_stream"), "clipped", GltfSceneExporter.glb(), yOpts);
        VoxelSceneSnapshot snapshot = world.buildScene(SceneBuildRequest.builder(area)
                .meshBuildOptions(yOpts.toMeshBuildOptions())
                .build());
        assertEquals(1, snapshot.blockCount());
        assertEquals(68.0, snapshot.bounds().minY(), 1e-6);
        assertEquals(69.0, snapshot.bounds().maxY(), 1e-6);

        SceneExportResult snapRes = GltfSceneExporter.glb().exportScene(
                snapshot, tempDir.resolve("yrange_snap"), "clipped", yOpts);
        assertResultsAndMetadataMatch(streamRes, snapRes, true);
        assertGlbNodesAndBoundsMatch(streamRes.primaryFile(), snapRes.primaryFile());

        JsonObject meta = JsonParser.parseString(
                Files.readString(streamRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(64, meta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(80, meta.getAsJsonObject("options").get("maxY").getAsInt());
        JsonObject bounds = meta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds");
        assertEquals(68.0, bounds.getAsJsonArray("min").get(1).getAsDouble(), 1e-6);
        assertEquals(69.0, bounds.getAsJsonArray("max").get(1).getAsDouble(), 1e-6);

        // Clipping to an empty Y range (16..32) must throw IOException cleanly across all exporters.
        SceneExportOptions emptyObjOpts = SceneExportOptions.builder().yRange(16, 32).build();
        SceneExportOptions emptyInstOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .yRange(16, 32)
                .build();
        Path emptyObjDir = tempDir.resolve("yrange_empty_obj");
        Path emptyGlbDir = tempDir.resolve("yrange_empty_glb");
        Path emptyInstDir = tempDir.resolve("yrange_empty_inst");
        assertThrows(IOException.class, () -> world.exportScene(req, emptyObjDir, "empty", WavefrontObjExporter.instance(), emptyObjOpts));
        assertThrows(IOException.class, () -> world.exportScene(req, emptyGlbDir, "empty", GltfSceneExporter.glb(), emptyObjOpts));
        assertThrows(IOException.class, () -> world.exportScene(req, emptyInstDir, "empty", GltfSceneExporter.glb(), emptyInstOpts));
        assertDirectoryClean(emptyObjDir);
        assertDirectoryClean(emptyGlbDir);
        assertDirectoryClean(emptyInstDir);
    }

    private static void assertDirectoryClean(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            List<Path> entries = stream.filter(p -> !p.equals(dir)).toList();
            assertTrue(entries.isEmpty(), "Expected zero leftover temp files, outputs, or empty directories, found: " + entries);
        }
    }

    private static void assertResultsAndMetadataMatch(
            SceneExportResult streamRes,
            SceneExportResult snapRes,
            boolean checkWorldBlockInStreamOnly) throws Exception {
        assertEquals(snapRes.format(), streamRes.format());
        assertEquals(snapRes.vertexCount(), streamRes.vertexCount());
        assertEquals(snapRes.faceCount(), streamRes.faceCount());
        assertEquals(snapRes.materialCount(), streamRes.materialCount());
        assertEquals(snapRes.auxiliaryFiles().size(), streamRes.auxiliaryFiles().size());

        JsonObject streamMeta = JsonParser.parseString(
                Files.readString(streamRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject snapMeta = JsonParser.parseString(
                Files.readString(snapRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();

        assertEquals(snapMeta.getAsJsonObject("selection"), streamMeta.getAsJsonObject("selection"));
        assertEquals(snapMeta.getAsJsonObject("coordinateSystem"), streamMeta.getAsJsonObject("coordinateSystem"));
        assertEquals(snapMeta.getAsJsonObject("options"), streamMeta.getAsJsonObject("options"));
        assertEquals(snapMeta.getAsJsonObject("statistics"), streamMeta.getAsJsonObject("statistics"));
        assertEquals(snapMeta.getAsJsonObject("warningsSummary"), streamMeta.getAsJsonObject("warningsSummary"));
        assertEquals(snapMeta.getAsJsonObject("files"), streamMeta.getAsJsonObject("files"));
        if (checkWorldBlockInStreamOnly) {
            assertTrue(streamMeta.has("world"));
        }
    }

    private static void assertGlbNodesAndBoundsMatch(Path glbA, Path glbB) throws IOException {
        JsonObject jsonA = readGlbJson(Files.readAllBytes(glbA));
        JsonObject jsonB = readGlbJson(Files.readAllBytes(glbB));
        assertGltfJsonNodesMatch(jsonA, jsonB);
    }

    private static void assertGltfNodesMatch(Path gltfA, Path gltfB) throws IOException {
        JsonObject jsonA = JsonParser.parseString(Files.readString(gltfA, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject jsonB = JsonParser.parseString(Files.readString(gltfB, StandardCharsets.UTF_8)).getAsJsonObject();
        assertGltfJsonNodesMatch(jsonA, jsonB);
    }

    private static void assertGltfJsonNodesMatch(JsonObject jsonA, JsonObject jsonB) {
        JsonArray nodesA = jsonA.getAsJsonArray("nodes");
        JsonArray nodesB = jsonB.getAsJsonArray("nodes");
        assertEquals(nodesB.size(), nodesA.size());
        for (int i = 0; i < nodesA.size(); i++) {
            JsonObject na = nodesA.get(i).getAsJsonObject();
            JsonObject nb = nodesB.get(i).getAsJsonObject();
            assertEquals(nb.get("name"), na.get("name"));
            assertEquals(nb.get("translation"), na.get("translation"));
        }
        assertEquals(jsonB.getAsJsonArray("materials").size(), jsonA.getAsJsonArray("materials").size());

        // Compare POSITION accessor min/max bounds per primitive.
        JsonArray meshesA = jsonA.getAsJsonArray("meshes");
        JsonArray meshesB = jsonB.getAsJsonArray("meshes");
        JsonArray accA = jsonA.getAsJsonArray("accessors");
        JsonArray accB = jsonB.getAsJsonArray("accessors");
        assertEquals(meshesB.size(), meshesA.size());
        for (int m = 0; m < meshesA.size(); m++) {
            JsonArray primsA = meshesA.get(m).getAsJsonObject().getAsJsonArray("primitives");
            JsonArray primsB = meshesB.get(m).getAsJsonObject().getAsJsonArray("primitives");
            assertEquals(primsB.size(), primsA.size());
            for (int p = 0; p < primsA.size(); p++) {
                int posIdxA = primsA.get(p).getAsJsonObject().getAsJsonObject("attributes").get("POSITION").getAsInt();
                int posIdxB = primsB.get(p).getAsJsonObject().getAsJsonObject("attributes").get("POSITION").getAsInt();
                assertEquals(accB.get(posIdxB).getAsJsonObject().get("min"),
                        accA.get(posIdxA).getAsJsonObject().get("min"));
                assertEquals(accB.get(posIdxB).getAsJsonObject().get("max"),
                        accA.get(posIdxA).getAsJsonObject().get("max"));
            }
        }
    }

    private static JsonObject readGlbJson(byte[] glbBytes) {
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(12);
        int jsonLen = buf.getInt();
        int jsonType = buf.getInt();
        assertEquals(0x4E4F534A, jsonType);
        byte[] jsonBytes = new byte[jsonLen];
        buf.get(jsonBytes);
        return JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static Path createMultiChunkWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Streaming Test World")
                .putInt("GameType", 1)
                .putInt("SpawnX", 0)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 0)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        // Create 4 chunks across 4 region quadrants (-1,-1), (0,-1), (-1,0), (0,0)
        writeSingleChunkRegion(worldDir.resolve("region/r.-1.-1.mca"), 31, 31, "minecraft:stone", 4);
        writeSingleChunkRegion(worldDir.resolve("region/r.0.-1.mca"), 0, 31, "minecraft:oak_leaves", 4);
        writeSingleChunkRegion(worldDir.resolve("region/r.-1.0.mca"), 31, 0, "minecraft:stone", 5);
        writeSingleChunkRegion(worldDir.resolve("region/r.0.0.mca"), 0, 0, "minecraft:oak_leaves", 5);
        return worldDir;
    }

    private static void writeSingleChunkRegion(
            Path regionPath, int localChunkX, int localChunkZ, String blockId, int sectionY) throws IOException {
        var palette = ListBinaryTag.builder(BinaryTagTypes.COMPOUND)
                .add(CompoundBinaryTag.builder().putString("Name", blockId).build())
                .build();
        var section = CompoundBinaryTag.builder()
                .putInt("Y", sectionY)
                .put("block_states", CompoundBinaryTag.builder().put("palette", palette).build())
                .build();
        var root = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();
        ByteArrayOutputStream nbtOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(root, nbtOut, BinaryTagIO.Compression.NONE);
        byte[] payload = nbtOut.toByteArray();

        int slot = localChunkX + localChunkZ * 32;
        ByteBuffer bytes = ByteBuffer.allocate(3 * 4096);
        bytes.putInt(slot * 4, (2 << 8) | 1);
        bytes.putInt(4096 + slot * 4, 1);
        bytes.position(2 * 4096);
        bytes.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(regionPath, bytes.array());
    }

    private static void writeLevelDat(Path worldDir, String levelName) throws IOException {
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", levelName)
                .putInt("GameType", 1)
                .putInt("SpawnX", 0)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 0)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);
    }

    private static void writeBlocksInSectionRegion(
            Path regionPath,
            int localChunkX,
            int localChunkZ,
            int sectionY,
            Map<Integer, String> blocks) throws IOException {
        List<String> paletteNames = new java.util.ArrayList<>();
        paletteNames.add("minecraft:air");
        for (String name : blocks.values()) {
            if (!paletteNames.contains(name)) {
                paletteNames.add(name);
            }
        }
        ListBinaryTag.Builder<CompoundBinaryTag> paletteBuilder = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        for (String name : paletteNames) {
            paletteBuilder.add(CompoundBinaryTag.builder().putString("Name", name).build());
        }
        long[] packed = new long[256];
        for (Map.Entry<Integer, String> entry : blocks.entrySet()) {
            int idx = entry.getKey();
            int paletteIdx = paletteNames.indexOf(entry.getValue());
            int longIdx = idx / 16;
            int bitOffset = (idx % 16) * 4;
            packed[longIdx] |= (long) paletteIdx << bitOffset;
        }
        var section = CompoundBinaryTag.builder()
                .putInt("Y", sectionY)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", paletteBuilder.build())
                        .putLongArray("data", packed)
                        .build())
                .build();
        var chunkRoot = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();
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

    private static Path createSyntheticClientJar(Path jarPath) throws IOException {
        List<String> faces = List.of("down", "up", "north", "south", "west", "east");
        StringBuilder faceJson = new StringBuilder();
        for (int i = 0; i < faces.size(); i++) {
            if (i > 0) {
                faceJson.append(',');
            }
            faceJson.append('"').append(faces.get(i)).append("\":{\"texture\":\"#all\"}");
        }
        String cubeModelTemplate = "{\"textures\":{\"all\":\"%s\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
                + faceJson + "}}]}";

        Map<String, byte[]> entries = Map.of(
                "version.json", "{\"id\":\"1.21.1\",\"world_version\":3955,\"pack_version\":{\"resource\":34}}"
                        .getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/blockstates/stone.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}".getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/blockstates/oak_leaves.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/oak_leaves\"}}}".getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/models/block/stone.json",
                String.format(cubeModelTemplate, "minecraft:block/stone").getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/models/block/oak_leaves.json",
                String.format(cubeModelTemplate, "minecraft:block/oak_leaves").getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/textures/block/stone.png", solidPng(16, 16, 0xFF888888),
                "assets/minecraft/textures/block/oak_leaves.png", leafPngWithTransparency(16, 16)
        );
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return jarPath;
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

    private static byte[] leafPngWithTransparency(int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, ((x + y) % 2 == 0) ? 0xFF2E7D32 : 0x00000000);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
