package com.mcworldexplorer.viewer;

import com.mcworldexplorer.voxel.data.ChunkRectangle;

/**
 * Callback interface for requesting or cancelling a 3D viewport relocation.
 */
@FunctionalInterface
public interface ViewerRelocateListener {
    ViewerRelocateListener NONE = nextTarget -> {
    };

    void onRelocateRequested(ChunkRectangle nextTarget);

    default void onCancelRelocate() {
    }
}
