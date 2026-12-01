package com.mcworldexplorer.sdk;

/**
 * Texture packaging strategy for textured 3D scene exports.
 */
public enum ExportTextureMode {
    /**
     * Composites and bakes textures into a single deduplicated export atlas PNG.
     */
    BAKED_ATLAS,

    /**
     * Emits a directory of individual texture assets instead of a baked atlas (reserved for 0.9.0 exporters).
     */
    SEPARATE_TEXTURES
}
