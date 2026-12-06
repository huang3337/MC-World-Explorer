package com.mcworldexplorer.sdk;

import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.io.VoxelAreaLoadResult;
import com.mcworldexplorer.voxel.io.VoxelAreaLoader;
import com.mcworldexplorer.voxel.io.VoxelAreaRequest;
import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
import com.mcworldexplorer.voxel.resource.BlockTextureSet;
import com.mcworldexplorer.voxel.resource.InstanceResourceSource;
import com.mcworldexplorer.voxel.resource.TextureAtlas;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Package-private helper that opens optional client/instance archives, loads the target chunk
 * neighborhood, and resolves {@link BlockTextureSet} for glTF export pipelines.
 */
final class GltfWorldSource implements AutoCloseable {
    private final InstanceResourceSource archive;
    private final VoxelAreaLoadResult area;
    private final BlockTextureSet textures;
    private final long anchorWorldX;
    private final long anchorWorldZ;

    private GltfWorldSource(
            InstanceResourceSource archive,
            VoxelAreaLoadResult area,
            BlockTextureSet textures,
            long anchorWorldX,
            long anchorWorldZ) {
        this.archive = archive;
        this.area = area;
        this.textures = textures;
        this.anchorWorldX = anchorWorldX;
        this.anchorWorldZ = anchorWorldZ;
    }

    static GltfWorldSource open(
            Path worldDirectory,
            SceneBuildRequest request,
            WorldDimension targetDimension,
            SceneExportProgress progress) throws IOException {
        Objects.requireNonNull(worldDirectory, "worldDirectory");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(targetDimension, "targetDimension");
        Objects.requireNonNull(progress, "progress");

        CancellationSignal cancellation = request.cancellation();
        MeshBuildOptions meshOptions = request.meshBuildOptions();
        checkCancelled(cancellation);

        InstanceResourceSource archive = request.clientJar().isEmpty()
                ? null
                : InstanceResourceSource.open(
                        worldDirectory,
                        request.clientJar().orElseThrow(),
                        request.minecraftVersion().orElseThrow(),
                        request.instanceDirectory().orElse(null),
                        cancellation,
                        ignored -> {});
        boolean success = false;
        try {
            checkCancelled(cancellation);
            int totalLoadChunks = request.chunks().expanded(1).coordinates().size();
            progress.onProgress(SceneExportProgress.Stage.LOADING_CHUNKS, 0, totalLoadChunks, "正在读取区块");
            VoxelAreaLoadResult area = new VoxelAreaLoader().load(
                    new VoxelAreaRequest(worldDirectory, targetDimension.id(), request.chunks()),
                    cancellation,
                    (coordinate, status, completed, total) -> progress.onProgress(
                            SceneExportProgress.Stage.LOADING_CHUNKS,
                            completed,
                            total,
                            "正在读取区块 " + completed + "/" + total));
            checkCancelled(cancellation);

            BlockTextureSet textures = archive == null
                    ? null
                    : BlockTextureSet.load(
                            archive,
                            area,
                            cancellation,
                            request.modelRules(),
                            (message, completed, total) -> progress.onProgress(
                                    SceneExportProgress.Stage.PREPARING_TEXTURES,
                                    completed,
                                    total,
                                    total > 0 ? message + " " + completed + "/" + total : message),
                            meshOptions);
            checkCancelled(cancellation);

            long anchorWorldX = Math.multiplyExact((long) request.chunks().minX(), 16L);
            long anchorWorldZ = Math.multiplyExact((long) request.chunks().minZ(), 16L);
            GltfWorldSource source = new GltfWorldSource(archive, area, textures, anchorWorldX, anchorWorldZ);
            success = true;
            return source;
        } finally {
            if (!success && archive != null) {
                archive.close();
            }
        }
    }

    VoxelAreaLoadResult area() {
        return area;
    }

    BlockTextureSet textures() {
        return textures;
    }

    TextureAtlas sourceAtlas() {
        return textures == null ? null : textures.atlas();
    }

    long anchorWorldX() {
        return anchorWorldX;
    }

    long anchorWorldZ() {
        return anchorWorldZ;
    }

    void recordArchiveWarnings(ExportSceneSummary.Builder summaryBuilder) throws IOException {
        Objects.requireNonNull(summaryBuilder, "summaryBuilder");
        recordArchiveWarnings(code -> summaryBuilder.addWarning(code, 1L));
    }

    void recordArchiveWarnings(Consumer<MeshWarning.Code> consumer) throws IOException {
        Objects.requireNonNull(consumer, "consumer");
        if (archive == null) {
            return;
        }
        archive.validateAll();
        consumer.accept(MeshWarning.Code.RESOURCE_CONTEXT);
        for (int i = 0; i < archive.originSamples().size(); i++) {
            consumer.accept(MeshWarning.Code.RESOURCE_ORIGIN);
        }
        for (int i = 0; i < archive.warnings().size(); i++) {
            consumer.accept(MeshWarning.Code.RESOURCE_WARNING);
        }
    }

    @Override
    public void close() throws IOException {
        if (archive != null) {
            archive.close();
        }
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("glTF export cancelled");
        }
    }
}
