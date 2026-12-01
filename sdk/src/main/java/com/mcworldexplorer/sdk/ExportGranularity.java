package com.mcworldexplorer.sdk;

/**
 * Mesh granularity mode for 3D scene exports.
 */
public enum ExportGranularity {
    /**
     * Merges neighbor-culled visible faces per chunk and render material for compact static rendering.
     */
    MERGED_SURFACE,

    /**
     * Emits addressable per-block state prototypes and block instances (reserved for 0.9.0 exporters).
     */
    PER_BLOCK_INSTANCED
}
