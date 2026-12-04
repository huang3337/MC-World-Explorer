package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.io.CancellationSignal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExportStagingTest {

    @TempDir
    Path tempDir;

    @Test
    void commitsMultiLevelRelativeSubdirectoriesAtomically() throws Exception {
        Path outputDir = tempDir.resolve("export_out");
        try (ExportStaging staging = ExportStaging.open(outputDir)) {
            Path rootTarget = staging.resolveTarget("scene.gltf");
            Path nestedTarget = staging.resolveRelativePath("textures/minecraft/block/stone.png");

            assertEquals(outputDir.resolve("textures").resolve("minecraft").resolve("block").resolve("stone.png"),
                    nestedTarget);

            Path stagedRoot = staging.stage(rootTarget, "scene_gltf");
            Path stagedNested = staging.stage(nestedTarget, "tex_stone");
            Files.writeString(stagedRoot, "{\"asset\":{\"version\":\"2.0\"}}", StandardCharsets.UTF_8);
            Files.write(stagedNested, new byte[]{1, 2, 3, 4});

            assertFalse(Files.exists(rootTarget));
            assertFalse(Files.exists(nestedTarget));

            staging.commitAll(CancellationSignal.NONE);

            assertTrue(Files.isRegularFile(rootTarget));
            assertTrue(Files.isRegularFile(nestedTarget));
            assertArrayEquals(new byte[]{1, 2, 3, 4}, Files.readAllBytes(nestedTarget));
            assertFalse(Files.exists(stagedRoot));
            assertFalse(Files.exists(stagedNested));
        }
    }

    @Test
    void rejectsTraversalAndIllegalRelativePaths() throws Exception {
        Path outputDir = tempDir.resolve("validation_out");
        try (ExportStaging staging = ExportStaging.open(outputDir)) {
            for (String invalid : List.of(
                    "",
                    "   ",
                    "/textures/stone.png",
                    "textures/stone.png/",
                    "textures\\stone.png",
                    "textures/../stone.png",
                    "textures/./stone.png",
                    "..",
                    ".",
                    "textures//stone.png",
                    "textures/bad name.png")) {
                assertThrows(IllegalArgumentException.class,
                        () -> staging.resolveRelativePath(invalid),
                        () -> "Expected rejection for relative path: " + invalid);
            }
            assertThrows(IllegalArgumentException.class,
                    () -> staging.stage(tempDir.resolve("outside.bin"), "outside"));
        }
    }

    @Test
    void rollsBackTempFilesAndNewlyCreatedEmptySubdirectoriesWithoutDeletingExistingOnes() throws Exception {
        Path outputDir = tempDir.resolve("rollback_out");
        Path preExistingDir = outputDir.resolve("textures");
        Files.createDirectories(preExistingDir);
        Path preExistingFile = preExistingDir.resolve("keep.txt");
        Files.writeString(preExistingFile, "keep", StandardCharsets.UTF_8);

        Path nestedTarget;
        Path brandNewTarget;
        try (ExportStaging staging = ExportStaging.open(outputDir)) {
            nestedTarget = staging.resolveRelativePath("textures/minecraft/block/stone.png");
            brandNewTarget = staging.resolveRelativePath("fresh/sub/data.bin");

            Path stagedNested = staging.stage(nestedTarget, "tex_stone");
            Path stagedBrandNew = staging.stage(brandNewTarget, "data_bin");
            Files.writeString(stagedNested, "temp", StandardCharsets.UTF_8);
            Files.writeString(stagedBrandNew, "temp", StandardCharsets.UTF_8);
            assertTrue(Files.isDirectory(outputDir.resolve("fresh").resolve("sub")));
        }

        // Pre-existing directory and file remain intact.
        assertTrue(Files.isDirectory(preExistingDir));
        assertEquals("keep", Files.readString(preExistingFile, StandardCharsets.UTF_8));
        // Newly created directories and temp files are removed cleanly.
        assertFalse(Files.exists(outputDir.resolve("textures").resolve("minecraft")));
        assertFalse(Files.exists(outputDir.resolve("fresh")));
        assertFalse(Files.exists(nestedTarget));
        assertFalse(Files.exists(brandNewTarget));
    }

    @Test
    void rejectsSymbolicLinkParentWhenSupportedByFilesystem() throws Exception {
        Path outputDir = tempDir.resolve("symlink_out");
        Path externalDir = tempDir.resolve("external");
        Files.createDirectories(outputDir);
        Files.createDirectories(externalDir);

        Path symlink = outputDir.resolve("textures");
        try {
            Files.createSymbolicLink(symlink, externalDir);
        } catch (Exception unsupported) {
            // Unprivileged Windows environments cannot create symlinks; skip gracefully.
            return;
        }

        try (ExportStaging staging = ExportStaging.open(outputDir)) {
            assertThrows(IllegalArgumentException.class,
                    () -> staging.resolveRelativePath("textures/minecraft/stone.png"));
        }
    }

    @Test
    void truncatesStageTempPrefixTo32CharsAndCleansScratchFilesOnCommitOrRollback() throws Exception {
        Path outputDir = tempDir.resolve("prefix_and_scratch");
        String longTag = "abcdefghijklmnopqrstuvwxyz0123456789_ABCDEFGHIJKLMNOPQRSTUVWXYZ_0123456789";
        assertTrue(longTag.length() > 32);

        Path scratchAfterCommit;
        try (ExportStaging staging = ExportStaging.open(outputDir)) {
            Path target = staging.resolveRelativePath("textures/minecraft/block/very_deep_texture.png");
            Path staged = staging.stage(target, longTag);
            String tempName = staged.getFileName().toString();
            assertTrue(tempName.startsWith("." + longTag.substring(0, 32) + "_"),
                    "Temp filename prefix must be truncated to 32 chars: " + tempName);
            assertFalse(tempName.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
                    "Overflow portion beyond 32 chars must not appear in temp prefix: " + tempName);

            scratchAfterCommit = staging.createScratchFile(longTag);
            assertTrue(Files.isRegularFile(scratchAfterCommit));
            String scratchName = scratchAfterCommit.getFileName().toString();
            assertTrue(scratchName.startsWith("." + longTag.substring(0, 32) + "_"));

            Files.write(staged, new byte[]{42});
            staging.commitAll(CancellationSignal.NONE);
            assertTrue(Files.isRegularFile(target));
        }

        // Scratch file is never committed and always cleaned up on close.
        assertFalse(Files.exists(scratchAfterCommit));
    }
}
