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
                SceneExportOptions.builder().minX(0L).build(),
                SceneExportOptions.builder().maxX(15L).build(),
                SceneExportOptions.builder().minY(60).build(),
                SceneExportOptions.builder().maxY(70).build(),
                SceneExportOptions.builder().minZ(0L).build(),
                SceneExportOptions.builder().maxZ(15L).build());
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
        assertFalse(optsJson.has("minX"));
        assertFalse(optsJson.has("maxX"));
        assertFalse(optsJson.has("minY"));
        assertFalse(optsJson.has("maxY"));
        assertFalse(optsJson.has("minZ"));
        assertFalse(optsJson.has("maxZ"));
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
    void threeAxisIntersectionMergingAndDisjointChunkRejectionWorkAcrossExporters() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> SceneExportOptions.builder().xRange(10L, 9L));
        assertThrows(IllegalArgumentException.class, () -> SceneExportOptions.builder().zRange(10L, 9L));
        assertThrows(IllegalArgumentException.class,
                () -> SceneExportOptions.builder().blockBox(0L, 0, 10L, 5L, 5, 9L));

        SceneExportOptions cleared = SceneExportOptions.builder()
                .blockBox(1L, 2, 3L, 4L, 5, 6L)
                .clearMinX().clearMaxX()
                .clearMinY().clearMaxY()
                .clearMinZ().clearMaxZ()
                .build();
        assertTrue(cleared.minX().isEmpty());
        assertTrue(cleared.maxX().isEmpty());
        assertTrue(cleared.minY().isEmpty());
        assertTrue(cleared.maxY().isEmpty());
        assertTrue(cleared.minZ().isEmpty());
        assertTrue(cleared.maxZ().isEmpty());

        Path worldDir = createLocalHouseWorld(tempDir.resolve("aabb_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        // Select chunks (0,0) and (1,0), while the 3x3x3 stone core sits inside (0,0) at [4..6]x[4..6]x[4..6]
        // surrounded by a bedrock shell at [3..7]^3 plus an oak_planks block at (12,4,12) and chunk (1,0) stone.
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 0);

        // 1. Empty X/Z intersection between request and options -> fail-fast before any I/O
        SceneBuildRequest reqXHigh = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minX(10L).build())
                .build();
        Path emptyXDir = tempDir.resolve("empty_x_intersection");
        assertThrows(IllegalArgumentException.class, () -> world.exportScene(
                reqXHigh, emptyXDir, "nope", GltfSceneExporter.glb(),
                SceneExportOptions.builder().maxX(5L).build()));
        assertFalse(Files.exists(emptyXDir));

        SceneBuildRequest reqZHigh = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minZ(10L).build())
                .build();
        Path emptyZDir = tempDir.resolve("empty_z_intersection");
        assertThrows(IllegalArgumentException.class, () -> world.exportScene(
                reqZHigh, emptyZDir, "nope", GltfSceneExporter.glb(),
                SceneExportOptions.builder().maxZ(5L).build()));
        assertFalse(Files.exists(emptyZDir));

        // 2. Merged AABB disjoint from selected chunk range (0..31, 0..15) -> fail-fast before any I/O
        Path disjointDir = tempDir.resolve("disjoint_aabb");
        assertThrows(IllegalArgumentException.class, () -> world.exportScene(
                SceneBuildRequest.of(area),
                disjointDir,
                "nope",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder().blockBox(100L, 4, 0L, 110L, 8, 15L).build()));
        assertFalse(Files.exists(disjointDir));

        // 3. Merge request (minX=4, minY=4, minZ=4) and options (maxX=6, maxY=6, maxZ=6) -> non-16-aligned local box [4..6]^3
        SceneBuildRequest reqMin = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minX(4L).minY(4).minZ(4L).build())
                .build();
        SceneExportOptions uncappedOpts = SceneExportOptions.builder()
                .maxX(6L).maxY(6).maxZ(6L)
                .capSelectionBoundaries(false)
                .writeMetadataSidecar(true)
                .build();
        SceneExportOptions cappedOpts = SceneExportOptions.builder()
                .maxX(6L).maxY(6).maxZ(6L)
                .capSelectionBoundaries(true)
                .writeMetadataSidecar(true)
                .build();

        // Since [4..6]x[4..6]x[4..6] is surrounded by bedrock shell at [3..7]^3, uncapped has 0 visible faces;
        // let's test [4..6]x[4..7]x[4..6] where top Y=7 is exposed in uncapped, while X/Z/bottom are bedrock-occluded!
        SceneBuildRequest reqExposedTop = SceneBuildRequest.builder(area)
                .meshBuildOptions(MeshBuildOptions.builder().minX(4L).minY(4).minZ(4L).build())
                .build();
        SceneExportOptions uncappedExposed = SceneExportOptions.builder()
                .maxX(6L).maxY(7).maxZ(6L)
                .capSelectionBoundaries(false)
                .writeMetadataSidecar(true)
                .build();
        SceneExportOptions cappedExposed = SceneExportOptions.builder()
                .maxX(6L).maxY(7).maxZ(6L)
                .capSelectionBoundaries(true)
                .writeMetadataSidecar(true)
                .build();

        SceneExportResult uncappedObj = world.exportScene(
                reqExposedTop, tempDir.resolve("aabb_obj_uncapped"), "box", WavefrontObjExporter.instance(), uncappedExposed);
        SceneExportResult cappedObj = world.exportScene(
                reqExposedTop, tempDir.resolve("aabb_obj_capped"), "box", WavefrontObjExporter.instance(), cappedExposed);
        SceneExportResult uncappedGlb = world.exportScene(
                reqExposedTop, tempDir.resolve("aabb_glb_uncapped"), "box", GltfSceneExporter.glb(), uncappedExposed);
        SceneExportResult cappedGlb = world.exportScene(
                reqExposedTop, tempDir.resolve("aabb_glb_capped"), "box", GltfSceneExporter.glb(), cappedExposed);

        assertEquals(uncappedObj.faceCount(), uncappedGlb.faceCount());
        assertEquals(cappedObj.faceCount(), cappedGlb.faceCount());
        // In [4..6]x[4..7]x[4..6]:
        // Y=4..6 is 3x3x3 stone surrounded by Y=3 bottom bedrock, Y=7 top bedrock shell at ring?
        // Wait: in createLocalHouseWorld, Y=7 is air above [4..6]x[4..6], so Y=4..6 stone (27 blocks) + Y=7 air = 0 extra blocks.
        // Only top 3x3=9 stone faces at Y=6 are exposed when uncapped (= 9 faces = 18 triangles).
        // When capped, 4 vertical X/Z cut sides (4 * 9 = 36) + 1 bottom Y=4 cut side (9) are newly exposed => 9 + 45 = 54 faces = 108 triangles!
        assertEquals(18, uncappedObj.faceCount());
        assertEquals(108, cappedObj.faceCount());

        JsonObject meta = JsonParser.parseString(
                Files.readString(cappedGlb.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject optsJson = meta.getAsJsonObject("options");
        assertEquals(4L, optsJson.get("minX").getAsLong());
        assertEquals(6L, optsJson.get("maxX").getAsLong());
        assertEquals(4, optsJson.get("minY").getAsInt());
        assertEquals(7, optsJson.get("maxY").getAsInt());
        assertEquals(4L, optsJson.get("minZ").getAsLong());
        assertEquals(6L, optsJson.get("maxZ").getAsLong());
        assertEquals(1, meta.getAsJsonObject("selection").get("chunkCount").getAsInt(),
                "Disjoint chunk (1,0) must not be counted in selection.chunkCount");
        JsonArray boundsMin = meta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds").getAsJsonArray("min");
        JsonArray boundsMax = meta.getAsJsonObject("coordinateSystem").getAsJsonObject("bounds").getAsJsonArray("max");
        assertVec3(4.0, 4.0, 4.0, new double[]{boundsMin.get(0).getAsDouble(), boundsMin.get(1).getAsDouble(), boundsMin.get(2).getAsDouble()});
        assertVec3(7.0, 7.0, 7.0, new double[]{boundsMax.get(0).getAsDouble(), boundsMax.get(1).getAsDouble(), boundsMax.get(2).getAsDouble()});
        assertNotNull(uncappedOpts);
        assertNotNull(cappedOpts);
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

    private static Path createLocalHouseWorld(Path worldDir) throws Exception {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Local AABB Test World")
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
        long[] c0Packed = new long[256];
        for (int y = 3; y <= 6; y++) {
            for (int z = 3; z <= 7; z++) {
                for (int x = 3; x <= 7; x++) {
                    boolean core = x >= 4 && x <= 6 && y >= 4 && y <= 6 && z >= 4 && z <= 6;
                    int paletteIdx = core ? 2 : 1;
                    int idx = y * 256 + z * 16 + x;
                    c0Packed[idx / 16] |= (long) paletteIdx << ((idx % 16) * 4);
                }
            }
        }
        int extraIdx = 4 * 256 + 12 * 16 + 12;
        c0Packed[extraIdx / 16] |= 3L << ((extraIdx % 16) * 4);
        var c0Section = CompoundBinaryTag.builder()
                .putInt("Y", 0)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", palette.build())
                        .putLongArray("data", c0Packed)
                        .build())
                .build();
        var c0Root = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(c0Section).build())
                .build();

        long[] c1Packed = new long[256];
        int c1Idx = 4 * 256 + 2 * 16 + 2;
        c1Packed[c1Idx / 16] |= 2L << ((c1Idx % 16) * 4);
        var c1Section = CompoundBinaryTag.builder()
                .putInt("Y", 0)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", palette.build())
                        .putLongArray("data", c1Packed)
                        .build())
                .build();
        var c1Root = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(c1Section).build())
                .build();

        ByteArrayOutputStream c0Out = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(c0Root, c0Out, BinaryTagIO.Compression.NONE);
        byte[] p0 = c0Out.toByteArray();

        ByteArrayOutputStream c1Out = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(c1Root, c1Out, BinaryTagIO.Compression.NONE);
        byte[] p1 = c1Out.toByteArray();

        int s0 = ((p0.length + 5) + 4095) / 4096;
        int s1 = ((p1.length + 5) + 4095) / 4096;
        ByteBuffer regionBytes = ByteBuffer.allocate((2 + s0 + s1) * 4096);
        regionBytes.putInt(0, (2 << 8) | s0);
        regionBytes.putInt(4, ((2 + s0) << 8) | s1);
        regionBytes.putInt(4096, 1);
        regionBytes.putInt(4100, 1);
        regionBytes.position(2 * 4096);
        regionBytes.putInt(p0.length + 1).put((byte) 3).put(p0);
        regionBytes.position((2 + s0) * 4096);
        regionBytes.putInt(p1.length + 1).put((byte) 3).put(p1);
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
