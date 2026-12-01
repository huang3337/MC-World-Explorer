package com.mcworldexplorer.sdk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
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
import java.util.TreeMap;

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

    private ExportMetadataWriter() {
    }

    static OriginOffset computeOriginOffset(VoxelSceneSnapshot scene, ExportOriginMode originMode) {
        Objects.requireNonNull(scene, "scene");
        Objects.requireNonNull(originMode, "originMode");
        return switch (originMode) {
            case ANCHOR -> new OriginOffset(-scene.anchorWorldX(), 0.0, -scene.anchorWorldZ());
            case CENTERED -> {
                MeshBounds bounds = scene.bounds();
                yield new OriginOffset(
                        -(scene.anchorWorldX() + bounds.centerX()),
                        -bounds.minY(),
                        -(scene.anchorWorldZ() + bounds.centerZ()));
            }
            case WORLD -> new OriginOffset(0.0, 0.0, 0.0);
        };
    }

    static void write(
            Path stagedMetadataFile,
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
        Objects.requireNonNull(stagedMetadataFile, "stagedMetadataFile");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(scene, "scene");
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

        root.put("selection", buildSelection(scene));
        root.put("coordinateSystem", buildCoordinateSystem(scene, options.originMode(), originOffset));
        root.put("options", buildOptions(options));
        root.put("statistics", buildStatistics(scene, vertexCount, faceCount, materialCount, textured));
        root.put("files", buildFiles(primaryFile, auxiliaryFiles));
        root.put("warningsSummary", buildWarningsSummary(scene.warnings()));

        try (BufferedWriter writer = Files.newBufferedWriter(stagedMetadataFile, StandardCharsets.UTF_8)) {
            GSON.toJson(root, writer);
            writer.write('\n');
        }
    }

    private static Map<String, Object> buildSelection(VoxelSceneSnapshot scene) {
        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("anchorWorldX", scene.anchorWorldX());
        selection.put("anchorWorldZ", scene.anchorWorldZ());
        List<ChunkMeshSnapshot> chunks = scene.chunks();
        selection.put("chunkCount", chunks.size());
        if (!chunks.isEmpty()) {
            int minChunkX = Integer.MAX_VALUE;
            int minChunkZ = Integer.MAX_VALUE;
            int maxChunkX = Integer.MIN_VALUE;
            int maxChunkZ = Integer.MIN_VALUE;
            for (ChunkMeshSnapshot chunk : chunks) {
                ChunkCoordinate coord = chunk.coordinate();
                minChunkX = Math.min(minChunkX, coord.x());
                minChunkZ = Math.min(minChunkZ, coord.z());
                maxChunkX = Math.max(maxChunkX, coord.x());
                maxChunkZ = Math.max(maxChunkZ, coord.z());
            }
            selection.put("minChunkX", minChunkX);
            selection.put("minChunkZ", minChunkZ);
            selection.put("maxChunkX", maxChunkX);
            selection.put("maxChunkZ", maxChunkZ);
        }
        return selection;
    }

    private static Map<String, Object> buildCoordinateSystem(
            VoxelSceneSnapshot scene,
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

        MeshBounds anchorBounds = scene.bounds();
        double shiftX = scene.anchorWorldX() + originOffset.x();
        double shiftY = originOffset.y();
        double shiftZ = scene.anchorWorldZ() + originOffset.z();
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
            VoxelSceneSnapshot scene,
            int vertexCount,
            int faceCount,
            int materialCount,
            boolean textured) {
        long warningTotal = 0L;
        for (MeshWarning warning : scene.warnings()) {
            warningTotal += warning.occurrences();
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("blockCount", scene.blockCount());
        stats.put("vertexCount", vertexCount);
        stats.put("faceCount", faceCount);
        stats.put("materialCount", materialCount);
        stats.put("textured", textured);
        stats.put("warningCount", warningTotal);
        return stats;
    }

    private static Map<String, Object> buildFiles(Path primaryFile, List<Path> auxiliaryFiles) {
        Map<String, Object> files = new LinkedHashMap<>();
        files.put("primary", primaryFile.getFileName().toString());
        List<String> auxNames = new ArrayList<>(auxiliaryFiles.size());
        for (Path aux : auxiliaryFiles) {
            auxNames.add(aux.getFileName().toString());
        }
        files.put("auxiliary", auxNames);
        return files;
    }

    private static Map<String, Long> buildWarningsSummary(List<MeshWarning> warnings) {
        Map<String, Long> summary = new TreeMap<>();
        for (MeshWarning warning : warnings) {
            summary.merge(warning.code().name(), (long) warning.occurrences(), Long::sum);
        }
        return summary;
    }
}
