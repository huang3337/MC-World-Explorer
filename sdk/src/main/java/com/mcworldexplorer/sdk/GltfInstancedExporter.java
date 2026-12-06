package com.mcworldexplorer.sdk;

import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.voxel.data.BlockEntityData;
import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.data.ChunkSection;
import com.mcworldexplorer.voxel.data.SavedFluid;
import com.mcworldexplorer.voxel.data.VoxelChunk;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.io.ChunkDecodeException;
import com.mcworldexplorer.voxel.io.ChunkLoadResult;
import com.mcworldexplorer.voxel.io.ChunkLoadStatus;
import com.mcworldexplorer.voxel.io.VoxelAreaLoadResult;
import com.mcworldexplorer.voxel.mesh.BlockClassifier;
import com.mcworldexplorer.voxel.mesh.BlockMaterialClassifier;
import com.mcworldexplorer.voxel.mesh.BlockNeighborhood;
import com.mcworldexplorer.voxel.mesh.BlockRenderClass;
import com.mcworldexplorer.voxel.mesh.FluidGeometry;
import com.mcworldexplorer.voxel.mesh.MeshBatch;
import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
import com.mcworldexplorer.voxel.mesh.RenderLayer;
import com.mcworldexplorer.voxel.resource.BlockResourceDiagnostic;
import com.mcworldexplorer.voxel.resource.BlockTextureSet;
import com.mcworldexplorer.voxel.resource.ModelOcclusion;
import com.mcworldexplorer.voxel.resource.TextureAtlas;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Package-private glTF 2.0 ({@code .glb} / {@code .gltf}) collector and exporter for
 * {@link ExportGranularity#PER_BLOCK_INSTANCED} and {@link ExportGranularity#PER_BLOCK_NODES}.
 */
final class GltfInstancedExporter {
    private static final int[] FACE_INDICES = {0, 1, 2, 0, 2, 3};
    private static final float FLUID_QUANTIZE_SCALE = 1024.0f;
    private static final Pattern UNSAFE_NODE_CHARS = Pattern.compile("[^A-Za-z0-9._-]");

    private GltfInstancedExporter() {
    }

    static SceneExportResult export(
            Path worldDirectory,
            SceneBuildRequest request,
            WorldDimension targetDimension,
            Path outputDirectory,
            String baseName,
            GltfSceneExporter exporter,
            SceneExportOptions options,
            SceneExportProgress progress,
            ExportMetadataWriter.WorldContext worldContext) throws IOException {
        int defaultLimit = options.granularity() == ExportGranularity.PER_BLOCK_NODES
                ? GltfSceneExporter.MAX_BLOCK_NODES
                : GltfSceneExporter.MAX_INSTANCED_BLOCKS;
        return export(
                worldDirectory,
                request,
                targetDimension,
                outputDirectory,
                baseName,
                exporter,
                options,
                progress,
                worldContext,
                defaultLimit);
    }

    static SceneExportResult export(
            Path worldDirectory,
            SceneBuildRequest request,
            WorldDimension targetDimension,
            Path outputDirectory,
            String baseName,
            GltfSceneExporter exporter,
            SceneExportOptions options,
            SceneExportProgress progress,
            ExportMetadataWriter.WorldContext worldContext,
            int maxBlockLimit) throws IOException {
        Objects.requireNonNull(worldDirectory, "worldDirectory");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(targetDimension, "targetDimension");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(exporter, "exporter");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(progress, "progress");

        ExportGranularity granularity = options.granularity();
        if (granularity != ExportGranularity.PER_BLOCK_INSTANCED
                && granularity != ExportGranularity.PER_BLOCK_NODES) {
            throw new IllegalArgumentException("Unsupported prototype export granularity: " + granularity);
        }
        if (maxBlockLimit < 1) {
            throw new IllegalArgumentException("maxBlockLimit must be positive");
        }

        CancellationSignal cancellation = request.cancellation();
        MeshBuildOptions meshOptions = request.meshBuildOptions();
        checkCancelled(cancellation);

        try (GltfWorldSource worldSource = GltfWorldSource.open(worldDirectory, request, targetDimension, progress)) {
            VoxelAreaLoadResult area = worldSource.area();
            BlockTextureSet textures = worldSource.textures();
            long anchorWorldX = worldSource.anchorWorldX();
            long anchorWorldZ = worldSource.anchorWorldZ();

            ExportSceneSummary.Builder summaryBuilder = ExportSceneSummary.builder(anchorWorldX, anchorWorldZ);
            Map<PrototypeKey, PrototypeEntry> prototypes = new LinkedHashMap<>();

            CollectionState collector = new CollectionState(
                    area,
                    textures,
                    meshOptions,
                    options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR,
                    summaryBuilder,
                    prototypes,
                    granularity,
                    maxBlockLimit,
                    cancellation);

            String collectLabel = granularity == ExportGranularity.PER_BLOCK_NODES
                    ? "正在收集逐方块独立节点原型"
                    : "正在收集逐方块实例化原型";
            List<ChunkCoordinate> coordinates = request.chunks().coordinates();
            int totalBuildChunks = coordinates.size();
            progress.onProgress(SceneExportProgress.Stage.BUILDING_MESH, 0, totalBuildChunks, collectLabel);
            int completed = 0;
            for (ChunkCoordinate coordinate : coordinates) {
                checkCancelled(cancellation);
                if (meshOptions.intersectsChunk(coordinate.x(), coordinate.z())) {
                    ChunkLoadResult load = area.result(coordinate);
                    if (load.status() == ChunkLoadStatus.SUCCESS) {
                        try {
                            collector.collectChunk(coordinate, load.chunk());
                        } catch (ChunkDecodeException ignored) {
                            // Skip corrupt individual chunk matching VoxelSceneBuilder behavior.
                        }
                    }
                }
                completed++;
                progress.onProgress(
                        SceneExportProgress.Stage.BUILDING_MESH,
                        completed,
                        totalBuildChunks,
                        collectLabel + " " + completed + "/" + totalBuildChunks);
            }

            long totalInstances = collector.totalInstances();
            if (totalInstances == 0L || prototypes.isEmpty()) {
                throw new IOException("No renderable 3D voxel geometry found in selected chunk area");
            }

            worldSource.recordArchiveWarnings(summaryBuilder);

            for (PrototypeEntry entry : prototypes.values()) {
                summaryBuilder.includeAnchorBounds(
                        (entry.minWorldX() - anchorWorldX) + entry.protoMinX(),
                        entry.minWorldY() + entry.protoMinY(),
                        (entry.minWorldZ() - anchorWorldZ) + entry.protoMinZ(),
                        (entry.maxWorldX() - anchorWorldX) + entry.protoMaxX(),
                        entry.maxWorldY() + entry.protoMaxY(),
                        (entry.maxWorldZ() - anchorWorldZ) + entry.protoMaxZ());
            }
            summaryBuilder.setBlockCount(totalInstances);
            ExportSceneSummary summary = summaryBuilder.build();

            TextureAtlas sourceAtlas = worldSource.sourceAtlas();
            try (GltfExportSession session = exporter.openStreamingSession(
                    outputDirectory,
                    baseName,
                    options,
                    anchorWorldX,
                    anchorWorldZ,
                    sourceAtlas,
                    cancellation)) {
                if (granularity == ExportGranularity.PER_BLOCK_INSTANCED) {
                    writeInstancedPrototypes(session, prototypes, anchorWorldX, anchorWorldZ, cancellation);
                } else {
                    writeBlockNodeHierarchy(session, prototypes, cancellation);
                }
                session.setSummary(summary);
                return session.finish(worldContext, cancellation, progress);
            }
        }
    }

    private static void writeInstancedPrototypes(
            GltfExportSession session,
            Map<PrototypeKey, PrototypeEntry> prototypes,
            long anchorWorldX,
            long anchorWorldZ,
            CancellationSignal cancellation) throws IOException {
        int protoIndex = 0;
        for (PrototypeEntry entry : prototypes.values()) {
            checkCancelled(cancellation);
            String nodeName = "proto_" + protoIndex + "_" + sanitizeBlockName(entry.originalState().name());
            float[] localTranslations = entry.buildLocalTranslations(anchorWorldX, anchorWorldZ);
            int[] instanceBiomeRgb = entry.buildInstanceBiomeRgb();
            Map<String, Object> extras = entry.buildExtras();
            session.appendInstancedPrototype(
                    nodeName,
                    entry.batches(),
                    localTranslations,
                    instanceBiomeRgb,
                    extras,
                    cancellation);
            protoIndex++;
        }
    }

    private static void writeBlockNodeHierarchy(
            GltfExportSession session,
            Map<PrototypeKey, PrototypeEntry> prototypes,
            CancellationSignal cancellation) throws IOException {
        TreeMap<String, List<PrototypeEntry>> groupedByBlockId = new TreeMap<>();
        for (PrototypeEntry entry : prototypes.values()) {
            groupedByBlockId
                    .computeIfAbsent(entry.originalState().name(), ignored -> new ArrayList<>())
                    .add(entry);
        }

        Map<String, Integer> usedGroupNames = new HashMap<>();
        int protoIndex = 0;
        for (Map.Entry<String, List<PrototypeEntry>> group : groupedByBlockId.entrySet()) {
            checkCancelled(cancellation);
            String blockId = group.getKey();
            String sanitizedPath = extractBlockPath(blockId);
            List<GltfExportSession.BlockNodeChild> children = new ArrayList<>();

            for (PrototypeEntry entry : group.getValue()) {
                checkCancelled(cancellation);
                String meshName = "proto_" + protoIndex + "_" + sanitizeBlockName(blockId);
                int meshIndex = session.appendPrototypeMesh(meshName, entry.batches(), cancellation);
                protoIndex++;
                if (meshIndex < 0) {
                    continue;
                }
                Map<String, String> cleanProps = entry.buildCleanProperties();
                Map<String, String> sharedProps = cleanProps.isEmpty() ? null : cleanProps;
                String biomeHex = entry.biomeTintHexOrNull();
                int count = entry.instanceCount();
                for (int i = 0; i < count; i++) {
                    long wx = entry.worldX(i);
                    int wy = entry.worldY(i);
                    long wz = entry.worldZ(i);
                    String childName = sanitizedPath + "_" + wx + "_" + wy + "_" + wz;
                    children.add(new GltfExportSession.BlockNodeChild(
                            childName,
                            meshIndex,
                            wx,
                            wy,
                            wz,
                            blockId,
                            sharedProps,
                            biomeHex));
                }
            }

            if (!children.isEmpty()) {
                children.sort(Comparator
                        .comparingInt(GltfExportSession.BlockNodeChild::y)
                        .thenComparingLong(GltfExportSession.BlockNodeChild::worldZ)
                        .thenComparingLong(GltfExportSession.BlockNodeChild::worldX));
                String groupName = "block_group_"
                        + GltfExportSession.allocateUniqueSanitizedName(blockId, usedGroupNames);
                session.appendBlockNodeGroup(groupName, blockId, children);
            }
        }
    }

    private static final class CollectionState {
        private final VoxelAreaLoadResult area;
        private final BlockTextureSet textures;
        private final MeshBuildOptions meshOptions;
        private final boolean enhancedMaterials;
        private final ExportSceneSummary.Builder summaryBuilder;
        private final Map<PrototypeKey, PrototypeEntry> prototypes;
        private final ExportGranularity granularity;
        private final int maxBlockLimit;
        private final CancellationSignal cancellation;

        private final BlockNeighborhood.Cursor neighborhood;
        private final Predicate<BlockState> solidPredicate;
        private final Predicate<BlockState> blocksFlowPredicate;

        private final Map<String, BlockRenderClass> classifications = new HashMap<>();
        private final Map<BlockState, List<BlockTextureSet.Surface>> surfaceCache = new HashMap<>();
        private final Map<BlockState, List<ModelOcclusion.Box>> occlusionCache = new HashMap<>();
        private final Map<BlockState, Boolean> solidCache = new HashMap<>();
        private final Map<BlockState, StaticModelInfo> staticModelCache = new HashMap<>();

        private long totalInstances;

        CollectionState(
                VoxelAreaLoadResult area,
                BlockTextureSet textures,
                MeshBuildOptions meshOptions,
                boolean enhancedMaterials,
                ExportSceneSummary.Builder summaryBuilder,
                Map<PrototypeKey, PrototypeEntry> prototypes,
                ExportGranularity granularity,
                int maxBlockLimit,
                CancellationSignal cancellation) {
            this.area = area;
            this.textures = textures;
            this.meshOptions = meshOptions;
            this.enhancedMaterials = enhancedMaterials;
            this.summaryBuilder = summaryBuilder;
            this.prototypes = prototypes;
            this.granularity = granularity;
            this.maxBlockLimit = maxBlockLimit;
            this.cancellation = cancellation;
            if (textures != null) {
                this.neighborhood = new BlockNeighborhood(area, meshOptions).cursor();
                this.solidPredicate = state -> solidCache.computeIfAbsent(state, key -> {
                    List<BlockTextureSet.Surface> faces = textures.surfaces(key);
                    if (faces == null) {
                        return BlockClassifier.classify(key, meshOptions.solidLeaves()).kind() == BlockRenderClass.Kind.OPAQUE;
                    }
                    return ModelOcclusion.solidEnvelope(faces);
                });
                this.blocksFlowPredicate = textures.fluidBarriers().isPresent()
                        ? state -> textures.fluidBarriers().orElseThrow().contains(state.name())
                        : this.solidPredicate;
            } else {
                this.neighborhood = null;
                this.solidPredicate = null;
                this.blocksFlowPredicate = null;
            }
        }

        long totalInstances() {
            return totalInstances;
        }

        void collectChunk(ChunkCoordinate coordinate, VoxelChunk chunk) throws ChunkDecodeException, IOException {
            if (!meshOptions.intersectsChunk(coordinate.x(), coordinate.z())) {
                return;
            }
            long originX = Math.multiplyExact((long) coordinate.x(), 16L);
            long originZ = Math.multiplyExact((long) coordinate.z(), 16L);
            boolean chunkHasEntities = !chunk.blockEntities().isEmpty();

            for (ChunkSection section : chunk.sections()) {
                checkCancelled(cancellation);
                int sectionBaseY = Math.multiplyExact(section.sectionY(), 16);
                if (!meshOptions.intersectsSection(coordinate.x(), sectionBaseY, Math.addExact(sectionBaseY, 15), coordinate.z())) {
                    continue;
                }
                var uniformOpt = section.uniformState();
                if (!chunkHasEntities && uniformOpt.isPresent()) {
                    BlockState uniform = uniformOpt.get();
                    if (meshOptions.isExcluded(uniform) || classify(uniform).isAir()) {
                        continue;
                    }
                }

                for (int localY = 0; localY < 16; localY++) {
                    checkCancelled(cancellation);
                    int y = Math.addExact(sectionBaseY, localY);
                    if (!meshOptions.includesY(y)) {
                        continue;
                    }
                    for (int localZ = 0; localZ < 16; localZ++) {
                        long worldZ = originZ + localZ;
                        if (!meshOptions.includesZ(worldZ)) {
                            continue;
                        }
                        for (int localX = 0; localX < 16; localX++) {
                            long worldX = originX + localX;
                            if (!meshOptions.includesBlock(worldX, y, worldZ)) {
                                continue;
                            }
                            BlockState originalState = section.blockState(localX, localY, localZ);
                            if (meshOptions.isExcluded(originalState)) {
                                continue;
                            }
                            BlockRenderClass classification = classify(originalState);
                            if (classification.isAir()) {
                                continue;
                            }

                            if (textures != null) {
                                collectTexturedBlock(chunk, originalState, classification, worldX, y, worldZ);
                            } else {
                                collectSolidBlock(originalState, classification, worldX, y, worldZ);
                            }
                        }
                    }
                }
            }
            summaryBuilder.recordInstancedChunk(coordinate);
        }

        private void collectTexturedBlock(
                VoxelChunk chunk,
                BlockState originalState,
                BlockRenderClass classification,
                long worldX,
                int y,
                long worldZ) throws ChunkDecodeException, IOException {
            BlockEntityData entity = chunk.blockEntity(worldX, y, worldZ).orElse(null);
            BlockState visual = BlockTextureSet.visualState(originalState, entity);
            BlockState renderState = textures.renderState(visual, worldX, y, worldZ);
            if (!surfaceCache.containsKey(renderState)) {
                surfaceCache.put(renderState, textures.surfaces(renderState));
            }
            List<BlockTextureSet.Surface> texturedFaces = surfaceCache.get(renderState);

            if (texturedFaces == null && classification.kind() == BlockRenderClass.Kind.FALLBACK) {
                summaryBuilder.addWarning(MeshWarning.Code.FALLBACK_BLOCK, 1L);
            }
            for (BlockResourceDiagnostic diagnostic : textures.diagnostics(renderState)) {
                MeshWarning.Code code = texturedFaces == null
                        ? MeshWarning.Code.TEXTURE_FALLBACK
                        : MeshWarning.Code.MODEL_APPROXIMATION;
                summaryBuilder.addWarning(code, 1L);
            }

            if (texturedFaces == null) {
                collectSolidBlock(originalState, classification, worldX, y, worldZ);
                return;
            }
            if (texturedFaces.isEmpty()) {
                return;
            }

            StaticModelInfo staticInfo = staticModelCache.computeIfAbsent(renderState, key -> buildStaticModelInfo(texturedFaces));
            if (staticInfo.nonFluidSurfaces().isEmpty() && !staticInfo.hasFluid()) {
                return;
            }

            List<BlockTextureSet.Surface> resolvedSurfaces;
            FluidSignature fluidSignature;
            if (!staticInfo.hasFluid()) {
                resolvedSurfaces = staticInfo.nonFluidSurfaces();
                fluidSignature = FluidSignature.NONE;
            } else {
                List<ModelOcclusion.Box> ownBoxes = occlusionCache.computeIfAbsent(renderState, key -> ModelOcclusion.boxes(texturedFaces));
                FluidGeometry fluidGeometry = new FluidGeometry(
                        originalState,
                        (dx, dy, dz) -> neighborhood.query(worldX + dx, Math.addExact(y, dy), worldZ + dz).state(),
                        solidPredicate,
                        blocksFlowPredicate);
                resolvedSurfaces = new ArrayList<>(texturedFaces.size());
                for (BlockTextureSet.Surface originalSurface : texturedFaces) {
                    if (!originalSurface.fluid()) {
                        if (!ownBoxes.isEmpty() && ModelOcclusion.covers(originalSurface, ownBoxes, 0, 0, 0)) {
                            continue;
                        }
                        resolvedSurfaces.add(originalSurface);
                    } else {
                        BlockTextureSet.Surface fluidSurface = originalSurface.direction() == com.mcworldexplorer.voxel.resource.BlockModelResolver.Direction.DOWN
                                ? originalSurface
                                : fluidGeometry.surface(originalSurface, texturedFaces);
                        if (!ownBoxes.isEmpty() && ModelOcclusion.covers(fluidSurface, ownBoxes, 0, 0, 0)) {
                            continue;
                        }
                        resolvedSurfaces.add(fluidSurface);
                    }
                }
                if (resolvedSurfaces.isEmpty()) {
                    return;
                }
                fluidSignature = FluidSignature.of(fluidGeometry);
            }

            int surfaceCount = resolvedSurfaces.size();
            FaceColorsSignature colorsSignature;
            int[] faceRgbs;
            int[] overlayRgbs;
            int representativeRgb = 0xFFFFFF;
            boolean hasBiomeTint = false;

            if (!staticInfo.hasFluid() && !staticInfo.hasDynamicTint()) {
                colorsSignature = staticInfo.staticColorsSignature();
                faceRgbs = staticInfo.staticFaceRgbs();
                overlayRgbs = staticInfo.staticOverlayRgbs();
                representativeRgb = staticInfo.staticRepresentativeRgb();
                hasBiomeTint = staticInfo.staticHasBiomeTint();
            } else {
                faceRgbs = new int[surfaceCount];
                overlayRgbs = new int[surfaceCount];
                int[] packed = new int[surfaceCount * 2];
                for (int i = 0; i < surfaceCount; i++) {
                    BlockTextureSet.Surface surface = resolvedSurfaces.get(i);
                    int faceRgb = textures.surfaceColor(surface, worldX, y, worldZ);
                    int overlayRgb = textures.overlayColor(surface, worldX, y, worldZ);
                    faceRgbs[i] = faceRgb;
                    overlayRgbs[i] = overlayRgb;
                    packed[i * 2] = faceRgb;
                    packed[i * 2 + 1] = overlayRgb;

                    if (!hasBiomeTint && surface.tintIndex() >= 0 && faceRgb != 0xFFFFFF) {
                        representativeRgb = faceRgb;
                        hasBiomeTint = true;
                    }
                }
                if (!hasBiomeTint) {
                    for (int i = 0; i < surfaceCount; i++) {
                        BlockTextureSet.Surface surface = resolvedSurfaces.get(i);
                        int overlayRgb = overlayRgbs[i];
                        if (surface.hasOverlay() && surface.overlayTintIndex() >= 0 && overlayRgb >= 0 && overlayRgb != 0xFFFFFF) {
                            representativeRgb = overlayRgb;
                            hasBiomeTint = true;
                            break;
                        }
                    }
                }
                colorsSignature = new FaceColorsSignature(packed);
            }

            PrototypeKey key = PrototypeKey.textured(originalState, renderState, fluidSignature, colorsSignature);
            PrototypeEntry entry = prototypes.get(key);
            if (entry == null) {
                List<MeshBatch> batches = buildTexturedPrototypeBatches(
                        originalState, resolvedSurfaces, faceRgbs, overlayRgbs, enhancedMaterials);
                if (batches.isEmpty()) {
                    return;
                }
                entry = PrototypeEntry.create(originalState, batches, representativeRgb, hasBiomeTint);
                prototypes.put(key, entry);
            }
            recordInstance(entry, worldX, y, worldZ);
        }

        private void collectSolidBlock(
                BlockState originalState,
                BlockRenderClass classification,
                long worldX,
                int y,
                long worldZ) throws IOException {
            if (textures == null && classification.kind() == BlockRenderClass.Kind.FALLBACK) {
                summaryBuilder.addWarning(MeshWarning.Code.FALLBACK_BLOCK, 1L);
            }
            PrototypeKey key = PrototypeKey.solid(originalState, classification);
            PrototypeEntry entry = prototypes.get(key);
            if (entry == null) {
                List<MeshBatch> batches = List.of(buildSolidCubeBatch(originalState, classification, enhancedMaterials));
                entry = PrototypeEntry.create(originalState, batches, 0xFFFFFF, false);
                prototypes.put(key, entry);
            }
            recordInstance(entry, worldX, y, worldZ);
        }

        private void recordInstance(PrototypeEntry entry, long worldX, int y, long worldZ) throws IOException {
            if (totalInstances >= maxBlockLimit) {
                if (granularity == ExportGranularity.PER_BLOCK_NODES) {
                    throw new IOException(
                            "Block node export count exceeds limit of "
                                    + maxBlockLimit
                                    + " non-air blocks; reduce the selection area, enable 3D block AABB cropping (minX/maxX/minY/maxY/minZ/maxZ), or switch to ExportGranularity.PER_BLOCK_TYPE / ExportGranularity.PER_BLOCK_INSTANCED");
                }
                throw new IOException(
                        "Instanced export block count exceeds limit of "
                                + maxBlockLimit
                                + " non-air blocks; reduce the selection area, enable 3D block AABB cropping (minX/maxX/minY/maxY/minZ/maxZ), or switch to ExportGranularity.MERGED_SURFACE");
            }
            totalInstances++;
            entry.addInstance(worldX, y, worldZ);
        }

        private BlockRenderClass classify(BlockState state) {
            return classifications.computeIfAbsent(
                    state.name(),
                    ignored -> BlockClassifier.classify(state, meshOptions.solidLeaves()));
        }

        private StaticModelInfo buildStaticModelInfo(List<BlockTextureSet.Surface> texturedFaces) {
            boolean hasFluid = false;
            boolean hasDynamicTint = false;
            List<ModelOcclusion.Box> ownBoxes = ModelOcclusion.boxes(texturedFaces);
            List<BlockTextureSet.Surface> retained = new ArrayList<>(texturedFaces.size());
            for (BlockTextureSet.Surface surface : texturedFaces) {
                if (surface.fluid()) {
                    hasFluid = true;
                } else if (!ownBoxes.isEmpty() && ModelOcclusion.covers(surface, ownBoxes, 0, 0, 0)) {
                    continue;
                }
                if (surface.tintIndex() >= 0 || (surface.hasOverlay() && surface.overlayTintIndex() >= 0)) {
                    hasDynamicTint = true;
                }
                if (!surface.fluid()) {
                    retained.add(surface);
                }
            }
            if (!hasFluid && !hasDynamicTint) {
                int count = retained.size();
                int[] faceRgbs = new int[count];
                int[] overlayRgbs = new int[count];
                int[] packed = new int[count * 2];
                for (int i = 0; i < count; i++) {
                    BlockTextureSet.Surface s = retained.get(i);
                    int faceRgb = s.staticRgb();
                    int ovRgb = s.hasOverlay() ? s.overlayStaticRgb() : -1;
                    faceRgbs[i] = faceRgb;
                    overlayRgbs[i] = ovRgb;
                    packed[i * 2] = faceRgb;
                    packed[i * 2 + 1] = ovRgb;
                }
                return new StaticModelInfo(
                        List.copyOf(retained),
                        false,
                        false,
                        new FaceColorsSignature(packed),
                        faceRgbs,
                        overlayRgbs,
                        0xFFFFFF,
                        false);
            }
            return new StaticModelInfo(List.copyOf(retained), hasFluid, hasDynamicTint, null, null, null, 0xFFFFFF, false);
        }
    }

    private record PrototypeBatchKey(
            RenderLayer layer,
            boolean shaded,
            int emissionLevel,
            int metallicMilli,
            int roughnessMilli) {
    }

    private static List<MeshBatch> buildTexturedPrototypeBatches(
            BlockState originalState,
            List<BlockTextureSet.Surface> surfaces,
            int[] faceRgbs,
            int[] overlayRgbs,
            boolean enhancedMaterials) {
        if (!enhancedMaterials) {
            PrototypeBatchBuilder[][] grid = new PrototypeBatchBuilder[RenderLayer.values().length][2];
            List<PrototypeBatchBuilder> ordered = new ArrayList<>(2);
            for (int i = 0; i < surfaces.size(); i++) {
                BlockTextureSet.Surface surface = surfaces.get(i);
                int layerOrd = surface.layer().ordinal();
                int shadeIdx = surface.shade() ? 1 : 0;
                PrototypeBatchBuilder builder = grid[layerOrd][shadeIdx];
                if (builder == null) {
                    builder = new PrototypeBatchBuilder(surface.layer(), surface.shade(), 0, 0, 1000);
                    grid[layerOrd][shadeIdx] = builder;
                    ordered.add(builder);
                }
                builder.addTexturedFace(surface, faceRgbs[i], overlayRgbs[i]);
            }
            List<MeshBatch> result = new ArrayList<>(ordered.size());
            for (PrototypeBatchBuilder builder : ordered) {
                MeshBatch batch = builder.build();
                if (batch.vertexCount() > 0 && batch.indexCount() > 0) {
                    result.add(batch);
                }
            }
            return result;
        }

        Map<PrototypeBatchKey, PrototypeBatchBuilder> byMaterial = new LinkedHashMap<>();
        for (int i = 0; i < surfaces.size(); i++) {
            BlockTextureSet.Surface surface = surfaces.get(i);
            BlockMaterialClassifier.MaterialProps props =
                    BlockMaterialClassifier.classifySurface(
                            originalState, surface.fluid(), surface.emission());
            PrototypeBatchKey batchKey = new PrototypeBatchKey(
                    surface.layer(),
                    true,
                    props.emissionLevel(),
                    props.metallicMilli(),
                    props.roughnessMilli());
            PrototypeBatchBuilder builder = byMaterial.computeIfAbsent(
                    batchKey,
                    k -> new PrototypeBatchBuilder(
                            k.layer(),
                            k.shaded(),
                            k.emissionLevel(),
                            k.metallicMilli(),
                            k.roughnessMilli()));
            builder.addTexturedFace(surface, faceRgbs[i], overlayRgbs[i]);
        }
        List<MeshBatch> result = new ArrayList<>(byMaterial.size());
        for (PrototypeBatchBuilder builder : byMaterial.values()) {
            MeshBatch batch = builder.build();
            if (batch.vertexCount() > 0 && batch.indexCount() > 0) {
                result.add(batch);
            }
        }
        return result;
    }

    private static MeshBatch buildSolidCubeBatch(
            BlockState originalState,
            BlockRenderClass classification,
            boolean enhancedMaterials) {
        float[] positions = {
                // WEST (-X)
                0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0,
                // EAST (+X)
                1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1,
                // DOWN (-Y)
                0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1,
                // UP (+Y)
                0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0,
                // NORTH (-Z)
                1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0,
                // SOUTH (+Z)
                0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1
        };
        float[] normals = {
                -1, 0, 0, -1, 0, 0, -1, 0, 0, -1, 0, 0,
                1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0,
                0, -1, 0, 0, -1, 0, 0, -1, 0, 0, -1, 0,
                0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0,
                0, 0, -1, 0, 0, -1, 0, 0, -1, 0, 0, -1,
                0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1
        };
        int[] indices = new int[36];
        for (int face = 0; face < 6; face++) {
            int baseV = face * 4;
            int baseI = face * 6;
            for (int k = 0; k < 6; k++) {
                indices[baseI + k] = baseV + FACE_INDICES[k];
            }
        }
        BlockMaterialClassifier.MaterialProps props = enhancedMaterials
                ? BlockMaterialClassifier.classify(originalState, 0)
                : BlockMaterialClassifier.MaterialProps.STANDARD;
        return new MeshBatch(
                classification.layer(),
                classification.rgb(),
                classification.alpha(),
                1,
                positions,
                normals,
                indices,
                new float[0],
                true,
                new int[0],
                new float[0],
                new int[0],
                props.emissionLevel(),
                props.metallicFactor(),
                props.roughnessFactor());
    }

    private static String extractBlockPath(String blockName) {
        int colon = blockName.indexOf(':');
        String rawPath = colon >= 0 && colon + 1 < blockName.length()
                ? blockName.substring(colon + 1)
                : blockName;
        return sanitizeBlockName(rawPath);
    }

    private static String sanitizeBlockName(String blockName) {
        String cleaned = UNSAFE_NODE_CHARS.matcher(blockName).replaceAll("_");
        return cleaned.isEmpty() ? "block" : cleaned;
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("glTF instanced export cancelled");
        }
    }

    private record StaticModelInfo(
            List<BlockTextureSet.Surface> nonFluidSurfaces,
            boolean hasFluid,
            boolean hasDynamicTint,
            FaceColorsSignature staticColorsSignature,
            int[] staticFaceRgbs,
            int[] staticOverlayRgbs,
            int staticRepresentativeRgb,
            boolean staticHasBiomeTint) {
    }

    private record FluidSignature(
            int h00,
            int h10,
            int h01,
            int h11,
            boolean flowing,
            int qSin,
            int qCos) {
        static final FluidSignature NONE = new FluidSignature(0, 0, 0, 0, false, 0, 0);

        static FluidSignature of(FluidGeometry fg) {
            return new FluidSignature(
                    Math.round(fg.height(0, 0) * FLUID_QUANTIZE_SCALE),
                    Math.round(fg.height(1, 0) * FLUID_QUANTIZE_SCALE),
                    Math.round(fg.height(0, 1) * FLUID_QUANTIZE_SCALE),
                    Math.round(fg.height(1, 1) * FLUID_QUANTIZE_SCALE),
                    fg.flowing(),
                    fg.flowing() ? Math.round(fg.flowSin() * FLUID_QUANTIZE_SCALE) : 0,
                    fg.flowing() ? Math.round(fg.flowCos() * FLUID_QUANTIZE_SCALE) : 0);
        }
    }

    private static final class FaceColorsSignature {
        private final int[] packed;
        private final int hash;

        FaceColorsSignature(int[] packed) {
            this.packed = packed;
            this.hash = Arrays.hashCode(packed);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || (other instanceof FaceColorsSignature that && Arrays.equals(packed, that.packed));
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private record PrototypeKey(
            boolean textured,
            BlockState originalState,
            BlockState renderState,
            FluidSignature fluidSignature,
            FaceColorsSignature colorsSignature,
            RenderLayer solidLayer,
            int solidRgb,
            int solidAlphaBits) {

        static PrototypeKey textured(
                BlockState originalState,
                BlockState renderState,
                FluidSignature fluidSignature,
                FaceColorsSignature colorsSignature) {
            return new PrototypeKey(true, originalState, renderState, fluidSignature, colorsSignature, null, 0, 0);
        }

        static PrototypeKey solid(BlockState originalState, BlockRenderClass classification) {
            return new PrototypeKey(
                    false,
                    originalState,
                    null,
                    FluidSignature.NONE,
                    null,
                    classification.layer(),
                    classification.rgb() & 0xFFFFFF,
                    Float.floatToRawIntBits(classification.alpha()));
        }
    }

    private static final class PrototypeEntry {
        private final BlockState originalState;
        private final List<MeshBatch> batches;
        private final int representativeRgb;
        private final boolean hasBiomeTint;
        private final double protoMinX;
        private final double protoMinY;
        private final double protoMinZ;
        private final double protoMaxX;
        private final double protoMaxY;
        private final double protoMaxZ;

        private long[] worldPositions = new long[12];
        private int count;
        private long minWorldX = Long.MAX_VALUE;
        private int minWorldY = Integer.MAX_VALUE;
        private long minWorldZ = Long.MAX_VALUE;
        private long maxWorldX = Long.MIN_VALUE;
        private int maxWorldY = Integer.MIN_VALUE;
        private long maxWorldZ = Long.MIN_VALUE;

        private PrototypeEntry(
                BlockState originalState,
                List<MeshBatch> batches,
                int representativeRgb,
                boolean hasBiomeTint,
                double protoMinX,
                double protoMinY,
                double protoMinZ,
                double protoMaxX,
                double protoMaxY,
                double protoMaxZ) {
            this.originalState = originalState;
            this.batches = batches;
            this.representativeRgb = representativeRgb & 0xFFFFFF;
            this.hasBiomeTint = hasBiomeTint;
            this.protoMinX = protoMinX;
            this.protoMinY = protoMinY;
            this.protoMinZ = protoMinZ;
            this.protoMaxX = protoMaxX;
            this.protoMaxY = protoMaxY;
            this.protoMaxZ = protoMaxZ;
        }

        static PrototypeEntry create(
                BlockState originalState,
                List<MeshBatch> batches,
                int representativeRgb,
                boolean hasBiomeTint) {
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;
            for (MeshBatch batch : batches) {
                float[] pos = batch.positions();
                for (int i = 0; i < pos.length; i += 3) {
                    minX = Math.min(minX, pos[i]);
                    minY = Math.min(minY, pos[i + 1]);
                    minZ = Math.min(minZ, pos[i + 2]);
                    maxX = Math.max(maxX, pos[i]);
                    maxY = Math.max(maxY, pos[i + 1]);
                    maxZ = Math.max(maxZ, pos[i + 2]);
                }
            }
            if (!Double.isFinite(minX)) {
                minX = minY = minZ = 0.0;
                maxX = maxY = maxZ = 1.0;
            }
            return new PrototypeEntry(
                    originalState,
                    List.copyOf(batches),
                    representativeRgb,
                    hasBiomeTint,
                    minX, minY, minZ,
                    maxX, maxY, maxZ);
        }

        void addInstance(long worldX, int y, long worldZ) {
            int offset = count * 3;
            if (offset + 3 > worldPositions.length) {
                worldPositions = Arrays.copyOf(worldPositions, Math.max(worldPositions.length * 2, offset + 3));
            }
            worldPositions[offset] = worldX;
            worldPositions[offset + 1] = y;
            worldPositions[offset + 2] = worldZ;
            count++;
            minWorldX = Math.min(minWorldX, worldX);
            minWorldY = Math.min(minWorldY, y);
            minWorldZ = Math.min(minWorldZ, worldZ);
            maxWorldX = Math.max(maxWorldX, worldX);
            maxWorldY = Math.max(maxWorldY, y);
            maxWorldZ = Math.max(maxWorldZ, worldZ);
        }

        BlockState originalState() {
            return originalState;
        }

        List<MeshBatch> batches() {
            return batches;
        }

        int instanceCount() {
            return count;
        }

        long minWorldX() {
            return minWorldX;
        }

        int minWorldY() {
            return minWorldY;
        }

        long minWorldZ() {
            return minWorldZ;
        }

        long maxWorldX() {
            return maxWorldX;
        }

        int maxWorldY() {
            return maxWorldY;
        }

        long maxWorldZ() {
            return maxWorldZ;
        }

        double protoMinX() {
            return protoMinX;
        }

        double protoMinY() {
            return protoMinY;
        }

        double protoMinZ() {
            return protoMinZ;
        }

        double protoMaxX() {
            return protoMaxX;
        }

        double protoMaxY() {
            return protoMaxY;
        }

        double protoMaxZ() {
            return protoMaxZ;
        }

        long worldX(int index) {
            return worldPositions[index * 3];
        }

        int worldY(int index) {
            return (int) worldPositions[index * 3 + 1];
        }

        long worldZ(int index) {
            return worldPositions[index * 3 + 2];
        }

        Map<String, String> buildCleanProperties() {
            TreeMap<String, String> cleanProperties = new TreeMap<>();
            for (Map.Entry<String, String> prop : originalState.properties().entrySet()) {
                String key = prop.getKey();
                if (!key.startsWith("__mcwe_")) {
                    cleanProperties.put(key, prop.getValue());
                }
            }
            return Collections.unmodifiableMap(cleanProperties);
        }

        String biomeTintHexOrNull() {
            return hasBiomeTint ? String.format(Locale.ROOT, "#%06X", representativeRgb) : null;
        }

        float[] buildLocalTranslations(long anchorWorldX, long anchorWorldZ) {
            float[] out = new float[count * 3];
            for (int i = 0; i < count; i++) {
                int base = i * 3;
                out[base] = (float) (worldPositions[base] - anchorWorldX);
                out[base + 1] = (float) worldPositions[base + 1];
                out[base + 2] = (float) (worldPositions[base + 2] - anchorWorldZ);
            }
            return out;
        }

        int[] buildInstanceBiomeRgb() {
            int[] out = new int[count];
            Arrays.fill(out, representativeRgb);
            return out;
        }

        Map<String, Object> buildExtras() {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("blockId", originalState.name());
            extras.put("properties", buildCleanProperties());
            extras.put("instanceCount", count);
            String hex = biomeTintHexOrNull();
            if (hex != null) {
                extras.put("biomeTintHex", hex);
            }
            extras.put("worldPositions", Arrays.copyOf(worldPositions, count * 3));
            return extras;
        }
    }

    private static final class PrototypeBatchBuilder {
        private final RenderLayer layer;
        private final boolean shaded;
        private final int emissionLevel;
        private final int metallicMilli;
        private final int roughnessMilli;
        private final List<Float> positions = new ArrayList<>();
        private final List<Float> normals = new ArrayList<>();
        private final List<Float> uvs = new ArrayList<>();
        private final List<Integer> indices = new ArrayList<>();
        private List<Integer> vertexRgb;
        private List<Float> overlayUvs;
        private List<Integer> overlayRgb;

        PrototypeBatchBuilder(
                RenderLayer layer,
                boolean shaded,
                int emissionLevel,
                int metallicMilli,
                int roughnessMilli) {
            this.layer = layer;
            this.shaded = shaded;
            this.emissionLevel = emissionLevel;
            this.metallicMilli = metallicMilli;
            this.roughnessMilli = roughnessMilli;
        }

        void addTexturedFace(BlockTextureSet.Surface surface, int faceRgb, int faceOverlayRgb) {
            int base = positions.size() / 3;
            int maskedFaceRgb = faceRgb & 0xFFFFFF;
            if (vertexRgb == null && maskedFaceRgb != 0xFFFFFF) {
                vertexRgb = new ArrayList<>();
                for (int v = 0; v < base; v++) {
                    vertexRgb.add(0xFFFFFF);
                }
            }
            boolean hasOverlay = surface.hasOverlay() && faceOverlayRgb >= 0;
            if (overlayUvs == null && hasOverlay) {
                overlayUvs = new ArrayList<>();
                overlayRgb = new ArrayList<>();
                for (int v = 0; v < base; v++) {
                    overlayUvs.add(0.0f);
                    overlayUvs.add(0.0f);
                    overlayRgb.add(-1);
                }
            }
            List<Float> surfPos = surface.positions();
            List<Float> surfNorm = surface.normal();
            List<Float> surfUv = surface.uv();
            List<Float> surfOvUv = surface.overlayUv();
            for (int i = 0; i < 4; i++) {
                positions.add(surfPos.get(i * 3));
                positions.add(surfPos.get(i * 3 + 1));
                positions.add(surfPos.get(i * 3 + 2));
                normals.add(surfNorm.get(0));
                normals.add(surfNorm.get(1));
                normals.add(surfNorm.get(2));
                uvs.add(surfUv.get(i * 2));
                uvs.add(surfUv.get(i * 2 + 1));
                if (vertexRgb != null) {
                    vertexRgb.add(maskedFaceRgb);
                }
                if (overlayUvs != null) {
                    if (hasOverlay) {
                        overlayUvs.add(surfOvUv.get(i * 2));
                        overlayUvs.add(surfOvUv.get(i * 2 + 1));
                        overlayRgb.add(faceOverlayRgb & 0xFFFFFF);
                    } else {
                        overlayUvs.add(0.0f);
                        overlayUvs.add(0.0f);
                        overlayRgb.add(-1);
                    }
                }
            }
            for (int idx : FACE_INDICES) {
                indices.add(base + idx);
            }
        }

        MeshBatch build() {
            return new MeshBatch(
                    layer,
                    0xFFFFFF,
                    1.0f,
                    1,
                    toFloatArray(positions),
                    toFloatArray(normals),
                    toIntArray(indices),
                    toFloatArray(uvs),
                    shaded,
                    vertexRgb == null ? new int[0] : toIntArray(vertexRgb),
                    overlayUvs == null ? new float[0] : toFloatArray(overlayUvs),
                    overlayRgb == null ? new int[0] : toIntArray(overlayRgb),
                    emissionLevel,
                    metallicMilli / 1000.0f,
                    roughnessMilli / 1000.0f);
        }

        private static float[] toFloatArray(List<Float> list) {
            float[] arr = new float[list.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = list.get(i);
            }
            return arr;
        }

        private static int[] toIntArray(List<Integer> list) {
            int[] arr = new int[list.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = list.get(i);
            }
            return arr;
        }
    }
}
