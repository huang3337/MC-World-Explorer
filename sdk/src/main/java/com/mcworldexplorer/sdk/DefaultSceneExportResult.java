package com.mcworldexplorer.sdk;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Package-private {@link SceneExportResult} implementation carrying optional sidecar metadata path.
 */
record DefaultSceneExportResult(
        SceneExportFormat format,
        Path primaryFile,
        List<Path> auxiliaryFiles,
        Optional<Path> metadataFile,
        int vertexCount,
        int faceCount,
        int materialCount) implements SceneExportResult {
    DefaultSceneExportResult {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");
        auxiliaryFiles = List.copyOf(Objects.requireNonNull(auxiliaryFiles, "auxiliaryFiles"));
        Objects.requireNonNull(metadataFile, "metadataFile");
        if (vertexCount < 0 || faceCount < 0 || materialCount < 0) {
            throw new IllegalArgumentException("export counts must not be negative");
        }
    }
}
