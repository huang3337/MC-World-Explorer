package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Pure-Java Khronos glTF 2.0 ({@code .glb} / {@code .gltf}) scene exporter.
 *
 * <p>Supports {@link ExportGranularity#MERGED_SURFACE}, {@link ExportGranularity#PER_BLOCK_TYPE},
 * {@link ExportGranularity#PER_BLOCK_NODES}, and {@link ExportGranularity#PER_BLOCK_INSTANCED}
 * (via {@link McWorld#exportScene}), all {@link ExportOriginMode} values with double-precision
 * {@code node.translation} offsets, IEC 61966-2-1 sRGB-to-linear {@code COLOR_0} vertex biome tinting,
 * Porter-Duff {@code source-over} dual-layer overlay compositing, PBR/unlit material layers,
 * {@code EXT_mesh_gpu_instancing}, and both {@link ExportTextureMode} modes.</p>
 */
public final class GltfSceneExporter implements SceneExporter {
    /**
     * Maximum number of non-air block instances allowed in a single {@link ExportGranularity#PER_BLOCK_INSTANCED} export.
     */
    public static final int MAX_INSTANCED_BLOCKS = 250_000;

    /**
     * Maximum number of non-air block nodes allowed in a single {@link ExportGranularity#PER_BLOCK_NODES} export.
     */
    public static final int MAX_BLOCK_NODES = 100_000;

    private static final GltfSceneExporter GLB_INSTANCE = new GltfSceneExporter(SceneExportFormat.GLB);
    private static final GltfSceneExporter GLTF_INSTANCE = new GltfSceneExporter(SceneExportFormat.GLTF);

    private final SceneExportFormat format;

    private GltfSceneExporter(SceneExportFormat format) {
        this.format = Objects.requireNonNull(format, "format");
    }

    /**
     * Returns the shared self-contained binary glTF 2.0 ({@code .glb}) exporter.
     */
    public static GltfSceneExporter glb() {
        return GLB_INSTANCE;
    }

    /**
     * Returns the shared JSON glTF 2.0 ({@code .gltf} + {@code .bin} + textures) exporter.
     */
    public static GltfSceneExporter gltf() {
        return GLTF_INSTANCE;
    }

    /**
     * Returns the glTF 2.0 exporter matching {@code format} ({@link SceneExportFormat#GLB} or
     * {@link SceneExportFormat#GLTF}).
     *
     * @throws IllegalArgumentException if {@code format} is not a glTF format
     */
    public static GltfSceneExporter forFormat(SceneExportFormat format) {
        Objects.requireNonNull(format, "format");
        return switch (format) {
            case GLB -> GLB_INSTANCE;
            case GLTF -> GLTF_INSTANCE;
            default -> throw new IllegalArgumentException("Unsupported glTF export format: " + format);
        };
    }

    @Override
    public SceneExportFormat format() {
        return format;
    }

    @Override
    public void validateOptions(SceneExportOptions options) {
        Objects.requireNonNull(options, "options");
        ExportGranularity granularity = options.granularity();
        if (granularity != ExportGranularity.MERGED_SURFACE
                && granularity != ExportGranularity.PER_BLOCK_TYPE
                && granularity != ExportGranularity.PER_BLOCK_NODES
                && granularity != ExportGranularity.PER_BLOCK_INSTANCED) {
            throw new UnsupportedOperationException(
                    "ExportGranularity." + granularity
                            + " is not yet supported by GltfSceneExporter");
        }
    }

    @Override
    public SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            CancellationSignal cancellation) throws IOException {
        return exportScene(scene, outputDirectory, baseName, options, cancellation, SceneExportProgress.NONE);
    }

    @Override
    public SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            CancellationSignal cancellation,
            SceneExportProgress progress) throws IOException {
        return exportWithContext(scene, outputDirectory, baseName, options, cancellation, progress, null);
    }

    SceneExportResult exportWithContext(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            CancellationSignal cancellation,
            SceneExportProgress progress,
            ExportMetadataWriter.WorldContext worldContext) throws IOException {
        Objects.requireNonNull(scene, "scene");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(progress, "progress");
        validateOptions(options);
        if (options.granularity() != ExportGranularity.MERGED_SURFACE) {
            throw new UnsupportedOperationException(
                    "ExportGranularity." + options.granularity()
                            + " requires raw chunk block states; call McWorld.exportScene(...) instead of exporting a prebuilt VoxelSceneSnapshot");
        }
        if (options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR) {
            throw new UnsupportedOperationException(
                    "ExportMaterialProfile.ENHANCED_PBR requires raw chunk block states and face emission metadata; call McWorld.exportScene(...) instead of exporting a prebuilt VoxelSceneSnapshot");
        }
        verifyBuildOptions(scene, options);

        try (GltfExportSession session = openSession(
                outputDirectory,
                baseName,
                options,
                scene.anchorWorldX(),
                scene.anchorWorldZ(),
                scene.atlas().orElse(null),
                cancellation)) {
            for (ChunkMeshSnapshot chunk : scene.chunks()) {
                session.appendChunk(chunk, cancellation);
            }
            session.setSnapshotWarnings(scene);
            return session.finish(worldContext, cancellation, progress);
        }
    }

    GltfExportSession openStreamingSession(
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            long anchorWorldX,
            long anchorWorldZ,
            com.mcworldexplorer.voxel.resource.TextureAtlas sourceAtlas,
            CancellationSignal cancellation) throws IOException {
        validateOptions(options);
        return openSession(outputDirectory, baseName, options, anchorWorldX, anchorWorldZ, sourceAtlas, cancellation);
    }

    private GltfExportSession openSession(
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            long anchorWorldX,
            long anchorWorldZ,
            com.mcworldexplorer.voxel.resource.TextureAtlas sourceAtlas,
            CancellationSignal cancellation) throws IOException {
        return GltfExportSession.open(
                format,
                outputDirectory,
                baseName,
                options,
                anchorWorldX,
                anchorWorldZ,
                sourceAtlas,
                cancellation);
    }

    private static void verifyBuildOptions(VoxelSceneSnapshot scene, SceneExportOptions options) {
        MeshBuildOptions requestedMeshOptions = options.toMeshBuildOptions();
        if (!scene.buildOptions().equals(requestedMeshOptions)) {
            throw new IllegalArgumentException(
                    "Scene snapshot MeshBuildOptions " + scene.buildOptions()
                            + " do not match SceneExportOptions " + requestedMeshOptions
                            + "; build the scene with matching MeshBuildOptions or call McWorld.exportScene(...)");
        }
    }
}
