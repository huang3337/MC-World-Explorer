package com.mcworldexplorer.sdk;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Common summary of files and geometry statistics produced by a {@link SceneExporter}.
 */
public interface SceneExportResult {
    /**
     * Returns the export format produced.
     */
    SceneExportFormat format();

    /**
     * Returns the primary exported scene file (for example {@code .obj}).
     */
    Path primaryFile();

    /**
     * Returns auxiliary output files written alongside the primary file (for example {@code .mtl} or texture atlases).
     */
    List<Path> auxiliaryFiles();

    /**
     * Returns the optional {@code .export.json} metadata sidecar file when enabled.
     */
    Optional<Path> metadataFile();

    /**
     * Returns the total number of exported vertices.
     */
    int vertexCount();

    /**
     * Returns the total number of exported triangular faces.
     */
    int faceCount();

    /**
     * Returns the number of exported material definitions.
     */
    int materialCount();
}
