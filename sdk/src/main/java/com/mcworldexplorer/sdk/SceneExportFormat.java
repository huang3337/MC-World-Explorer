package com.mcworldexplorer.sdk;

import java.util.Objects;

/**
 * Supported 3D scene export formats in the headless SDK.
 */
public enum SceneExportFormat {
    /**
     * Standard Wavefront {@code .obj} geometry with {@code .mtl} materials and optional baked {@code _atlas.png}.
     */
    WAVEFRONT_OBJ("obj", "Wavefront OBJ (.obj + .mtl)");

    private final String primaryExtension;
    private final String displayName;

    SceneExportFormat(String primaryExtension, String displayName) {
        this.primaryExtension = Objects.requireNonNull(primaryExtension, "primaryExtension");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
    }

    /**
     * Returns the primary output file extension without leading dot (for example {@code "obj"}).
     */
    public String primaryExtension() {
        return primaryExtension;
    }

    /**
     * Returns a human-readable format label.
     */
    public String displayName() {
        return displayName;
    }
}
