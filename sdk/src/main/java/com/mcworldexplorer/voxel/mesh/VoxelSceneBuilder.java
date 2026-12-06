package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.voxel.resource.BlockTextureSet;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.io.ChunkDecodeException;
import com.mcworldexplorer.voxel.io.ChunkLoadResult;
import com.mcworldexplorer.voxel.io.ChunkLoadStatus;
import com.mcworldexplorer.voxel.io.VoxelAreaLoadResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class VoxelSceneBuilder {
    private record DiagnosticWarningKey(MeshWarning.Code code,com.mcworldexplorer.voxel.resource.BlockResourceDiagnostic diagnostic) { }
    private final BlockTextureSet textures;
    private final MeshBuildOptions buildOptions;

    public VoxelSceneBuilder() {
        this(null, MeshBuildOptions.defaults());
    }

    public VoxelSceneBuilder(BlockTextureSet textures) {
        this(textures, MeshBuildOptions.defaults());
    }

    public VoxelSceneBuilder(BlockTextureSet textures, MeshBuildOptions buildOptions) {
        this.textures = textures;
        this.buildOptions = Objects.requireNonNull(buildOptions, "buildOptions");
    }

    public VoxelSceneResult build(VoxelAreaLoadResult area, CancellationSignal cancellation) {
        return build(area, cancellation, VoxelSceneBuildMonitor.NONE);
    }

    public VoxelSceneResult build(
            VoxelAreaLoadResult area,
            CancellationSignal cancellation,
            VoxelSceneBuildMonitor monitor) {
        if (area == null || cancellation == null || monitor == null) {
            throw new IllegalArgumentException("area, cancellation and monitor must not be null");
        }
        long start = System.nanoTime();
        Map<ChunkCoordinate, ChunkLoadStatus> statuses = new LinkedHashMap<>();
        List<ChunkMeshSnapshot> meshes = new ArrayList<>();
        boolean cancelled = false;
        ChunkMesher mesher = new ChunkMesher(textures, buildOptions);

        List<ChunkCoordinate> coordinates = area.target().coordinates();
        int completed = 0;
        for (ChunkCoordinate coordinate : coordinates) {
            ChunkLoadResult load = area.result(coordinate);
            if (load.status() != ChunkLoadStatus.SUCCESS) {
                statuses.put(coordinate, load.status());
                monitor.onChunkCompleted(
                        coordinate, load.status(), ++completed, coordinates.size());
                continue;
            }
            if (!buildOptions.intersectsChunk(coordinate.x(), coordinate.z())) {
                statuses.put(coordinate, load.status());
                monitor.onChunkCompleted(
                        coordinate, load.status(), ++completed, coordinates.size());
                continue;
            }
            if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
                statuses.put(coordinate, ChunkLoadStatus.CANCELLED);
                cancelled = true;
                monitor.onChunkCompleted(
                        coordinate, ChunkLoadStatus.CANCELLED, ++completed, coordinates.size());
                continue;
            }
            try {
                meshes.add(mesher.build(area, coordinate, cancellation));
                statuses.put(coordinate, ChunkLoadStatus.SUCCESS);
            } catch (java.util.concurrent.CancellationException e) {
                statuses.put(coordinate, ChunkLoadStatus.CANCELLED);
                cancelled = true;
            } catch (ChunkDecodeException e) {
                statuses.put(coordinate, ChunkLoadStatus.CORRUPT);
            }
            monitor.onChunkCompleted(
                    coordinate, statuses.get(coordinate), ++completed, coordinates.size());
        }

        VoxelSceneSnapshot snapshot = meshes.isEmpty() ? null : snapshot(area, meshes);
        return new VoxelSceneResult(snapshot, statuses, System.nanoTime() - start, cancelled);
    }

    private VoxelSceneSnapshot snapshot(
            VoxelAreaLoadResult area,
            List<ChunkMeshSnapshot> meshes) {
        long anchorX = Math.multiplyExact((long) area.target().minX(), 16L);
        long anchorZ = Math.multiplyExact((long) area.target().minZ(), 16L);
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        Map<Object, MeshWarning> warnings = new LinkedHashMap<>();
        int totalBlockCount = 0;
        int totalFaceCount = 0;
        int totalVertexCount = 0;
        int totalIndexCount = 0;
        for (ChunkMeshSnapshot mesh : meshes) {
            totalBlockCount += mesh.blockCount();
            totalFaceCount += mesh.faceCount();
            if (mesh.vertexCount() > 0 && mesh.indexCount() > 0) {
                totalVertexCount += mesh.vertexCount();
                totalIndexCount += mesh.indexCount();
                double offsetX = mesh.worldOriginX() - anchorX;
                double offsetZ = mesh.worldOriginZ() - anchorZ;
                minX = Math.min(minX, mesh.bounds().minX() + offsetX);
                minY = Math.min(minY, mesh.bounds().minY());
                minZ = Math.min(minZ, mesh.bounds().minZ() + offsetZ);
                maxX = Math.max(maxX, mesh.bounds().maxX() + offsetX);
                maxY = Math.max(maxY, mesh.bounds().maxY());
                maxZ = Math.max(maxZ, mesh.bounds().maxZ() + offsetZ);
            }
            for (MeshWarning warning : mesh.warnings()) {
                Object warningKey = warning.diagnostic().isPresent()?new DiagnosticWarningKey(warning.code(),warning.diagnostic().orElseThrow()):(warning.code() == MeshWarning.Code.FALLBACK_BLOCK || warning.code() == MeshWarning.Code.TEXTURE_FALLBACK || warning.code() == MeshWarning.Code.MODEL_APPROXIMATION)
                        ? warning.code() + ":" + warning.detail()
                        : warning.code() + ":" + warning.coordinate() + ":" + warning.detail();
                MeshWarning existing = warnings.get(warningKey);
                if (existing == null) {
                    warnings.put(warningKey, warning);
                } else {
                    warnings.put(warningKey, new MeshWarning(
                            existing.code(),
                            existing.coordinate(),
                            existing.detail(),
                            Math.addExact(existing.occurrences(), warning.occurrences()),existing.diagnostic()));
                }
            }
        }
        if (totalVertexCount == 0 || totalIndexCount == 0 || !Double.isFinite(minX)) {
            return null;
        }
        MeshBounds bounds = new MeshBounds(minX, minY, minZ, maxX, maxY, maxZ);
        return new VoxelSceneSnapshot(
                anchorX,
                anchorZ,
                meshes,
                bounds,
                totalBlockCount,
                totalFaceCount,
                totalVertexCount,
                totalIndexCount,
                List.copyOf(warnings.values()),
                java.util.Optional.ofNullable(textures).map(BlockTextureSet::atlas),
                java.util.Set.of(),
                buildOptions);
    }
}
