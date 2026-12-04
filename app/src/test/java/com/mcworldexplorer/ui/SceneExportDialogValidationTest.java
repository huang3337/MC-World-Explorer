package com.mcworldexplorer.ui;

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
    void formatConstraintsClampObjGranularityAndTextureModeWhilePreservingGltfModes() {
        assertEquals(ExportGranularity.MERGED_SURFACE,
                SceneExportDialog.effectiveGranularity(SceneExportFormat.WAVEFRONT_OBJ, ExportGranularity.PER_BLOCK_INSTANCED));
        assertEquals(ExportTextureMode.BAKED_ATLAS,
                SceneExportDialog.effectiveTextureMode(SceneExportFormat.WAVEFRONT_OBJ, ExportTextureMode.SEPARATE_TEXTURES));

        assertEquals(ExportGranularity.PER_BLOCK_INSTANCED,
                SceneExportDialog.effectiveGranularity(SceneExportFormat.GLB, ExportGranularity.PER_BLOCK_INSTANCED));
        assertEquals(ExportTextureMode.SEPARATE_TEXTURES,
                SceneExportDialog.effectiveTextureMode(SceneExportFormat.GLTF, ExportTextureMode.SEPARATE_TEXTURES));

        SceneExportOptions objOptions = SceneExportDialog.buildValidatedOptions(
                SceneExportFormat.WAVEFRONT_OBJ,
                ExportGranularity.PER_BLOCK_INSTANCED,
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
