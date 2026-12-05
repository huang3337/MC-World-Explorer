package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.voxel.data.BlockState;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable mesh-construction options controlling boundary capping, leaf solidification,
 * block filtering, and optional vertical Y-range clipping.
 */
public final class MeshBuildOptions {
    private static final Pattern CANONICAL_BLOCK_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final MeshBuildOptions DEFAULTS = new MeshBuildOptions(false, false, Set.of(), null, null);

    private final boolean capSelectionBoundaries;
    private final boolean solidLeaves;
    private final Set<String> excludedBlockIds;
    private final Integer minY;
    private final Integer maxY;

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds) {
        this(capSelectionBoundaries, solidLeaves, excludedBlockIds, null, null);
    }

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds,
            Integer minY,
            Integer maxY) {
        Objects.requireNonNull(excludedBlockIds, "excludedBlockIds");
        if (minY != null && maxY != null && minY > maxY) {
            throw new IllegalArgumentException("minY (" + minY + ") must be <= maxY (" + maxY + ")");
        }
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
        this.minY = minY;
        this.maxY = maxY;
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

    public OptionalInt minY() {
        return minY == null ? OptionalInt.empty() : OptionalInt.of(minY);
    }

    public OptionalInt maxY() {
        return maxY == null ? OptionalInt.empty() : OptionalInt.of(maxY);
    }

    public boolean includesY(int y) {
        return (minY == null || y >= minY) && (maxY == null || y <= maxY);
    }

    public boolean intersectsSection(int sectionMinY, int sectionMaxY) {
        if (sectionMinY > sectionMaxY) {
            return false;
        }
        if (minY != null && sectionMaxY < minY) {
            return false;
        }
        if (maxY != null && sectionMinY > maxY) {
            return false;
        }
        return true;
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
                && excludedBlockIds.equals(that.excludedBlockIds)
                && Objects.equals(minY, that.minY)
                && Objects.equals(maxY, that.maxY);
    }

    @Override
    public int hashCode() {
        return Objects.hash(capSelectionBoundaries, solidLeaves, excludedBlockIds, minY, maxY);
    }

    @Override
    public String toString() {
        return "MeshBuildOptions["
                + "capSelectionBoundaries=" + capSelectionBoundaries
                + ", solidLeaves=" + solidLeaves
                + ", excludedBlockIds=" + excludedBlockIds
                + ", minY=" + minY
                + ", maxY=" + maxY
                + ']';
    }

    public static final class Builder {
        private boolean capSelectionBoundaries;
        private boolean solidLeaves;
        private final TreeSet<String> excludedBlockIds = new TreeSet<>();
        private Integer minY;
        private Integer maxY;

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

        public Builder minY(int minY) {
            this.minY = minY;
            return this;
        }

        public Builder maxY(int maxY) {
            this.maxY = maxY;
            return this;
        }

        public Builder yRange(int minY, int maxY) {
            if (minY > maxY) {
                throw new IllegalArgumentException("minY (" + minY + ") must be <= maxY (" + maxY + ")");
            }
            this.minY = minY;
            this.maxY = maxY;
            return this;
        }

        public Builder clearMinY() {
            this.minY = null;
            return this;
        }

        public Builder clearMaxY() {
            this.maxY = null;
            return this;
        }

        public MeshBuildOptions build() {
            return new MeshBuildOptions(capSelectionBoundaries, solidLeaves, excludedBlockIds, minY, maxY);
        }
    }
}
