package com.mcworldexplorer.viewer;

import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;

import java.util.Objects;

public record ViewerWindowContent(
        String title,
        VoxelSceneSnapshot snapshot,
        ChunkRectangle target,
        ViewerPerformanceProfile profile,
        boolean preserveCameraOnReplace) {
    public ViewerWindowContent {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("viewer window title must not be blank");
        }
        title = title.trim();
        Objects.requireNonNull(snapshot, "snapshot");
        profile = profile == null ? ViewerPerformanceProfile.BASIC : profile;
    }

    public ViewerWindowContent(String title, VoxelSceneSnapshot snapshot) {
        this(title, snapshot, null, ViewerPerformanceProfile.BASIC, false);
    }
}
