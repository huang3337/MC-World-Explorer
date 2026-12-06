package com.mcworldexplorer.ui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.preview.PreviewExporter;
import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.sdk.ExportGranularity;
import com.mcworldexplorer.sdk.ExportMaterialProfile;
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
import java.nio.ByteOrder;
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
    void formatHeaderTextIncludesBothChunkAndBlockCoordinateRanges() {
        String header = SceneExportDialog.formatHeaderText(
                "山隅闲庭",
                "主世界",
                ChunkRectangle.target(-5, -9, -3, -7));
        assertTrue(header.contains("3 × 3 区块"));
        assertTrue(header.contains("区块 X -5..-3, Z -9..-7"));
        assertTrue(header.contains("方块 X -80..-33, Z -144..-97"));

        String extreme = SceneExportDialog.formatHeaderText(
                "FarWorld",
                "主世界",
                ChunkRectangle.target(-1_875_000, -1_875_000, -1_875_000, -1_875_000));
        assertTrue(extreme.contains("方块 X -30000000..-29999985, Z -30000000..-29999985"));
    }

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

        assertTrue(SceneExportDialog.describeFullBlockWarning(SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE).isEmpty());
        assertTrue(SceneExportDialog.describeFullBlockWarning(SceneExportFormat.GLB, ExportGranularity.PER_BLOCK_TYPE).isEmpty());
        assertTrue(SceneExportDialog.describeFullBlockWarning(SceneExportFormat.WAVEFRONT_OBJ, ExportGranularity.PER_BLOCK_NODES).isEmpty());
        assertTrue(SceneExportDialog.describeFullBlockWarning(SceneExportFormat.WAVEFRONT_OBJ, ExportGranularity.PER_BLOCK_INSTANCED).isEmpty());
        String nodesWarn = SceneExportDialog.describeFullBlockWarning(SceneExportFormat.GLB, ExportGranularity.PER_BLOCK_NODES);
        assertTrue(nodesWarn.contains("100,000") && nodesWarn.contains("AABB") && nodesWarn.contains("最低 Y"));
        String instWarn = SceneExportDialog.describeFullBlockWarning(SceneExportFormat.GLTF, ExportGranularity.PER_BLOCK_INSTANCED);
        assertTrue(instWarn.contains("250,000") && instWarn.contains("AABB") && instWarn.contains("最低 Y"));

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

    @Test
    void validatesBlockAabbRangeParsingLongCoordsAndChunkIntersection() throws Exception {
        // When limitBlockBox is false, invalid X/Y/Z text is ignored and all bounds remain empty.
        SceneExportOptions disabled = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                ExportMaterialProfile.STANDARD,
                "3.0",
                true, false, true, false, false, false, "",
                false, "bad_x", "999999999999999999999", "bad_y", "99999999999", "bad_z", "");
        assertTrue(disabled.minX().isEmpty());
        assertTrue(disabled.maxX().isEmpty());
        assertTrue(disabled.minY().isEmpty());
        assertTrue(disabled.maxY().isEmpty());
        assertTrue(disabled.minZ().isEmpty());
        assertTrue(disabled.maxZ().isEmpty());

        // Double-sided large long X/Z coordinates and Y bounds
        SceneExportOptions fullBox = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB,
                ExportGranularity.PER_BLOCK_TYPE,
                ExportOriginMode.ANCHOR,
                ExportTextureMode.BAKED_ATLAS,
                ExportMaterialProfile.STANDARD,
                null,
                true, false, true, false, false, false, "",
                true, " -10000000 ", " 10000000 ", " -64 ", " 320 ", " -20000000 ", " 20000000 ");
        assertEquals(-10_000_000L, fullBox.minX().orElseThrow());
        assertEquals(10_000_000L, fullBox.maxX().orElseThrow());
        assertEquals(-64, fullBox.minY().orElseThrow());
        assertEquals(320, fullBox.maxY().orElseThrow());
        assertEquals(-20_000_000L, fullBox.minZ().orElseThrow());
        assertEquals(20_000_000L, fullBox.maxZ().orElseThrow());

        // Single-sided X/Z bounds
        SceneExportOptions singleSided = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLTF,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                ExportMaterialProfile.STANDARD,
                null,
                false, false, true, false, false, false, "",
                true, "5", "  ", "", "", "", "42");
        assertEquals(5L, singleSided.minX().orElseThrow());
        assertTrue(singleSided.maxX().isEmpty());
        assertTrue(singleSided.minY().isEmpty());
        assertTrue(singleSided.maxY().isEmpty());
        assertTrue(singleSided.minZ().isEmpty());
        assertEquals(42L, singleSided.maxZ().orElseThrow());

        // Reject all-empty, non-integer, overflow, and min > max on any axis
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, " ", "", "", " ", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "bad_x", "", "", "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "", "99999999999999999999", "", "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "", "", "3000000000", "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "10", "9", "", "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "", "", "80", "79", "", ""));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, null,
                false, false, true, false, false, false, "",
                true, "", "", "", "", "100", "99"));

        // Reject block AABB disjoint from selected ChunkRectangle [0..1, 0..1] -> [0..31, 0..31]
        Path worldDir = Files.createDirectories(tempDir.resolve("saves").resolve("aabb_world"));
        Path outDir = tempDir.resolve("aabb_out");
        ChunkRectangle area = ChunkRectangle.target(0, 0, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.validateAndBuildPlan(
                worldDir, area, outDir.toString(), "disjoint_x",
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, "3.0",
                true, false, true, false, false, false, "",
                true, "32", "40", "64", "70", "0", "10"));
        assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.validateAndBuildPlan(
                worldDir, area, outDir.toString(), "disjoint_z",
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, "3.0",
                true, false, true, false, false, false, "",
                true, "0", "10", "64", "70", "-16", "-1"));

        SceneExportDialog.ValidatedExportPlan intersecting = SceneExportDialog.validateAndBuildPlan(
                worldDir, area, outDir.toString(), "overlap",
                SceneExportFormat.GLB, ExportGranularity.MERGED_SURFACE, ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS, ExportMaterialProfile.STANDARD, "3.0",
                true, false, true, false, false, false, "",
                true, "15", "16", "64", "70", "15", "16");
        assertEquals(15L, intersecting.options().minX().orElseThrow());
        assertEquals(16L, intersecting.options().maxX().orElseThrow());
        assertEquals(15L, intersecting.options().minZ().orElseThrow());
        assertEquals(16L, intersecting.options().maxZ().orElseThrow());
    }

    @Test
    void validatesMaterialProfileEmissiveStrengthAndObjDowngrade() {
        assertEquals(ExportMaterialProfile.STANDARD,
                SceneExportDialog.effectiveMaterialProfile(SceneExportFormat.WAVEFRONT_OBJ, ExportMaterialProfile.ENHANCED_PBR));
        assertEquals(ExportMaterialProfile.ENHANCED_PBR,
                SceneExportDialog.effectiveMaterialProfile(SceneExportFormat.GLB, ExportMaterialProfile.ENHANCED_PBR));
        assertEquals(ExportMaterialProfile.STANDARD,
                SceneExportDialog.effectiveMaterialProfile(SceneExportFormat.GLTF, null));

        String nodesHint = SceneExportDialog.describeGranularityHint(SceneExportFormat.GLB, ExportGranularity.PER_BLOCK_NODES);
        assertTrue(nodesHint.contains("AABB"));
        assertTrue(nodesHint.contains("100,000"));

        for (String valid : List.of("0", "3.0", "100.0")) {
            SceneExportOptions opts = SceneExportDialog.buildValidatedOptions(
                    SceneExportFormat.GLB,
                    ExportGranularity.PER_BLOCK_TYPE,
                    ExportOriginMode.CENTERED,
                    ExportTextureMode.BAKED_ATLAS,
                    ExportMaterialProfile.ENHANCED_PBR,
                    valid,
                    false, false, true, false, false, false, "",
                    false, null, null, null, null, null, null);
            assertEquals(ExportMaterialProfile.ENHANCED_PBR, opts.materialProfile());
            assertEquals(Double.parseDouble(valid), opts.emissiveStrength(), 1e-9);
        }

        for (String invalid : List.of("", " ", "-0.1", "100.1", "NaN", "Infinity", "abc")) {
            assertThrows(IllegalArgumentException.class, () -> SceneExportDialog.buildValidatedOptions(
                    SceneExportFormat.GLB,
                    ExportGranularity.MERGED_SURFACE,
                    ExportOriginMode.CENTERED,
                    ExportTextureMode.BAKED_ATLAS,
                    ExportMaterialProfile.ENHANCED_PBR,
                    invalid,
                    false, false, true, false, false, false, "",
                    false, null, null, null, null, null, null));
        }

        // WAVEFRONT_OBJ forces STANDARD and ignores invalid emissiveStrength text
        SceneExportOptions objDowngraded = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.WAVEFRONT_OBJ,
                ExportGranularity.PER_BLOCK_NODES,
                ExportOriginMode.CENTERED,
                ExportTextureMode.SEPARATE_TEXTURES,
                ExportMaterialProfile.ENHANCED_PBR,
                "not_a_number",
                false, false, true, false, false, false, "",
                false, null, null, null, null, null, null);
        assertEquals(ExportMaterialProfile.STANDARD, objDowngraded.materialProfile());
        assertEquals(SceneExportOptions.DEFAULT_EMISSIVE_STRENGTH, objDowngraded.emissiveStrength(), 1e-9);
    }

    @Test
    void executeExportSupportsLocalBlockAabbAndEnhancedPbrWithoutModifyingWorld() throws Exception {
        Path worldDir = createAabbPbrWorld(tempDir.resolve("saves").resolve("aabb_pbr_world"));
        Map<Path, String> beforeDigests = snapshotFileDigests(worldDir);
        ChunkRectangle target = ChunkRectangle.target(0, 0, 0, 0);

        Path outDir = tempDir.resolve("exports_aabb_pbr");
        SceneExportDialog.ValidatedExportPlan plan = SceneExportDialog.validateAndBuildPlan(
                worldDir,
                target,
                outDir.toString(),
                "local_pbr_box",
                SceneExportFormat.GLB,
                ExportGranularity.MERGED_SURFACE,
                ExportOriginMode.CENTERED,
                ExportTextureMode.BAKED_ATLAS,
                ExportMaterialProfile.ENHANCED_PBR,
                "4.0",
                true,
                false,
                true,
                false,
                false,
                false,
                "",
                true,
                "3",
                "5",
                "64",
                "65",
                "3",
                "5");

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
                SceneExportProgress.NONE);
        assertTrue(Files.isRegularFile(result.primaryFile()));

        JsonObject meta = JsonParser.parseString(
                Files.readString(result.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject optsJson = meta.getAsJsonObject("options");
        assertEquals(3L, optsJson.get("minX").getAsLong());
        assertEquals(5L, optsJson.get("maxX").getAsLong());
        assertEquals(64, optsJson.get("minY").getAsInt());
        assertEquals(65, optsJson.get("maxY").getAsInt());
        assertEquals(3L, optsJson.get("minZ").getAsLong());
        assertEquals(5L, optsJson.get("maxZ").getAsLong());
        assertEquals("ENHANCED_PBR", optsJson.get("materialProfile").getAsString());
        assertEquals(4.0, optsJson.get("emissiveStrength").getAsDouble(), 1e-9);
        assertTrue(meta.getAsJsonObject("statistics").get("emissiveMaterialCount").getAsInt() >= 1);

        byte[] glbBytes = Files.readAllBytes(result.primaryFile());
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(12);
        int jsonLen = buf.getInt();
        assertEquals(0x4E4F534A, buf.getInt());
        byte[] jsonBytes = new byte[jsonLen];
        buf.get(jsonBytes);
        JsonObject gltf = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();

        assertFalse(gltf.has("extensionsRequired"));
        boolean hasEmissiveStrengthExt = false;
        for (JsonElement el : gltf.getAsJsonArray("extensionsUsed")) {
            if ("KHR_materials_emissive_strength".equals(el.getAsString())) {
                hasEmissiveStrengthExt = true;
            }
        }
        assertTrue(hasEmissiveStrengthExt);

        boolean sawEmissiveMaterial = false;
        for (JsonElement matEl : gltf.getAsJsonArray("materials")) {
            JsonObject mat = matEl.getAsJsonObject();
            if (mat.has("emissiveFactor")) {
                sawEmissiveMaterial = true;
                assertEquals(4.0,
                        mat.getAsJsonObject("extensions")
                                .getAsJsonObject("KHR_materials_emissive_strength")
                                .get("emissiveStrength")
                                .getAsDouble(),
                        1e-9);
            }
        }
        assertTrue(sawEmissiveMaterial);
        assertEquals(beforeDigests, snapshotFileDigests(worldDir));
    }

    private static Path createAabbPbrWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.1")
                .putInt("Id", 3955)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", "AABB PBR Test World")
                .putInt("GameType", 1)
                .putInt("SpawnX", 4)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 4)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        List<String> paletteNames = List.of("minecraft:air", "minecraft:stone", "minecraft:iron_block", "minecraft:glowstone");
        var palette = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        for (String name : paletteNames) {
            palette.add(CompoundBinaryTag.builder().putString("Name", name).build());
        }
        long[] packed = new long[256];
        // Center box X=3..5, Y=64..65, Z=3..5 plus exterior distractor blocks at X=12,Z=12
        setPackedBlock(packed, 3, 0, 3, 1);
        setPackedBlock(packed, 4, 0, 4, 2);
        setPackedBlock(packed, 4, 1, 4, 3);
        setPackedBlock(packed, 5, 0, 5, 1);
        setPackedBlock(packed, 12, 0, 12, 3);
        setPackedBlock(packed, 12, 4, 12, 2);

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

    private static void setPackedBlock(long[] packed, int lx, int ly, int lz, int paletteIdx) {
        int idx = ly * 256 + lz * 16 + lx;
        int slot = idx / 16;
        int shift = (idx % 16) * 4;
        packed[slot] = (packed[slot] & ~(0xFL << shift)) | ((long) paletteIdx << shift);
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
