package com.mcworldexplorer.sdk;

/**
 * Coordinate origin mode applied to exported 3D vertex positions.
 */
public enum ExportOriginMode {
    /**
     * Shifts horizontal X/Z relative to the scene's chunk anchor ({@code chunkOrigin - anchorWorld})
     * while preserving Minecraft Y elevation. Matches the default 0.8.1 export layout.
     */
    ANCHOR,

    /**
     * Centers X/Z on the scene bounding-box center and shifts the lowest geometry to {@code Y = 0}.
     */
    CENTERED,

    /**
     * Preserves absolute Minecraft world X/Y/Z block coordinates without re-anchoring.
     */
    WORLD
}
