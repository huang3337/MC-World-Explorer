package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Lightweight scene summary shared by in-memory snapshot exports and single-pass streaming exports
 * when emitting {@code *.export.json} sidecars and computing {@link ExportOriginMode} offsets.
 */
record ExportSceneSummary(
        long anchorWorldX,
        long anchorWorldZ,
        int chunkCount,
        int minChunkX,
        int minChunkZ,
        int maxChunkX,
        int maxChunkZ,
        MeshBounds bounds,
        long blockCount,
        Map<String, Long> warningsSummary,
        long totalWarningCount) {

    ExportSceneSummary {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(warningsSummary, "warningsSummary");
        if (chunkCount < 0 || blockCount < 0 || totalWarningCount < 0) {
            throw new IllegalArgumentException("summary counts must not be negative");
        }
        warningsSummary = Collections.unmodifiableMap(new TreeMap<>(warningsSummary));
    }

    static ExportSceneSummary fromSnapshot(VoxelSceneSnapshot scene) {
        Objects.requireNonNull(scene, "scene");
        List<ChunkMeshSnapshot> chunks = scene.chunks();
        int minChunkX = 0;
        int minChunkZ = 0;
        int maxChunkX = 0;
        int maxChunkZ = 0;
        if (!chunks.isEmpty()) {
            minChunkX = Integer.MAX_VALUE;
            minChunkZ = Integer.MAX_VALUE;
            maxChunkX = Integer.MIN_VALUE;
            maxChunkZ = Integer.MIN_VALUE;
            for (ChunkMeshSnapshot chunk : chunks) {
                ChunkCoordinate coord = chunk.coordinate();
                minChunkX = Math.min(minChunkX, coord.x());
                minChunkZ = Math.min(minChunkZ, coord.z());
                maxChunkX = Math.max(maxChunkX, coord.x());
                maxChunkZ = Math.max(maxChunkZ, coord.z());
            }
        }
        Map<String, Long> warningsSummary = new TreeMap<>();
        long warningTotal = 0L;
        for (MeshWarning warning : scene.warnings()) {
            long occ = warning.occurrences();
            warningsSummary.merge(warning.code().name(), occ, Long::sum);
            warningTotal += occ;
        }
        return new ExportSceneSummary(
                scene.anchorWorldX(),
                scene.anchorWorldZ(),
                chunks.size(),
                minChunkX,
                minChunkZ,
                maxChunkX,
                maxChunkZ,
                scene.bounds(),
                scene.blockCount(),
                warningsSummary,
                warningTotal);
    }

    static Builder builder(long anchorWorldX, long anchorWorldZ) {
        return new Builder(anchorWorldX, anchorWorldZ);
    }

    static final class Builder {
        private final long anchorWorldX;
        private final long anchorWorldZ;
        private int chunkCount;
        private int minChunkX = Integer.MAX_VALUE;
        private int minChunkZ = Integer.MAX_VALUE;
        private int maxChunkX = Integer.MIN_VALUE;
        private int maxChunkZ = Integer.MIN_VALUE;
        private double minX = Double.POSITIVE_INFINITY;
        private double minY = Double.POSITIVE_INFINITY;
        private double minZ = Double.POSITIVE_INFINITY;
        private double maxX = Double.NEGATIVE_INFINITY;
        private double maxY = Double.NEGATIVE_INFINITY;
        private double maxZ = Double.NEGATIVE_INFINITY;
        private long blockCount;
        private long totalVertexCount;
        private long totalIndexCount;
        private final Map<String, Long> warningsSummary = new TreeMap<>();
        private long totalWarningCount;

        private Builder(long anchorWorldX, long anchorWorldZ) {
            this.anchorWorldX = anchorWorldX;
            this.anchorWorldZ = anchorWorldZ;
        }

        void addChunk(ChunkMeshSnapshot chunk) {
            Objects.requireNonNull(chunk, "chunk");
            recordInstancedChunk(chunk.coordinate());

            if (chunk.vertexCount() > 0 && chunk.indexCount() > 0) {
                totalVertexCount += chunk.vertexCount();
                totalIndexCount += chunk.indexCount();
                double offsetX = chunk.worldOriginX() - anchorWorldX;
                double offsetZ = chunk.worldOriginZ() - anchorWorldZ;
                MeshBounds chunkBounds = chunk.bounds();
                includeAnchorBounds(
                        chunkBounds.minX() + offsetX,
                        chunkBounds.minY(),
                        chunkBounds.minZ() + offsetZ,
                        chunkBounds.maxX() + offsetX,
                        chunkBounds.maxY(),
                        chunkBounds.maxZ() + offsetZ);
            }

            blockCount += chunk.blockCount();
            for (MeshWarning warning : chunk.warnings()) {
                addWarning(warning.code(), warning.occurrences());
            }
        }

        void recordInstancedChunk(ChunkCoordinate coord) {
            Objects.requireNonNull(coord, "coord");
            chunkCount++;
            minChunkX = Math.min(minChunkX, coord.x());
            minChunkZ = Math.min(minChunkZ, coord.z());
            maxChunkX = Math.max(maxChunkX, coord.x());
            maxChunkZ = Math.max(maxChunkZ, coord.z());
        }

        void includeAnchorBounds(
                double bMinX,
                double bMinY,
                double bMinZ,
                double bMaxX,
                double bMaxY,
                double bMaxZ) {
            minX = Math.min(minX, bMinX);
            minY = Math.min(minY, bMinY);
            minZ = Math.min(minZ, bMinZ);
            maxX = Math.max(maxX, bMaxX);
            maxY = Math.max(maxY, bMaxY);
            maxZ = Math.max(maxZ, bMaxZ);
        }

        void setBlockCount(long count) {
            if (count < 0) {
                throw new IllegalArgumentException("blockCount must not be negative");
            }
            this.blockCount = count;
        }

        boolean hasRenderableGeometry() {
            return totalVertexCount > 0 && totalIndexCount > 0;
        }

        void addWarning(MeshWarning.Code code, long occurrences) {
            Objects.requireNonNull(code, "code");
            if (occurrences < 1) {
                throw new IllegalArgumentException("occurrences must be positive");
            }
            warningsSummary.merge(code.name(), occurrences, Long::sum);
            totalWarningCount += occurrences;
        }

        int chunkCount() {
            return chunkCount;
        }

        ExportSceneSummary build() {
            MeshBounds bounds = chunkCount == 0 || !Double.isFinite(minX)
                    ? new MeshBounds(0, 0, 0, 0, 0, 0)
                    : new MeshBounds(minX, minY, minZ, maxX, maxY, maxZ);
            return new ExportSceneSummary(
                    anchorWorldX,
                    anchorWorldZ,
                    chunkCount,
                    chunkCount == 0 ? 0 : minChunkX,
                    chunkCount == 0 ? 0 : minChunkZ,
                    chunkCount == 0 ? 0 : maxChunkX,
                    chunkCount == 0 ? 0 : maxChunkZ,
                    bounds,
                    blockCount,
                    warningsSummary,
                    totalWarningCount);
        }
    }
}
