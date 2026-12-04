package com.mcworldexplorer.sdk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Package-private writer for optional {@code *.export.json} sidecar metadata files ({@code schemaVersion = 1}).
 */
final class ExportMetadataWriter {
    static final int SCHEMA_VERSION = 1;
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    record WorldContext(String levelName, String dimensionId, String minecraftVersion) {
    }

    /**
     * Translation vector applied to absolute Minecraft world coordinates:
     * {@code exportedPosition = worldPosition + originOffset}.
     */
    record OriginOffset(double x, double y, double z) {
    }

    record InstancedStats(int prototypeCount, long instanceCount) {
    }

    private ExportMetadataWriter() {
    }

    static OriginOffset computeOriginOffset(VoxelSceneSnapshot scene, ExportOriginMode originMode) {
        return computeOriginOffset(ExportSceneSummary.fromSnapshot(scene), originMode);
    }

    static OriginOffset computeOriginOffset(ExportSceneSummary summary, ExportOriginMode originMode) {
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(originMode, "originMode");
        return switch (originMode) {
            case ANCHOR -> new OriginOffset(-summary.anchorWorldX(), 0.0, -summary.anchorWorldZ());
            case CENTERED -> {
                MeshBounds bounds = summary.bounds();
                yield new OriginOffset(
                        -(summary.anchorWorldX() + bounds.centerX()),
                        -bounds.minY(),
                        -(summary.anchorWorldZ() + bounds.centerZ()));
            }
            case WORLD -> new OriginOffset(0.0, 0.0, 0.0);
        };
    }

    static void write(
            Path stagedMetadataFile,
            Path outputDirectory,
            SceneExportFormat format,
            VoxelSceneSnapshot scene,
            SceneExportOptions options,
            OriginOffset originOffset,
            Path primaryFile,
            List<Path> auxiliaryFiles,
            int vertexCount,
            int faceCount,
            int materialCount,
            boolean textured,
            WorldContext worldContext) throws IOException {
        write(
                stagedMetadataFile,
                outputDirectory,
                format,
                ExportSceneSummary.fromSnapshot(scene),
                options,
                originOffset,
                primaryFile,
                auxiliaryFiles,
                vertexCount,
                faceCount,
                materialCount,
                textured,
                worldContext);
    }

    static void write(
            Path stagedMetadataFile,
            Path outputDirectory,
            SceneExportFormat format,
            ExportSceneSummary summary,
            SceneExportOptions options,
            OriginOffset originOffset,
            Path primaryFile,
            List<Path> auxiliaryFiles,
            int vertexCount,
            int faceCount,
            int materialCount,
            boolean textured,
            WorldContext worldContext) throws IOException {
        write(
                stagedMetadataFile,
                outputDirectory,
                format,
                summary,
                options,
                originOffset,
                primaryFile,
                auxiliaryFiles,
                vertexCount,
                faceCount,
                materialCount,
                textured,
                worldContext,
                null);
    }

    static void write(
            Path stagedMetadataFile,
            Path outputDirectory,
            SceneExportFormat format,
            ExportSceneSummary summary,
            SceneExportOptions options,
            OriginOffset originOffset,
            Path primaryFile,
            List<Path> auxiliaryFiles,
            int vertexCount,
            int faceCount,
            int materialCount,
            boolean textured,
            WorldContext worldContext,
            InstancedStats instancedStats) throws IOException {
        Objects.requireNonNull(stagedMetadataFile, "stagedMetadataFile");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(originOffset, "originOffset");
        Objects.requireNonNull(primaryFile, "primaryFile");
        Objects.requireNonNull(auxiliaryFiles, "auxiliaryFiles");

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", SCHEMA_VERSION);

        Map<String, Object> exporter = new LinkedHashMap<>();
        exporter.put("name", "MC-World-Explorer-SDK");
        exporter.put("version", WorldExplorerSdk.version());
        exporter.put("format", format.name());
        root.put("exporter", exporter);

        if (worldContext != null) {
            Map<String, Object> world = new LinkedHashMap<>();
            world.put("levelName", worldContext.levelName());
            world.put("dimensionId", worldContext.dimensionId());
            if (worldContext.minecraftVersion() != null && !worldContext.minecraftVersion().isBlank()) {
                world.put("minecraftVersion", worldContext.minecraftVersion());
            }
            root.put("world", world);
        }

        root.put("selection", buildSelection(summary));
        root.put("coordinateSystem", buildCoordinateSystem(summary, options.originMode(), originOffset));
        root.put("options", buildOptions(options));
        root.put("statistics", buildStatistics(summary, options, vertexCount, faceCount, materialCount, textured, instancedStats));
        root.put("files", buildFiles(outputDirectory, primaryFile, auxiliaryFiles));
        root.put("warningsSummary", summary.warningsSummary());

        try (BufferedWriter writer = Files.newBufferedWriter(stagedMetadataFile, StandardCharsets.UTF_8)) {
            GSON.toJson(root, writer);
            writer.write('\n');
        }
    }

