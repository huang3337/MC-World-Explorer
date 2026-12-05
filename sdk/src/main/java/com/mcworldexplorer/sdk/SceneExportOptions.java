package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable configuration options controlling 3D scene export layout, materials, and sidecar metadata.
 */
public final class SceneExportOptions {
    private static final Pattern CANONICAL_BLOCK_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final SceneExportOptions DEFAULTS = new Builder().build();

    private final ExportOriginMode originMode;
    private final ExportGranularity granularity;
    private final ExportTextureMode textureMode;
    private final boolean capSelectionBoundaries;
    private final boolean solidLeaves;
    private final Set<String> excludedBlockIds;
    private final Integer minY;
    private final Integer maxY;
    private final boolean writeMetadataSidecar;

    private SceneExportOptions(Builder builder) {
        this.originMode = Objects.requireNonNull(builder.originMode, "originMode");
        this.granularity = Objects.requireNonNull(builder.granularity, "granularity");
        this.textureMode = Objects.requireNonNull(builder.textureMode, "textureMode");
        if (builder.minY != null && builder.maxY != null && builder.minY > builder.maxY) {
            throw new IllegalArgumentException(
                    "minY (" + builder.minY + ") must be <= maxY (" + builder.maxY + ")");
        }
        this.capSelectionBoundaries = builder.capSelectionBoundaries;
        this.solidLeaves = builder.solidLeaves;
        this.excludedBlockIds = builder.excludedBlockIds.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(new TreeSet<>(builder.excludedBlockIds));
        this.minY = builder.minY;
        this.maxY = builder.maxY;
        this.writeMetadataSidecar = builder.writeMetadataSidecar;
    }

    /**
     * Returns default export options matching the 0.8.1 Wavefront OBJ export behavior.
     */
    public static SceneExportOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Creates a new mutable builder initialized with default values.
     */
    public static Builder builder() {
        return new Builder();
    }

    public ExportOriginMode originMode() {
        return originMode;
    }

    public ExportGranularity granularity() {
        return granularity;
    }

    public ExportTextureMode textureMode() {
        return textureMode;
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

    public MeshBuildOptions toMeshBuildOptions() {
        return new MeshBuildOptions(capSelectionBoundaries, solidLeaves, excludedBlockIds, minY, maxY);
    }

    public boolean writeMetadataSidecar() {
        return writeMetadataSidecar;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof SceneExportOptions that
                && originMode == that.originMode
                && granularity == that.granularity
                && textureMode == that.textureMode
                && capSelectionBoundaries == that.capSelectionBoundaries
                && solidLeaves == that.solidLeaves
                && writeMetadataSidecar == that.writeMetadataSidecar
                && excludedBlockIds.equals(that.excludedBlockIds)
                && Objects.equals(minY, that.minY)
                && Objects.equals(maxY, that.maxY);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                originMode,
                granularity,
                textureMode,
                capSelectionBoundaries,
                solidLeaves,
                excludedBlockIds,
                minY,
                maxY,
                writeMetadataSidecar);
    }

    @Override
    public String toString() {
        return "SceneExportOptions["
                + "originMode=" + originMode
                + ", granularity=" + granularity
                + ", textureMode=" + textureMode
                + ", capSelectionBoundaries=" + capSelectionBoundaries
                + ", solidLeaves=" + solidLeaves
                + ", excludedBlockIds=" + excludedBlockIds
                + ", minY=" + minY
                + ", maxY=" + maxY
                + ", writeMetadataSidecar=" + writeMetadataSidecar
                + ']';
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

    public static final class Builder {
        private ExportOriginMode originMode = ExportOriginMode.ANCHOR;
        private ExportGranularity granularity = ExportGranularity.MERGED_SURFACE;
        private ExportTextureMode textureMode = ExportTextureMode.BAKED_ATLAS;
        private boolean capSelectionBoundaries;
        private boolean solidLeaves;
        private final TreeSet<String> excludedBlockIds = new TreeSet<>();
        private Integer minY;
        private Integer maxY;
        private boolean writeMetadataSidecar;

        private Builder() {
        }

        public Builder originMode(ExportOriginMode originMode) {
            this.originMode = Objects.requireNonNull(originMode, "originMode");
            return this;
        }

        public Builder granularity(ExportGranularity granularity) {
            this.granularity = Objects.requireNonNull(granularity, "granularity");
            return this;
        }

        public Builder textureMode(ExportTextureMode textureMode) {
            this.textureMode = Objects.requireNonNull(textureMode, "textureMode");
            return this;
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

        public Builder writeMetadataSidecar(boolean writeMetadataSidecar) {
            this.writeMetadataSidecar = writeMetadataSidecar;
            return this;
        }

        public SceneExportOptions build() {
            return new SceneExportOptions(this);
        }
    }
}
