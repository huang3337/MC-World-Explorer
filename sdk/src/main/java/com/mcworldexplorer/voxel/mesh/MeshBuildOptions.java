package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.ChunkRectangle;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable mesh-construction options controlling boundary capping, leaf solidification,
 * block filtering, and optional 3D block AABB ({@code [minX, maxX] × [minY, maxY] × [minZ, maxZ]}) clipping.
 */
public final class MeshBuildOptions {
    private static final Pattern CANONICAL_BLOCK_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final MeshBuildOptions DEFAULTS =
            new MeshBuildOptions(false, false, Set.of(), null, null, null, null, null, null);

    private final boolean capSelectionBoundaries;
    private final boolean solidLeaves;
    private final Set<String> excludedBlockIds;
    private final Long minX;
    private final Long maxX;
    private final Integer minY;
    private final Integer maxY;
    private final Long minZ;
    private final Long maxZ;

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds) {
        this(capSelectionBoundaries, solidLeaves, excludedBlockIds, null, null, null, null, null, null);
    }

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds,
            Integer minY,
            Integer maxY) {
        this(capSelectionBoundaries, solidLeaves, excludedBlockIds, null, null, minY, maxY, null, null);
    }

    public MeshBuildOptions(
            boolean capSelectionBoundaries,
            boolean solidLeaves,
            Collection<String> excludedBlockIds,
            Long minX,
            Long maxX,
            Integer minY,
            Integer maxY,
            Long minZ,
            Long maxZ) {
        Objects.requireNonNull(excludedBlockIds, "excludedBlockIds");
        if (minX != null && maxX != null && minX > maxX) {
            throw new IllegalArgumentException("minX (" + minX + ") must be <= maxX (" + maxX + ")");
        }
        if (minY != null && maxY != null && minY > maxY) {
            throw new IllegalArgumentException("minY (" + minY + ") must be <= maxY (" + maxY + ")");
        }
        if (minZ != null && maxZ != null && minZ > maxZ) {
            throw new IllegalArgumentException("minZ (" + minZ + ") must be <= maxZ (" + maxZ + ")");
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
        this.minX = minX;
        this.maxX = maxX;
        this.minY = minY;
        this.maxY = maxY;
        this.minZ = minZ;
        this.maxZ = maxZ;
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

    public OptionalLong minX() {
        return minX == null ? OptionalLong.empty() : OptionalLong.of(minX);
    }

    public OptionalLong maxX() {
        return maxX == null ? OptionalLong.empty() : OptionalLong.of(maxX);
    }

    public OptionalInt minY() {
        return minY == null ? OptionalInt.empty() : OptionalInt.of(minY);
    }

    public OptionalInt maxY() {
        return maxY == null ? OptionalInt.empty() : OptionalInt.of(maxY);
    }

    public OptionalLong minZ() {
        return minZ == null ? OptionalLong.empty() : OptionalLong.of(minZ);
    }

    public OptionalLong maxZ() {
        return maxZ == null ? OptionalLong.empty() : OptionalLong.of(maxZ);
    }

    public boolean includesX(long worldX) {
        return (minX == null || worldX >= minX) && (maxX == null || worldX <= maxX);
    }

    public boolean includesY(int y) {
        return (minY == null || y >= minY) && (maxY == null || y <= maxY);
    }

    public boolean includesZ(long worldZ) {
        return (minZ == null || worldZ >= minZ) && (maxZ == null || worldZ <= maxZ);
    }

    public boolean includesBlock(long worldX, int y, long worldZ) {
        return includesX(worldX) && includesY(y) && includesZ(worldZ);
    }

    public boolean intersectsChunk(int chunkX, int chunkZ) {
        long chunkMinX = (long) chunkX * 16L;
        long chunkMaxX = chunkMinX + 15L;
        if (minX != null && chunkMaxX < minX) {
            return false;
        }
        if (maxX != null && chunkMinX > maxX) {
            return false;
        }
        long chunkMinZ = (long) chunkZ * 16L;
        long chunkMaxZ = chunkMinZ + 15L;
        if (minZ != null && chunkMaxZ < minZ) {
            return false;
        }
        if (maxZ != null && chunkMinZ > maxZ) {
            return false;
        }
        return true;
    }

    public boolean intersectsChunkRange(ChunkRectangle chunks) {
        Objects.requireNonNull(chunks, "chunks");
        long rangeMinX = (long) chunks.minX() * 16L;
        long rangeMaxX = (long) chunks.maxX() * 16L + 15L;
        if (minX != null && rangeMaxX < minX) {
            return false;
        }
        if (maxX != null && rangeMinX > maxX) {
            return false;
        }
        long rangeMinZ = (long) chunks.minZ() * 16L;
        long rangeMaxZ = (long) chunks.maxZ() * 16L + 15L;
        if (minZ != null && rangeMaxZ < minZ) {
            return false;
        }
        if (maxZ != null && rangeMinZ > maxZ) {
            return false;
        }
        return true;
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

    public boolean intersectsSection(int chunkX, int sectionMinY, int sectionMaxY, int chunkZ) {
        return intersectsChunk(chunkX, chunkZ) && intersectsSection(sectionMinY, sectionMaxY);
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
                && Objects.equals(minX, that.minX)
                && Objects.equals(maxX, that.maxX)
                && Objects.equals(minY, that.minY)
                && Objects.equals(maxY, that.maxY)
                && Objects.equals(minZ, that.minZ)
                && Objects.equals(maxZ, that.maxZ);
    }

    @Override
    public int hashCode() {
        return Objects.hash(capSelectionBoundaries, solidLeaves, excludedBlockIds, minX, maxX, minY, maxY, minZ, maxZ);
    }

    @Override
    public String toString() {
        return "MeshBuildOptions["
                + "capSelectionBoundaries=" + capSelectionBoundaries
                + ", solidLeaves=" + solidLeaves
                + ", excludedBlockIds=" + excludedBlockIds
                + ", minX=" + minX
                + ", maxX=" + maxX
                + ", minY=" + minY
                + ", maxY=" + maxY
                + ", minZ=" + minZ
                + ", maxZ=" + maxZ
                + ']';
    }

    public static final class Builder {
        private boolean capSelectionBoundaries;
        private boolean solidLeaves;
        private final TreeSet<String> excludedBlockIds = new TreeSet<>();
        private Long minX;
        private Long maxX;
        private Integer minY;
        private Integer maxY;
        private Long minZ;
        private Long maxZ;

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

        public Builder minX(long minX) {
            this.minX = minX;
            return this;
        }

        public Builder maxX(long maxX) {
            this.maxX = maxX;
            return this;
        }

        public Builder xRange(long minX, long maxX) {
            if (minX > maxX) {
                throw new IllegalArgumentException("minX (" + minX + ") must be <= maxX (" + maxX + ")");
            }
            this.minX = minX;
            this.maxX = maxX;
            return this;
        }

        public Builder clearMinX() {
            this.minX = null;
            return this;
        }

        public Builder clearMaxX() {
            this.maxX = null;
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

        public Builder minZ(long minZ) {
            this.minZ = minZ;
            return this;
        }

        public Builder maxZ(long maxZ) {
            this.maxZ = maxZ;
            return this;
        }

        public Builder zRange(long minZ, long maxZ) {
            if (minZ > maxZ) {
                throw new IllegalArgumentException("minZ (" + minZ + ") must be <= maxZ (" + maxZ + ")");
            }
            this.minZ = minZ;
            this.maxZ = maxZ;
            return this;
        }

        public Builder clearMinZ() {
            this.minZ = null;
            return this;
        }

        public Builder clearMaxZ() {
            this.maxZ = null;
            return this;
        }

        public Builder blockBox(long minX, int minY, long minZ, long maxX, int maxY, long maxZ) {
            if (minX > maxX) {
                throw new IllegalArgumentException("minX (" + minX + ") must be <= maxX (" + maxX + ")");
            }
            if (minY > maxY) {
                throw new IllegalArgumentException("minY (" + minY + ") must be <= maxY (" + maxY + ")");
            }
            if (minZ > maxZ) {
                throw new IllegalArgumentException("minZ (" + minZ + ") must be <= maxZ (" + maxZ + ")");
            }
            this.minX = minX;
            this.maxX = maxX;
            this.minY = minY;
            this.maxY = maxY;
            this.minZ = minZ;
            this.maxZ = maxZ;
            return this;
        }

        public MeshBuildOptions build() {
            return new MeshBuildOptions(
                    capSelectionBoundaries,
                    solidLeaves,
                    excludedBlockIds,
                    minX,
                    maxX,
                    minY,
                    maxY,
                    minZ,
                    maxZ);
        }
    }
}
