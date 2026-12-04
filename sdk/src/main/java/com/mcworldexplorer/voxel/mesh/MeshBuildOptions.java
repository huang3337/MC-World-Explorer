package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.voxel.data.BlockState;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable mesh-construction options controlling boundary capping, leaf solidification, and block filtering.
 */
public final class MeshBuildOptions {
    private static final Pattern CANONICAL_BLOCK_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final MeshBuildOptions DEFAULTS = new MeshBuildOptions(false, false, Set.of());

    private final boolean capSelectionBoundaries;
    private final boolean solidLeaves;
    private final Set<String> excludedBlockIds;

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds) {
        Objects.requireNonNull(excludedBlockIds, "excludedBlockIds");
        this.capSelectionBoundaries = capSelectionBoundaries;
        this.solidLeaves = solidLeaves;
        if (excludedBlockIds.isEmpty()) {
            this.excludedBlockIds = Set.of();
        } else {
            TreeSet<String> validated = new TreeSet<>();
            for (String blockId : excludedBlockIds) {
                validated.add(validateBlockId(blockId));
            }
            this.excludedBlockIds = Collections.unmodifiableSet(validated);
        }
    }

    /**
     * Returns default options matching the standard 3D preview behavior (all options disabled).
     */
    public static MeshBuildOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Creates a new mutable builder initialized with default values.
     */
    public static Builder builder() {
        return new Builder();
    }

    public boolean capSelectionBoundaries() {
        return capSelectionBoundaries;
    }

    public boolean solidLeaves() {
        return solidLeaves;
    }

    public Set<String> excludedBlockIds() {
        return excludedBlockIds;
    }

    public boolean isExcluded(String blockName) {
        return blockName != null && !excludedBlockIds.isEmpty() && excludedBlockIds.contains(blockName);
    }

    public boolean isExcluded(BlockState state) {
        return state != null && isExcluded(state.name());
    }

    /**
     * Returns {@code true} if {@code blockName} represents vanilla or standard modded leaves.
     */
    public static boolean isLeafBlock(String blockName) {
        if (blockName == null || blockName.isEmpty()) {
            return false;
        }
        if ("minecraft:leaves".equals(blockName) || "minecraft:leaves2".equals(blockName)) {
            return true;
        }
        int colon = blockName.indexOf(':');
        if (colon < 0 || colon + 1 >= blockName.length()) {
            return false;
        }
        String path = blockName.substring(colon + 1);
        return path.endsWith("_leaves");
    }

    private static String validateBlockId(String blockId) {
        Objects.requireNonNull(blockId, "excludedBlockId");
        String trimmed = blockId.trim();
        if (trimmed.isEmpty() || !CANONICAL_BLOCK_ID.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Invalid canonical block ID '" + blockId + "': expected <namespace>:<path>");
        }
        return trimmed;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof MeshBuildOptions that
                && capSelectionBoundaries == that.capSelectionBoundaries
                && solidLeaves == that.solidLeaves
                && excludedBlockIds.equals(that.excludedBlockIds);
    }

    @Override
    public int hashCode() {
        return Objects.hash(capSelectionBoundaries, solidLeaves, excludedBlockIds);
    }

    @Override
    public String toString() {
        return "MeshBuildOptions["
                + "capSelectionBoundaries=" + capSelectionBoundaries
                + ", solidLeaves=" + solidLeaves
                + ", excludedBlockIds=" + excludedBlockIds
                + ']';
    }

    public static final class Builder {
        private boolean capSelectionBoundaries;
        private boolean solidLeaves;
        private final TreeSet<String> excludedBlockIds = new TreeSet<>();

        private Builder() {
        }

        public Builder capSelectionBoundaries(boolean capSelectionBoundaries) {
            this.capSelectionBoundaries = capSelectionBoundaries;
            return this;
        }

        public Builder solidLeaves(boolean solidLeaves) {
            this.solidLeaves = solidLeaves;
            return this;
        }

        public Builder excludeBlockId(String blockId) {
            this.excludedBlockIds.add(validateBlockId(blockId));
            return this;
        }

        public Builder excludedBlockIds(Collection<String> blockIds) {
            Objects.requireNonNull(blockIds, "excludedBlockIds");
            TreeSet<String> validated = new TreeSet<>();
            for (String blockId : blockIds) {
                validated.add(validateBlockId(blockId));
            }
            this.excludedBlockIds.clear();
            this.excludedBlockIds.addAll(validated);
            return this;
        }

        public MeshBuildOptions build() {
            return new MeshBuildOptions(capSelectionBoundaries, solidLeaves, excludedBlockIds);
        }
    }
}
