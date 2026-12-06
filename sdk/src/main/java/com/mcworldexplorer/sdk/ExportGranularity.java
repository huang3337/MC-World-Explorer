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
     * Groups neighbor-culled visible surfaces by canonical block ID ({@code <namespace>:<path>})
     * into per-type merged mesh nodes.
     */
    PER_BLOCK_TYPE,

    /**
     * Emits each non-air block as an individual glTF node sharing deduplicated full-block prototype
     * meshes under per-block-type parent groups.
     */
    PER_BLOCK_NODES,

    /**
     * Emits addressable per-block state prototypes and block instances via {@code EXT_mesh_gpu_instancing}.
     */
    PER_BLOCK_INSTANCED
}