    private static Map<String, Object> buildSelection(ExportSceneSummary summary) {
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("anchorWorldX", summary.anchorWorldX());
        selection.put("anchorWorldZ", summary.anchorWorldZ());
        selection.put("chunkCount", summary.chunkCount());
        if (summary.chunkCount() > 0) {
            selection.put("minChunkX", summary.minChunkX());
            selection.put("minChunkZ", summary.minChunkZ());
            selection.put("maxChunkX", summary.maxChunkX());
            selection.put("maxChunkZ", summary.maxChunkZ());
        }
        return selection;
    }

    private static Map<String, Object> buildCoordinateSystem(
            ExportSceneSummary summary,
            ExportOriginMode originMode,
            OriginOffset originOffset) {
        Map<String, Object> coord = new LinkedHashMap<>();
        coord.put("handedness", "RIGHT_HANDED");
        coord.put("upAxis", "Y");
        coord.put("unit", "1_BLOCK");
        coord.put("originMode", originMode.name());

        Map<String, Object> offset = new LinkedHashMap<>();
        offset.put("x", originOffset.x());
        offset.put("y", originOffset.y());
        offset.put("z", originOffset.z());
        coord.put("originOffset", offset);

        MeshBounds anchorBounds = summary.bounds();
        double shiftX = summary.anchorWorldX() + originOffset.x();
        double shiftY = originOffset.y();
        double shiftZ = summary.anchorWorldZ() + originOffset.z();
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("min", List.of(
                anchorBounds.minX() + shiftX,
                anchorBounds.minY() + shiftY,
                anchorBounds.minZ() + shiftZ));
        bounds.put("max", List.of(
                anchorBounds.maxX() + shiftX,
                anchorBounds.maxY() + shiftY,
                anchorBounds.maxZ() + shiftZ));
        coord.put("bounds", bounds);
        return coord;
    }

    private static Map<String, Object> buildOptions(SceneExportOptions options) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("originMode", options.originMode().name());
        map.put("granularity", options.granularity().name());
        map.put("textureMode", options.textureMode().name());
        map.put("capSelectionBoundaries", options.capSelectionBoundaries());
        map.put("solidLeaves", options.solidLeaves());
        map.put("excludedBlockIds", List.copyOf(options.excludedBlockIds()));
        return map;
    }

    private static Map<String, Object> buildStatistics(
            ExportSceneSummary summary,
            SceneExportOptions options,
            int vertexCount,
            int faceCount,
            int materialCount,
            boolean textured,
            InstancedStats instancedStats) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("blockCount", summary.blockCount());
        stats.put("vertexCount", vertexCount);
        stats.put("faceCount", faceCount);
        stats.put("materialCount", materialCount);
        stats.put("textured", textured);
        stats.put("warningCount", summary.totalWarningCount());
        if (options.granularity() == ExportGranularity.PER_BLOCK_INSTANCED && instancedStats != null) {
            stats.put("prototypeCount", instancedStats.prototypeCount());
            stats.put("instanceCount", instancedStats.instanceCount());
        }
        return stats;
    }

    private static Map<String, Object> buildFiles(
            Path outputDirectory,
            Path primaryFile,
            List<Path> auxiliaryFiles) {
        Path normalizedRoot = outputDirectory.toAbsolutePath().normalize();
        Map<String, Object> files = new LinkedHashMap<>();
        files.put("primary", toRelativePosixPath(normalizedRoot, primaryFile));
        List<String> auxNames = new ArrayList<>(auxiliaryFiles.size());
        for (Path aux : auxiliaryFiles) {
            auxNames.add(toRelativePosixPath(normalizedRoot, aux));
        }
        files.put("auxiliary", auxNames);
        return files;
    }

    private static String toRelativePosixPath(Path normalizedRoot, Path targetFile) {
        Path normalizedTarget = targetFile.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(normalizedRoot) || normalizedTarget.equals(normalizedRoot)) {
            throw new IllegalArgumentException(
                    "Metadata file path must reside inside outputDirectory: " + targetFile);
        }
        Path relative = normalizedRoot.relativize(normalizedTarget);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < relative.getNameCount(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(relative.getName(i));
        }
        return sb.toString();
    }
}
