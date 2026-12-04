package com.mcworldexplorer.sdk;

/**
 * Callback interface for receiving stage-by-stage progress notifications during 3D scene build and export.
 */
@FunctionalInterface
public interface SceneExportProgress {
    /**
     * No-op progress listener.
     */
    SceneExportProgress NONE = (stage, completed, total, message) -> {
    };

    /**
     * High-level pipeline stages reported during {@link McWorld#exportScene} and {@link SceneExporter#exportScene}.
     */
    enum Stage {
        LOADING_CHUNKS,
        PREPARING_TEXTURES,
        BUILDING_MESH,
        WRITING_EXPORT,
        COMMITTING
    }

    /**
     * Receives a progress update for the active stage.
     *
     * @param stage     current pipeline stage
     * @param completed completed work units within {@code stage} ({@code 0} when indeterminate)
     * @param total     total work units within {@code stage} ({@code 0} when indeterminate)
     * @param message   human-readable status text
     */
    void onProgress(Stage stage, int completed, int total, String message);
}
