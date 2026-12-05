package com.mcworldexplorer.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.preview.PreviewExporter;
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.sdk.ExportGranularity;
import com.mcworldexplorer.sdk.ExportOriginMode;
import com.mcworldexplorer.sdk.ExportTextureMode;
import com.mcworldexplorer.sdk.SceneExportFormat;
import com.mcworldexplorer.sdk.SceneExportOptions;
import com.mcworldexplorer.sdk.SceneExportProgress;
import com.mcworldexplorer.sdk.SceneExportResult;
import com.mcworldexplorer.sdk.WavefrontObjExporter;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.resource.ModelRuleRegistry;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SceneExportDialogValidationTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultBaseNameSanitizesInvalidCharsFallbacksChineseAndBoundsLength() {
        ChunkRectangle rect = ChunkRectangle.target(-3, 12, -1, 14);
        assertEquals("My_World_-3_12", SceneExportDialog.defaultBaseName("My World!@#", rect));
        assertEquals("a_b_-3_12", SceneExportDialog.defaultBaseName("a..b", rect));
        assertEquals("mcwe_scene_-3_12", SceneExportDialog.defaultBaseName("纯中文存档名称", rect));
        assertEquals("mcwe_scene_-3_12", SceneExportDialog.defaultBaseName("...", rect));
        assertEquals("mcwe_scene_0_0", SceneExportDialog.defaultBaseName(null, ChunkRectangle.target(0, 0, 0, 0)));

        String longName = "A".repeat(200);
        String generated = SceneExportDialog.defaultBaseName(longName, ChunkRectangle.target(-1234, -5678, -1234, -5678));
        assertTrue(generated.length() <= 128);
        assertTrue(generated.endsWith("_-1234_-5678"));
        assertDoesNotThrow(() -> WavefrontObjExporter.validateBaseName(generated));
    }

    @Test
    void formatConstraintsClampObjGranularityAndTextureModeWhilePreservingAllFourGltfGranularities() {
        for (ExportGranularity granularity : ExportGranularity.values()) {
            assertEquals(ExportGranularity.MERGED_SURFACE,
                    SceneExportDialog.effectiveGranularity(SceneExportFormat.WAVEFRONT_OBJ, granularity));
            assertEquals(granularity,
                    SceneExportDialog.effectiveGranularity(SceneExportFormat.GLB, granularity));
            assertEquals(granularity,
                    SceneExportDialog.effectiveGranularity(SceneExportFormat.GLTF, granularity));

            SceneExportOptions glbOpts = SceneExportDialog.buildValidatedOptions(
                    SceneExportFormat.GLB,
                    granularity,
                    ExportOriginMode.CENTERED,
                    ExportTextureMode.SEPARATE_TEXTURES,
                    true, false, true, false, false, false, "");
            assertEquals(granularity, glbOpts.granularity());
            assertEquals(ExportTextureMode.SEPARATE_TEXTURES, glbOpts.textureMode());
        }
        assertEquals(ExportTextureMode.BAKED_ATLAS,
                SceneExportDialog.effectiveTextureMode(SceneExportFormat.WAVEFRONT_OBJ, ExportTextureMode.SEPARATE_TEXTURES));
        assertEquals(ExportTextureMode.SEPARATE_TEXTURES,
                SceneExportDialog.effectiveTextureMode(SceneExportFormat.GLTF, ExportTextureMode.SEPARATE_TEXTURES));

        assertTrue(SceneExportDialog.describeGranularityHint(SceneExportFormat.WAVEFRONT_OBJ, ExportGranularity.PER_BLOCK_NODES)
                .contains("OBJ 仅支持"));
        assertTrue(SceneExportDialog.describeGranularityHint(SceneExportFormat.GLB, ExportGranularity.PER_BLOCK_NODES)
                .contains("100,000"));
        assertTrue(SceneExportDialog.describeGranularityHint(SceneExportFormat.GLTF, ExportGranularity.PER_BLOCK_TYPE)
                .contains("种类"));

        SceneExportOptions objOptions = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.WAVEFRONT_OBJ,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.SEPARATE_TEXTURES,
                true,
                true,
                true,
                false,
                false,
                false,
                "");
        assertEquals(ExportGranularity.MERGED_SURFACE, objOptions.granularity());
        assertEquals(ExportTextureMode.BAKED_ATLAS, objOptions.textureMode());
    }

    @Test
    void validatesYRangeToggleBoundsAndRejectsInvalidInputs() {
        // When limitYRange is false, invalid text is ignored and no minY/maxY are set.
        SceneExportOptions disabled = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false, false, true, false, false, false, "",
                false, "not_int", "999999999999999");
        assertTrue(disabled.minY().isEmpty());
        assertTrue(disabled.maxY().isEmpty());

        // Double-sided negative-to-positive range
        SceneExportOptions both = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                true, false, true, false, false, false, "",
                true, " -64 ", " 320 ");
        assertEquals(-64, both.minY().orElseThrow());
        assertEquals(320, both.maxY().orElseThrow());

        // Single-sided minY only / maxY only
        SceneExportOptions minOnly = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLTF,
                ExportGranularity.PER_BLOCK_TYPE,
                ExportOriginMode.ANCHOR,
                ExportTextureMode.SEPARATE_TEXTURES,
                false, false, true, false, false, false, "",
                true, "10", "   ");
        assertEquals(10, minOnly.minY().orElseThrow());
        assertTrue(minOnly.maxY().isEmpty());

        SceneExportOptions maxOnly = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLTF,
                ExportGranularity.PER_BLOCK_TYPE,
                ExportOriginMode.ANCHOR,
                ExportTextureMode.SEPARATE_TEXTURES,
                false, false, true, false, false, false, "",
                true, "", "128");
        assertTrue(maxOnly.minY().isEmpty());
        assertEquals(128, maxOnly.maxY().orElseThrow());

        // Reject both empty, non-integer, overflow, and minY > maxY
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, false, false, true, false, false, false, "",
                true, " ", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, false, false, true, false, false, false, "",
                true, "abc", "100"));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, false, false, true, false, false, false, "",
                true, "-64", "999999999999999"));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, false, false, true, false, false, false, "",
                true, "120", "119"));
    }

    @Test
    void executeExportSupportsPerBlockNodesAndTypeWithYRangeWithoutModifyingWorld() throws Exception {
        Path worldDir = createMultiLayerWorld(tempDir.resolve("saves").resolve("multi_layer_world"));
        Map<Path, String> beforeDigests = snapshotFileDigests(worldDir);
        ChunkRectangle target = ChunkRectangle.target(0, 0, 0, 0);

        Path nodesDir = tempDir.resolve("exports_nodes");
        SceneExportDialog.ValidatedExportPlan nodesPlan = SceneExportDialog.validateAndBuildPlan(
                worldDir,
                nodesDir.toString(),
                "nodes_clipped",
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                true,
                false,
                true,
                false,
                false,
                false,
                "",
                true,
                "64",
                "69");

        SceneExportResult nodesResult = SceneExportDialog.executeExport(
                worldDir,
                WorldDimension.OVERWORLD_ID,
                target,
                null,
                "1.21.1",
                null,
                ModelRuleRegistry.defaults(),
                nodesPlan,
                CancellationSignal.NONE,
                SceneExportProgress.NONE);
        assertTrue(Files.isRegularFile(nodesResult.primaryFile()));
        JsonObject nodesMeta = JsonParser.parseString(
                Files.readString(nodesResult.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(64, nodesMeta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(69, nodesMeta.getAsJsonObject("options").get("maxY").getAsInt());
        JsonObject nodesStats = nodesMeta.getAsJsonObject("statistics");
        assertEquals(2, nodesStats.get("groupCount").getAsInt());
        assertEquals(6L, nodesStats.get("instanceCount").getAsLong());
        assertEquals(2, nodesStats.get("prototypeCount").getAsInt());

        Path typeDir = tempDir.resolve("exports_type");
        SceneExportDialog.ValidatedExportPlan typePlan = SceneExportDialog.validateAndBuildPlan(
                worldDir,
                typeDir.toString(),
                "type_clipped",
                SceneExportFormat.GLTF,
                ExportGranularity.PER_BLOCK_TYPE,
                ExportOriginMode.ANCHOR,
                ExportTextureMode.BAKED_ATLAS,
                true,
                false,
                true,
                false,
                false,
                false,
                "",
                true,
                "64",
                "69");

        SceneExportResult typeResult = SceneExportDialog.executeExport(
                worldDir,
                WorldDimension.OVERWORLD_ID,
                target,
                null,
                "1.21.1",
                null,
                ModelRuleRegistry.defaults(),
                typePlan,
                CancellationSignal.NONE,
                SceneExportProgress.NONE);
        assertTrue(Files.isRegularFile(typeResult.primaryFile()));
        JsonObject typeMeta = JsonParser.parseString(
                Files.readString(typeResult.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(64, typeMeta.getAsJsonObject("options").get("minY").getAsInt());
        assertEquals(69, typeMeta.getAsJsonObject("options").get("maxY").getAsInt());
        assertEquals(6L, typeMeta.getAsJsonObject("statistics").get("blockCount").getAsLong());

        assertEquals(beforeDigests, snapshotFileDigests(worldDir));
    }

    @Test
    void mergesQuickFiltersWithCustomBlockIdsAndRejectsInvalidBlockIds() {
        SceneExportOptions options = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_INSTANCED,
                ExportOriginMode.WORLD,
                ExportTextureMode.SEPARATE_TEXTURES,
                true,
                true,
                true,
                true,
                true,
                true,
                "minecraft:stone, minecraft:dirt\ncreate:brass_casing  mod_id:sub/block-1");

        assertTrue(options.excludedBlockIds().contains("minecraft:water"));
        assertTrue(options.excludedBlockIds().contains("minecraft:flowing_water"));
        assertTrue(options.excludedBlockIds().contains("minecraft:bedrock"));
        assertTrue(options.excludedBlockIds().contains("minecraft:barrier"));
        assertTrue(options.excludedBlockIds().contains("minecraft:light"));
        assertTrue(options.excludedBlockIds().contains("minecraft:structure_void"));
        assertTrue(options.excludedBlockIds().contains("minecraft:stone"));
        assertTrue(options.excludedBlockIds().contains("minecraft:dirt"));
        assertTrue(options.excludedBlockIds().contains("create:brass_casing"));
        assertTrue(options.excludedBlockIds().contains("mod_id:sub/block-1"));

        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false,
                false,
                true,
                false,
                false,
                false,
                "minecraft:stone, INVALID_BLOCK_NAME"));
    }

    @Test
    void rejectsOutputDirectoryInsideWorldDirectoryAndUnsafeBaseNames() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("saves").resolve("test_world"));
        Path insideSubdir = worldDir.resolve("exports");

        assertThrows(PreviewExporter.ExportException.class, () -> SceneExportDialog.validateAndBuildPlan(
                worldDir,
                worldDir.toString(),
                "scene_0_0",
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false,
                false,
                true,
                false,
                false,
                false,
                ""));

        assertThrows(PreviewExporter.ExportException.class, () -> SceneExportDialog.validateAndBuildPlan(
                worldDir,
                insideSubdir.toString(),
                "scene_0_0",
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false,
                false,
                true,
                false,
                false,
                false,
                ""));

        Path outsideDir = tempDir.resolve("exports");
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.validateAndBuildPlan(
                worldDir,
                outsideDir.toString(),
                "../escape",
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false,
                false,
                true,
                false,
                false,
                false,
                ""));
    }

    @Test
    void executeExportWritesGlbAndLeavesZeroArtifactsOnCancellationWithoutModifyingWorld() throws Exception {
        Path worldDir = createSyntheticWorld(tempDir.resolve("saves").resolve("export_world"), "minecraft:stone", 4);
        Map<Path, String> beforeDigests = snapshotFileDigests(worldDir);
        ChunkRectangle target = ChunkRectangle.target(0, 0, 0, 0);

        Path outDir = tempDir.resolve("exports");
        SceneExportDialog.ValidatedExportPlan plan = SceneExportDialog.validateAndBuildPlan(
                worldDir,
                outDir.toString(),
                SceneExportDialog.defaultBaseName("导出测试", target),
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                true,
                false,
                true,
                false,
                false,
                false,
                "");

        List<SceneExportProgress.Stage> stages = new ArrayList<>();
        SceneExportResult result = SceneExportDialog.executeExport(
                worldDir,
                WorldDimension.OVERWORLD_ID,
                target,
                null,
                "1.21.1",
                null,
                ModelRuleRegistry.defaults(),
                plan,
                CancellationSignal.NONE,
                (stage, completed, total, message) -> stages.add(stage));

        assertEquals(SceneExportFormat.GLB, result.format());
        assertTrue(Files.isRegularFile(result.primaryFile()));
        assertTrue(result.metadataFile().isPresent());
        assertTrue(Files.isRegularFile(result.metadataFile().orElseThrow()));
        assertTrue(result.vertexCount() > 0);
        assertTrue(result.faceCount() > 0);
        assertTrue(result.materialCount() >= 1);
        assertFalse(stages.isEmpty());
        assertEquals(beforeDigests, snapshotFileDigests(worldDir));

        // Cancel mid-export during chunk reading or mesh building and ensure zero leftover files or dirs.
        Path cancelOutDir = tempDir.resolve("cancelled_exports");
        SceneExportDialog.ValidatedExportPlan cancelPlan = SceneExportDialog.validateAndBuildPlan(
                worldDir,
                cancelOutDir.toString(),
                "cancelled_scene",
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                false,
                false,
                true,
                false,
                false,
                false,
                "");

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        assertThrows(CancellationException.class, () -> SceneExportDialog.executeExport(
                worldDir,
                WorldDimension.OVERWORLD_ID,
                target,
                null,
                "1.21.1",
                null,
                ModelRuleRegistry.defaults(),
                cancelPlan,
                cancelFlag::get,
                (stage, completed, total, message) -> {
                    if (stage == SceneExportProgress.Stage.BUILDING_MESH) {
                        cancelFlag.set(true);
                    }
                }));

        if (Files.exists(cancelOutDir)) {
            try (var stream = Files.walk(cancelOutDir)) {
                assertEquals(List.of(cancelOutDir), stream.toList(), "Cancelled export must leave zero files or subdirectories");
            }
        }
        assertEquals(beforeDigests, snapshotFileDigests(worldDir));
    }

    @Test
    void dialogContextMatchingDetectsResourceAndRuleChanges() {
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 1, 1);
        ChunkRectangle otherRect = ChunkRectangle.target(1, 1, 2, 2);
        Path jarA = tempDir.resolve("1.21.5.jar");
        Path jarB = tempDir.resolve("1.21.1.jar");
        Path instA = tempDir.resolve("instA");

        assertTrue(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, "rules-1",
                rect, jarA, instA, "rules-1"));
        assertFalse(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, "rules-1",
                otherRect, jarA, instA, "rules-1"));
        assertFalse(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, "rules-1",
                rect, jarB, instA, "rules-1"));
        assertFalse(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, "rules-1",
                rect, jarA, null, "rules-1"));
        assertFalse(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, "rules-1",
                rect, jarA, instA, "rules-2"));

        String defaultFingerprint = ModelRuleRegistry.defaults().fingerprint();
        String emptyFingerprint = new ModelRuleRegistry(List.of()).fingerprint();
        assertNotEquals(defaultFingerprint, emptyFingerprint);
        assertFalse(SceneExportDialog.matchesDialogContext(
                rect, jarA, instA, defaultFingerprint,
                rect, jarA, instA, emptyFingerprint));
    }

    private static Path createMultiLayerWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Multi Layer Dialog Test World")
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
        // Section Y=4 -> world Y=64..79; put bedrock at localY=0..2 (64..66), stone at 3..5 (67..69), oak_planks at 6..8 (70..72)
        for (int ly = 0; ly <= 8; ly++) {
            int paletteIdx = ly <= 2 ? 1 : (ly <= 5 ? 2 : 3);
            int idx = ly * 256 + 4 * 16 + 4;
            packed[idx / 16] |= (long) paletteIdx << ((idx % 16) * 4);
        }
        var section = CompoundBinaryTag.builder()
                .putInt("Y", 4)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", palette.build())
                        .putLongArray("data", packed)
                        .build())
                .build();
        var chunkRoot = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();
        var payloadOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(chunkRoot, payloadOut, BinaryTagIO.Compression.NONE);
        byte[] payload = payloadOut.toByteArray();
        ByteBuffer regionBytes = ByteBuffer.allocate(3 * 4096);
        regionBytes.putInt(0, (2 << 8) | 1);
        regionBytes.putInt(4096, 1);
        regionBytes.position(2 * 4096);
        regionBytes.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(worldDir.resolve("region").resolve("r.0.0.mca"), regionBytes.array());
        return worldDir;
    }

    private static Path createSyntheticWorld(Path worldDir, String blockName, int sectionY) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "Export Test World")
                .putInt("GameType", 1)
                .putInt("SpawnX", 8)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 8)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        var palette = ListBinaryTag.builder(BinaryTagTypes.COMPOUND)
                .add(CompoundBinaryTag.builder().putString("Name", blockName).build())
                .build();
        var section = CompoundBinaryTag.builder()
                .putInt("Y", sectionY)
                .put("block_states", CompoundBinaryTag.builder().put("palette", palette).build())
                .build();
        var chunkRoot = CompoundBinaryTag.builder()
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();
        var payloadOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(chunkRoot, payloadOut, BinaryTagIO.Compression.NONE);
        byte[] payload = payloadOut.toByteArray();
        ByteBuffer regionBytes = ByteBuffer.allocate(3 * 4096);
        regionBytes.putInt(0, (2 << 8) | 1);
        regionBytes.putInt(4096, 1);
        regionBytes.position(2 * 4096);
        regionBytes.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(worldDir.resolve("region").resolve("r.0.0.mca"), regionBytes.array());
        return worldDir;
    }

    private static Map<Path, String> snapshotFileDigests(Path directory) throws Exception {
        Map<Path, String> digests = new LinkedHashMap<>();
        try (var stream = Files.walk(directory)) {
            List<Path> files = stream.filter(Files::isRegularFile).sorted().toList();
            for (Path file : files) {
                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                sha256.update(Files.readAllBytes(file));
                digests.put(directory.relativize(file), HexFormat.of().formatHex(sha256.digest()));
            }
        }
        return digests;
    }
}
