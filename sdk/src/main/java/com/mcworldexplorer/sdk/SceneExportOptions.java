package com.mcworldexplorer.sdk;

import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable configuration options controlling 3D scene export layout, materials,
 * optional 3D block AABB clipping, and sidecar metadata.
 */
public final class SceneExportOptions {
    /** 默认静态自发光强度倍率（适用于 {@link ExportMaterialProfile#ENHANCED_PBR}）。 */
    public static final double DEFAULT_EMISSIVE_STRENGTH = 3.0;
    /** 支持配置的最大静态自发光强度倍率。 */
    public static final double MAX_EMISSIVE_STRENGTH = 100.0;

    private static final Pattern CANONICAL_BLOCK_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final SceneExportOptions DEFAULTS = new Builder().build();

    private final ExportOriginMode originMode;
    private final ExportGranularity granularity;
    private final ExportTextureMode textureMode;
    private final ExportMaterialProfile materialProfile;
    private final double emissiveStrength;
    private final boolean capSelectionBoundaries;
    private final boolean solidLeaves;
    private final Set<String> excludedBlockIds;
    private final Long minX;
    private final Long maxX;
    private final Integer minY;
    private final Integer maxY;
    private final Long minZ;
    private final Long maxZ;
    private final boolean writeMetadataSidecar;

    private SceneExportOptions(Builder builder) {
        this.originMode = Objects.requireNonNull(builder.originMode, "originMode");
        this.granularity = Objects.requireNonNull(builder.granularity, "granularity");
        this.textureMode = Objects.requireNonNull(builder.textureMode, "textureMode");
        this.materialProfile = Objects.requireNonNull(builder.materialProfile, "materialProfile");
        this.emissiveStrength = validateEmissiveStrength(builder.emissiveStrength);
        if (builder.minX != null && builder.maxX != null && builder.minX > builder.maxX) {
            throw new IllegalArgumentException(
                    "minX (" + builder.minX + ") must be <= maxX (" + builder.maxX + ")");
        }
        if (builder.minY != null && builder.maxY != null && builder.minY > builder.maxY) {
            throw new IllegalArgumentException(
                    "minY (" + builder.minY + ") must be <= maxY (" + builder.maxY + ")");
        }
        if (builder.minZ != null && builder.maxZ != null && builder.minZ > builder.maxZ) {
            throw new IllegalArgumentException(
                    "minZ (" + builder.minZ + ") must be <= maxZ (" + builder.maxZ + ")");
        }
        this.capSelectionBoundaries = builder.capSelectionBoundaries;
        this.solidLeaves = builder.solidLeaves;
        this.excludedBlockIds = builder.excludedBlockIds.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(new TreeSet<>(builder.excludedBlockIds));
        this.minX = builder.minX;
        this.maxX = builder.maxX;
        this.minY = builder.minY;
        this.maxY = builder.maxY;
        this.minZ = builder.minZ;
        this.maxZ = builder.maxZ;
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

    public ExportMaterialProfile materialProfile() {
        return materialProfile;
    }

    public double emissiveStrength() {
        return emissiveStrength;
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

    public MeshBuildOptions toMeshBuildOptions() {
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

    public boolean writeMetadataSidecar() {
        return writeMetadataSidecar;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof SceneExportOptions that
                && originMode == that.originMode
                && granularity == that.granularity
                && textureMode == that.textureMode
                && materialProfile == that.materialProfile
                && Double.compare(emissiveStrength, that.emissiveStrength) == 0
                && capSelectionBoundaries == that.capSelectionBoundaries
                && solidLeaves == that.solidLeaves
                && writeMetadataSidecar == that.writeMetadataSidecar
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
        return Objects.hash(
                originMode,
                granularity,
                textureMode,
                materialProfile,
                emissiveStrength,
                capSelectionBoundaries,
                solidLeaves,
                excludedBlockIds,
                minX,
                maxX,
                minY,
                maxY,
                minZ,
                maxZ,
                writeMetadataSidecar);
    }

    @Override
    public String toString() {
        return "SceneExportOptions["
                + "originMode=" + originMode
                + ", granularity=" + granularity
                + ", textureMode=" + textureMode
                + ", materialProfile=" + materialProfile
                + ", emissiveStrength=" + emissiveStrength
                + ", capSelectionBoundaries=" + capSelectionBoundaries
                + ", solidLeaves=" + solidLeaves
                + ", excludedBlockIds=" + excludedBlockIds
                + ", minX=" + minX
                + ", maxX=" + maxX
                + ", minY=" + minY
                + ", maxY=" + maxY
                + ", minZ=" + minZ
                + ", maxZ=" + maxZ
                + ", writeMetadataSidecar=" + writeMetadataSidecar
                + ']';
    }

    private static double validateEmissiveStrength(double emissiveStrength) {
        if (!Double.isFinite(emissiveStrength) || emissiveStrength < 0.0 || emissiveStrength > MAX_EMISSIVE_STRENGTH) {
            throw new IllegalArgumentException(
                    "emissiveStrength (" + emissiveStrength + ") must be finite and within [0.0, "
                            + MAX_EMISSIVE_STRENGTH + "]");
        }
        return emissiveStrength == 0.0 ? 0.0 : emissiveStrength;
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
        private ExportMaterialProfile materialProfile = ExportMaterialProfile.STANDARD;
        private double emissiveStrength = DEFAULT_EMISSIVE_STRENGTH;
        private boolean capSelectionBoundaries;
        private boolean solidLeaves;
        private final TreeSet<String> excludedBlockIds = new TreeSet<>();
        private Long minX;
        private Long maxX;
        private Integer minY;
        private Integer maxY;
        private Long minZ;
        private Long maxZ;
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

        public Builder materialProfile(ExportMaterialProfile materialProfile) {
            this.materialProfile = Objects.requireNonNull(materialProfile, "materialProfile");
            return this;
        }

        public Builder emissiveStrength(double emissiveStrength) {
            this.emissiveStrength = validateEmissiveStrength(emissiveStrength);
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

        public Builder writeMetadataSidecar(boolean writeMetadataSidecar) {
            this.writeMetadataSidecar = writeMetadataSidecar;
            return this;
        }

        public SceneExportOptions build() {
            return new SceneExportOptions(this);
        }
    }
}
