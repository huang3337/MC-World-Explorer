package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Contract for exporting a built {@link VoxelSceneSnapshot} into a target 3D asset format.
 */
public interface SceneExporter {
    /**
     * Returns the built-in {@link SceneExporter} implementation for {@code format}.
     */
    static SceneExporter forFormat(SceneExportFormat format) {
        Objects.requireNonNull(format, "format");
        return switch (format) {
            case WAVEFRONT_OBJ -> WavefrontObjExporter.instance();
            case GLB -> GltfSceneExporter.glb();
            case GLTF -> GltfSceneExporter.gltf();
        };
    }

    /**
     * Returns the output format produced by this exporter.
     */
    SceneExportFormat format();

    /**
     * Validates that {@code options} are supported by this exporter before performing any I/O.
     *
     * @param options export configuration
     * @throws UnsupportedOperationException if an option is reserved or unsupported for this exporter
     */
    void validateOptions(SceneExportOptions options);

    /**
     * Exports {@code scene} into {@code outputDirectory} using the provided options and cancellation signal.
     *
     * @param scene           immutable 3D scene snapshot
     * @param outputDirectory destination directory (created if absent)
     * @param baseName        safe single-segment file stem without extension
     * @param options         export configuration
     * @param cancellation    cooperative cancellation signal
     * @return summary of exported files and geometry counts
     * @throws IOException if writing or staging output files fails
     */
    SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            CancellationSignal cancellation) throws IOException;

    /**
     * Exports {@code scene} into {@code outputDirectory} using the provided options, cancellation signal,
     * and progress callback.
     */
    default SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            CancellationSignal cancellation,
            SceneExportProgress progress) throws IOException {
        Objects.requireNonNull(progress, "progress");
        return exportScene(scene, outputDirectory, baseName, options, cancellation);
    }

    /**
     * Exports {@code scene} using {@link SceneExportOptions#defaults()} and no cancellation.
     */
    default SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName) throws IOException {
        return exportScene(scene, outputDirectory, baseName, SceneExportOptions.defaults(), CancellationSignal.NONE);
    }

    /**
     * Exports {@code scene} using the given options without cancellation.
     */
    default SceneExportResult exportScene(
            VoxelSceneSnapshot scene,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options) throws IOException {
        return exportScene(
                scene,
                outputDirectory,
                baseName,
                Objects.requireNonNull(options, "options"),
                CancellationSignal.NONE);
    }
}
