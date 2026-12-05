package com.mcworldexplorer.sdk;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.map.MapSamplingFixtures;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBatch;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
import com.mcworldexplorer.voxel.mesh.RenderLayer;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class SceneExportAbstractionTest {

    @TempDir
    Path tempDir;

    @Test
    void originModesTransformVerticesAndComputeExactOriginOffset() throws Exception {
        // Anchor at chunk (10, -5) => worldOrigin (160, -80).
        // Local box in chunk: X=[2, 6], Y=[64, 68], Z=[1, 3].
        // Anchor-space center = (4.0, 66.0, 2.0), minY = 64.0.
        VoxelSceneSnapshot scene = buildNonZeroAnchorScene();
        SceneExporter exporter = WavefrontObjExporter.instance();
        assertEquals(SceneExportFormat.WAVEFRONT_OBJ, exporter.format());

        // 1. ANCHOR (default)
        Path anchorDir = tempDir.resolve("anchor");
        SceneExportResult anchorRes = exporter.exportScene(
                scene,
                anchorDir,
                "scene_anchor",
                SceneExportOptions.builder()
                        .originMode(ExportOriginMode.ANCHOR)
                        .writeMetadataSidecar(true)
                        .build());
        assertEquals(SceneExportFormat.WAVEFRONT_OBJ, anchorRes.format());
        assertTrue(anchorRes.metadataFile().isPresent());
        List<double[]> anchorVerts = parseVertices(anchorRes.primaryFile());
        assertEquals(2, anchorVerts.size());
        assertVec3(2.0, 64.0, 1.0, anchorVerts.get(0));
        assertVec3(6.0, 68.0, 3.0, anchorVerts.get(1));

        JsonObject anchorMeta = JsonParser.parseString(
                Files.readString(anchorRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, anchorMeta.get("schemaVersion").getAsInt());
        JsonObject anchorOffset = anchorMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
        assertEquals(-160.0, anchorOffset.get("x").getAsDouble(), 1e-6);
        assertEquals(0.0, anchorOffset.get("y").getAsDouble(), 1e-6);
        assertEquals(80.0, anchorOffset.get("z").getAsDouble(), 1e-6);

        // 2. CENTERED
        Path centeredDir = tempDir.resolve("centered");
        SceneExportResult centeredRes = exporter.exportScene(
                scene,
                centeredDir,
                "scene_centered",
                SceneExportOptions.builder()
                        .originMode(ExportOriginMode.CENTERED)
                        .writeMetadataSidecar(true)
                        .build());
        List<double[]> centeredVerts = parseVertices(centeredRes.primaryFile());
        assertVec3(-2.0, 0.0, -1.0, centeredVerts.get(0));
        assertVec3(2.0, 4.0, 1.0, centeredVerts.get(1));

        JsonObject centeredMeta = JsonParser.parseString(
                Files.readString(centeredRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject centeredOffset = centeredMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
        assertEquals(-164.0, centeredOffset.get("x").getAsDouble(), 1e-6);
        assertEquals(-64.0, centeredOffset.get("y").getAsDouble(), 1e-6);
        assertEquals(78.0, centeredOffset.get("z").getAsDouble(), 1e-6);
        JsonArray centeredMin = centeredMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds").getAsJsonArray("min");
        JsonArray centeredMax = centeredMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds").getAsJsonArray("max");
        assertVec3(-2.0, 0.0, -1.0, new double[]{centeredMin.get(0).getAsDouble(), centeredMin.get(1).getAsDouble(), centeredMin.get(2).getAsDouble()});
        assertVec3(2.0, 4.0, 1.0, new double[]{centeredMax.get(0).getAsDouble(), centeredMax.get(1).getAsDouble(), centeredMax.get(2).getAsDouble()});

        // 3. WORLD
        Path worldDir = tempDir.resolve("world");
        SceneExportResult worldRes = exporter.exportScene(
                scene,
                worldDir,
                "scene_world",
                SceneExportOptions.builder()
                        .originMode(ExportOriginMode.WORLD)
                        .writeMetadataSidecar(true)
                        .build());
        List<double[]> worldVerts = parseVertices(worldRes.primaryFile());
        assertVec3(162.0, 64.0, -79.0, worldVerts.get(0));
        assertVec3(166.0, 68.0, -77.0, worldVerts.get(1));

        JsonObject worldMeta = JsonParser.parseString(
                Files.readString(worldRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject worldOffset = worldMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("originOffset");
        assertEquals(0.0, worldOffset.get("x").getAsDouble(), 1e-6);
        assertEquals(0.0, worldOffset.get("y").getAsDouble(), 1e-6);
        assertEquals(0.0, worldOffset.get("z").getAsDouble(), 1e-6);
    }

    @Test
    void mcWorldExportSceneWritesWorldMetadataWithRelativeFilenamesOnly() throws Exception {
        Path worldDir = createSyntheticWorld(tempDir.resolve("meta_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.of(ChunkRectangle.target(0, 0, 0, 0));

        // Disabled sidecar by default
        Path noMetaDir = tempDir.resolve("no_meta");
        SceneExportResult noMeta = world.exportScene(req, noMetaDir, "plain", SceneExportOptions.defaults());
        assertTrue(noMeta.metadataFile().isEmpty());
        assertFalse(Files.exists(noMetaDir.resolve("plain.export.json")));

        // Enabled sidecar
        Path withMetaDir = tempDir.resolve("with_meta");
        SceneExportResult withMeta = world.exportScene(
                req,
                withMetaDir,
                "with_sidecar",
                SceneExportOptions.builder()
                        .originMode(ExportOriginMode.CENTERED)
                        .writeMetadataSidecar(true)
                        .build());
        Path jsonPath = withMeta.metadataFile().orElseThrow();
        assertTrue(Files.isRegularFile(jsonPath));
        assertEquals("with_sidecar.export.json", jsonPath.getFileName().toString());

        JsonObject root = JsonParser.parseString(Files.readString(jsonPath, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, root.get("schemaVersion").getAsInt());
        assertEquals("WAVEFRONT_OBJ", root.getAsJsonObject("exporter").get("format").getAsString());
        assertEquals(WorldExplorerSdk.version(), root.getAsJsonObject("exporter").get("version").getAsString());

        JsonObject worldNode = root.getAsJsonObject("world");
        assertEquals("Abstraction Test World", worldNode.get("levelName").getAsString());
        assertEquals("minecraft:overworld", worldNode.get("dimensionId").getAsString());
        assertEquals("1.21.1", worldNode.get("minecraftVersion").getAsString());

        JsonObject filesNode = root.getAsJsonObject("files");
        String primaryName = filesNode.get("primary").getAsString();
        assertEquals("with_sidecar.obj", primaryName);
        assertFalse(primaryName.contains("/") || primaryName.contains("\\") || primaryName.contains(":"));
        JsonArray aux = filesNode.getAsJsonArray("auxiliary");
        assertEquals(1, aux.size());
        assertEquals("with_sidecar.mtl", aux.get(0).getAsString());

        JsonObject stats = root.getAsJsonObject("statistics");
        assertEquals(withMeta.vertexCount(), stats.get("vertexCount").getAsInt());
        assertEquals(withMeta.faceCount(), stats.get("faceCount").getAsInt());
        assertEquals(withMeta.materialCount(), stats.get("materialCount").getAsInt());
        assertFalse(stats.get("textured").getAsBoolean());
    }

    @Test
    void reservedOptionsFailFastBeforeAnyIoAndInvalidBlockIdsRejected() throws Exception {
        VoxelSceneSnapshot scene = buildNonZeroAnchorScene();
        List<SceneExportOptions> unsupported = List.of(
                SceneExportOptions.builder().granularity(ExportGranularity.PER_BLOCK_INSTANCED).build(),
                SceneExportOptions.builder().granularity(ExportGranularity.PER_BLOCK_TYPE).build(),
                SceneExportOptions.builder().granularity(ExportGranularity.PER_BLOCK_NODES).build(),
                SceneExportOptions.builder().textureMode(ExportTextureMode.SEPARATE_TEXTURES).build());

        for (int i = 0; i < unsupported.size(); i++) {
            SceneExportOptions opts = unsupported.get(i);
            Path targetDir = tempDir.resolve("unsupported_" + i);
            assertThrows(UnsupportedOperationException.class,
                    () -> WavefrontObjExporter.instance().exportScene(scene, targetDir, "never_created", opts));
            assertFalse(Files.exists(targetDir), "Must not create directory when options are unsupported");
        }

        Path worldDir = createSyntheticWorld(tempDir.resolve("granularity_guard_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.of(ChunkRectangle.target(0, 0, 0, 0));
        for (ExportGranularity granularity : ExportGranularity.values()) {
            SceneExportOptions opts = SceneExportOptions.builder().granularity(granularity).build();
            assertDoesNotThrow(() -> GltfSceneExporter.glb().validateOptions(opts));
            assertDoesNotThrow(() -> GltfSceneExporter.gltf().validateOptions(opts));
            if (granularity != ExportGranularity.MERGED_SURFACE) {
                Path glbDir = tempDir.resolve("guard_glb_" + granularity.name());
                Path gltfDir = tempDir.resolve("guard_gltf_" + granularity.name());
                assertThrows(UnsupportedOperationException.class,
                        () -> GltfSceneExporter.glb().exportScene(scene, glbDir, "never_created", opts));
                assertThrows(UnsupportedOperationException.class,
                        () -> GltfSceneExporter.gltf().exportScene(scene, gltfDir, "never_created", opts));
                assertFalse(Files.exists(glbDir));
                assertFalse(Files.exists(gltfDir));
            }
        }
        assertDoesNotThrow(() -> Files.exists(world.directory()));
        assertNotNull(req);

        List<SceneExportOptions> mismatchedMeshOptions = List.of(
                SceneExportOptions.builder().capSelectionBoundaries(true).build(),
                SceneExportOptions.builder().solidLeaves(true).build(),
                SceneExportOptions.builder().excludeBlockId("minecraft:bedrock").build(),
                SceneExportOptions.builder().minY(60).build(),
                SceneExportOptions.builder().maxY(70).build());
        for (int i = 0; i < mismatchedMeshOptions.size(); i++) {
            SceneExportOptions opts = mismatchedMeshOptions.get(i);
            Path targetDir = tempDir.resolve("mismatched_" + i);
            Path gltfTargetDir = tempDir.resolve("mismatched_gltf_" + i);
            assertThrows(IllegalArgumentException.class,
                    () -> WavefrontObjExporter.instance().exportScene(scene, targetDir, "never_created", opts));
            assertThrows(IllegalArgumentException.class,
                    () -> GltfSceneExporter.glb().exportScene(scene, gltfTargetDir, "never_created", opts));
            assertFalse(Files.exists(targetDir), "Must not create directory when snapshot buildOptions mismatch");
            assertFalse(Files.exists(gltfTargetDir));
        }

        for (String badId : List.of("", "  ", "stone", "minecraft:", ":stone", "MINECRAFT:stone", "minecraft:stone\\bar")) {
            assertThrows(IllegalArgumentException.class,
                    () -> SceneExportOptions.builder().excludeBlockId(badId),
                    () -> "Expected rejection for block ID: " + badId);
        }
    }

    @Test
    void formatEnumAndMcWorldExportWithMeshOptionsAndProgressWorkEndToEnd() throws Exception {
        assertEquals("obj", SceneExportFormat.WAVEFRONT_OBJ.primaryExtension());
        assertEquals("glb", SceneExportFormat.GLB.primaryExtension());
        assertEquals("glTF 2.0 Binary (.glb)", SceneExportFormat.GLB.displayName());
        assertEquals("gltf", SceneExportFormat.GLTF.primaryExtension());
        assertEquals("glTF 2.0 (.gltf + .bin)", SceneExportFormat.GLTF.displayName());

        assertSame(WavefrontObjExporter.instance(), SceneExporter.forFormat(SceneExportFormat.WAVEFRONT_OBJ));
        assertSame(GltfSceneExporter.glb(), SceneExporter.forFormat(SceneExportFormat.GLB));
        assertSame(GltfSceneExporter.gltf(), SceneExporter.forFormat(SceneExportFormat.GLTF));
        assertThrows(NullPointerException.class, () -> SceneExporter.forFormat(null));

        Path worldDir = createSyntheticWorld(tempDir.resolve("mesh_opts_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .meshBuildOptions(MeshBuildOptions.builder().build())
                .build();
        SceneExportOptions opts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.CENTERED)
                .capSelectionBoundaries(true)
                .solidLeaves(true)
                .excludeBlockId("minecraft:bedrock")
                .writeMetadataSidecar(true)
                .build();

        Set<SceneExportProgress.Stage> seenStages = EnumSet.noneOf(SceneExportProgress.Stage.class);
        Path outDir = tempDir.resolve("opts_export");
        SceneExportResult result = world.exportScene(
                req,
                outDir,
                "stone_opts",
                opts,
                (stage, completed, total, message) -> {
                    assertNotNull(stage);
                    assertNotNull(message);
                    seenStages.add(stage);
                });

        assertTrue(Files.isRegularFile(result.primaryFile()));
        Path sidecar = result.metadataFile().orElseThrow();
        assertTrue(Files.isRegularFile(sidecar));

        assertTrue(seenStages.contains(SceneExportProgress.Stage.LOADING_CHUNKS));
        assertTrue(seenStages.contains(SceneExportProgress.Stage.BUILDING_MESH));
        assertTrue(seenStages.contains(SceneExportProgress.Stage.WRITING_EXPORT));
        assertTrue(seenStages.contains(SceneExportProgress.Stage.COMMITTING));

        JsonObject meta = JsonParser.parseString(Files.readString(sidecar, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject optsJson = meta.getAsJsonObject("options");
        assertTrue(optsJson.get("capSelectionBoundaries").getAsBoolean());
        assertTrue(optsJson.get("solidLeaves").getAsBoolean());
        assertEquals("minecraft:bedrock", optsJson.getAsJsonArray("excludedBlockIds").get(0).getAsString());
        assertFalse(optsJson.has("minY"));
        assertFalse(optsJson.has("maxY"));
    }

    @Test
    void yRangeValidationAndIntersectionMergingWorkAcrossExporters() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> SceneExportOptions.builder().yRange(12, 11));
        assertThrows(IllegalArgumentException.class, () -> SceneExportOptions.builder().minY(12).maxY(11).build());

        SceneExportOptions cleared = SceneExportOptions.builder()
                .yRange(10, 20)
                .clearMinY()
                .clearMaxY()
                .build();
        assertTrue(cleared.minY().isEmpty());
        assertTrue(cleared.maxY().isEmpty());

        Path worldDir = createMultiLayerWorld(tempDir.resolve("y_merge_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 0, 0);

        // Intersection of [2, 10] and [4, 7] -> [4, 7]
        SceneBuildRequest reqRange = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().yRange(2, 10).build())
                .build();
        SceneExportOptions optsRange = SceneExportOptions.builder()
                .yRange(4, 7)
                .capSelectionBoundaries(true)
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult objRes = world.exportScene(
                reqRange, tempDir.resolve("merge_obj"), "merged", WavefrontObjExporter.instance(), optsRange);
        JsonObject objMeta = JsonParser.parseString(
                Files.readString(objRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(4, objMeta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(7, objMeta.getAsJsonObject("options").get("maxY").getAsInt());
        JsonObject objBounds = objMeta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds");
        assertEquals(4.0, objBounds.getAsJsonArray("min").get(1).getAsDouble(), 1e-6);
        assertEquals(8.0, objBounds.getAsJsonArray("max").get(1).getAsDouble(), 1e-6);

        // One-sided bounds from request (minY=4) and options (maxY=7) merge into [4, 7]
        SceneBuildRequest reqMinOnly = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minY(4).build())
                .build();
        SceneExportOptions optsMaxOnly = SceneExportOptions.builder()
                .maxY(7)
                .capSelectionBoundaries(true)
                .writeMetadataSidecar(true)
                .build();
        SceneExportResult glbRes = world.exportScene(
                reqMinOnly, tempDir.resolve("merge_glb"), "merged_glb", GltfSceneExporter.glb(), optsMaxOnly);
        JsonObject glbMeta = JsonParser.parseString(
                Files.readString(glbRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(4, glbMeta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(7, glbMeta.getAsJsonObject("options").get("maxY").getAsInt());
        assertEquals(objRes.vertexCount(), glbRes.vertexCount());
        assertEquals(objRes.faceCount(), glbRes.faceCount());

        // Empty intersection -> immediate IllegalArgumentException before any I/O
        SceneBuildRequest reqHigh = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minY(10).build())
                .build();
        SceneExportOptions optsLow = SceneExportOptions.builder().maxY(5).build();
        Path emptyIntersectionDir = tempDir.resolve("empty_intersection");
        assertThrows(IllegalArgumentException.class, () -> world.exportScene(
                reqHigh, emptyIntersectionDir, "nope", GltfSceneExporter.glb(), optsLow));
        assertFalse(Files.exists(emptyIntersectionDir));
    }

    @Test
    void cancellationWithSidecarLeavesZeroOutputOrTempFiles() throws Exception {
        VoxelSceneSnapshot scene = buildNonZeroAnchorScene();
        Path cancelDir = tempDir.resolve("cancel_sidecar");
        SceneExportOptions opts = SceneExportOptions.builder()
                .originMode(ExportOriginMode.WORLD)
                .writeMetadataSidecar(true)
                .build();
        CancellationSignal cancel = () -> true;

        assertThrows(CancellationException.class,
                () -> WavefrontObjExporter.instance().exportScene(scene, cancelDir, "aborted_meta", opts, cancel));
        assertFalse(Files.exists(cancelDir.resolve("aborted_meta.obj")));
        assertFalse(Files.exists(cancelDir.resolve("aborted_meta.mtl")));
        assertFalse(Files.exists(cancelDir.resolve("aborted_meta.export.json")));
        if (Files.exists(cancelDir)) {
            try (var entries = Files.list(cancelDir)) {
                assertEquals(0L, entries.count(), "Expected zero leftover temp or output files on cancellation");
            }
        }
    }

    @Test
    void objExportResultImplementsSceneExportResult() {
        Path obj = tempDir.resolve("demo.obj");
        Path mtl = tempDir.resolve("demo.mtl");
        Path atlas = tempDir.resolve("demo_atlas.png");
        ObjExportResult result = new ObjExportResult(obj, mtl, Optional.of(atlas), 12, 4, 2);

        SceneExportResult view = result;
        assertEquals(SceneExportFormat.WAVEFRONT_OBJ, view.format());
        assertEquals(obj, view.primaryFile());
        assertEquals(List.of(mtl, atlas), view.auxiliaryFiles());
        assertTrue(view.metadataFile().isEmpty());
        assertEquals(12, view.vertexCount());
        assertEquals(4, view.faceCount());
        assertEquals(2, view.materialCount());
    }

    private static VoxelSceneSnapshot buildNonZeroAnchorScene() {
        float[] positions = {
                2, 64, 1,
                6, 68, 3
        };
        float[] normals = {
                0, 1, 0,
                0, 1, 0
        };
        // Minimal valid triangle index array referencing the 2 vertices.
        int[] indices = {0, 1, 0};
        MeshBatch batch = new MeshBatch(RenderLayer.OPAQUE, 0x808080, 1.0f, 1, positions, normals, indices);
        MeshBounds bounds = new MeshBounds(2, 64, 1, 6, 68, 3);
        ChunkCoordinate coord = new ChunkCoordinate(10, -5);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, 160L, -80L, List.of(batch), bounds, 1, 0, 2, 3,
                List.of(new MeshWarning(MeshWarning.Code.FALLBACK_BLOCK, coord, "test", 3)));
        return new VoxelSceneSnapshot(
                160L, -80L, List.of(chunk), bounds, 1, 0, 2, 3,
                List.of(new MeshWarning(MeshWarning.Code.FALLBACK_BLOCK, coord, "test", 3)));
    }

    private static List<double[]> parseVertices(Path objFile) throws Exception {
        return Files.readAllLines(objFile, StandardCharsets.UTF_8).stream()
                .filter(line -> line.startsWith("v "))
                .map(line -> line.substring(2).trim().split("\\s+"))
                .map(parts -> new double[]{
                        Double.parseDouble(parts[0]),
                        Double.parseDouble(parts[1]),
                        Double.parseDouble(parts[2])
                })
                .toList();
    }

    private static void assertVec3(double x, double y, double z, double[] actual) {
        assertEquals(x, actual[0], 1e-5);
        assertEquals(y, actual[1], 1e-5);
        assertEquals(z, actual[2], 1e-5);
    }

    private static Path createMultiLayerWorld(Path worldDir) throws Exception {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Multi Layer Test World")
                .putInt("GameType", 1)
                .putInt("SpawnX", 8)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 8)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        List<String> paletteNames = List.of("minecraft:air", "minecraft:bedrock", "minecraft:stone", "minecraft:oak_planks");
        var palette = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        for (String name : paletteNames) {
            palette.add(CompoundBinaryTag.builder().putString("Name", name).build());
        }
        long[] packed = new long[256];
        for (int y = 0; y <= 11; y++) {
            int paletteIdx = y <= 3 ? 1 : (y <= 7 ? 2 : 3);
            int idx = y * 256 + 4 * 16 + 4;
            packed[idx / 16] |= (long) paletteIdx << ((idx % 16) * 4);
        }
        var section = CompoundBinaryTag.builder()
                .putInt("Y", 0)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", palette.build())
                        .putLongArray("data", packed)
                        .build())
                .build();
        var chunkRoot = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();
        ByteArrayOutputStream nbtOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(chunkRoot, nbtOut, BinaryTagIO.Compression.NONE);
        byte[] payload = nbtOut.toByteArray();
        ByteBuffer regionBytes = ByteBuffer.allocate(3 * 4096);
        regionBytes.putInt(0, (2 << 8) | 1);
        regionBytes.putInt(4096, 1);
        regionBytes.position(2 * 4096);
        regionBytes.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(worldDir.resolve("region").resolve("r.0.0.mca"), regionBytes.array());
        return worldDir;
    }

    private static Path createSyntheticWorld(Path worldDir) throws Exception {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Abstraction Test World")
                .putInt("GameType", 1)
                .putInt("SpawnX", 8)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 8)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);
        MapSamplingFixtures.region(worldDir.resolve("region").resolve("r.0.0.mca"), "minecraft:stone", 4, 1, 0);
        return worldDir;
    }
}
