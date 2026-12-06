package com.mcworldexplorer.sdk;

import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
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
import com.mcworldexplorer.voxel.resource.BlockModelResolver.Direction;
import com.mcworldexplorer.voxel.resource.BlockResourceDiagnostic;
import com.mcworldexplorer.voxel.resource.BlockTextureSet;
import com.mcworldexplorer.voxel.resource.ModelOcclusion;
import com.mcworldexplorer.voxel.resource.TextureAtlas;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/**
 * Package-private glTF 2.0 ({@code .glb} / {@code .gltf}) exporter for
 * {@link ExportGranularity#PER_BLOCK_TYPE}, merging visible faces per canonical block ID with
 * full neighborhood culling aligned with {@link com.mcworldexplorer.voxel.mesh.ChunkMesher}.
 */
final class GltfBlockTypeExporter {
    private static final int[] FACE_INDICES = {0, 1, 2, 0, 2, 3};

    private GltfBlockTypeExporter() {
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
        Objects.requireNonNull(worldDirectory, "worldDirectory");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(targetDimension, "targetDimension");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(exporter, "exporter");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(progress, "progress");

        CancellationSignal cancellation = request.cancellation();
        MeshBuildOptions meshOptions = request.meshBuildOptions();
        checkCancelled(cancellation);

        try (GltfWorldSource worldSource = GltfWorldSource.open(worldDirectory, request, targetDimension, progress)) {
            VoxelAreaLoadResult area = worldSource.area();
            BlockTextureSet textures = worldSource.textures();
            long anchorWorldX = worldSource.anchorWorldX();
            long anchorWorldZ = worldSource.anchorWorldZ();

            ExportSceneSummary.Builder summaryBuilder = ExportSceneSummary.builder(anchorWorldX, anchorWorldZ);
            TreeMap<String, BlockTypeBucket> bucketsByBlockId = new TreeMap<>();

            CollectionState collector = new CollectionState(
                    area,
                    textures,
                    meshOptions,
                    options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR,
                    anchorWorldX,
                    anchorWorldZ,
                    summaryBuilder,
                    bucketsByBlockId,
                    cancellation);

            List<ChunkCoordinate> coordinates = request.chunks().coordinates();
            int totalBuildChunks = coordinates.size();
            progress.onProgress(SceneExportProgress.Stage.BUILDING_MESH, 0, totalBuildChunks, "正在按方块类型构建网格");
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
                        "正在按方块类型构建网格 " + completed + "/" + totalBuildChunks);
            }

            if (collector.visibleFaceCount() == 0L) {
                throw new IOException("No renderable 3D voxel geometry found in selected chunk area");
            }

            worldSource.recordArchiveWarnings(summaryBuilder);
            summaryBuilder.setBlockCount(collector.totalBlockCount());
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
                Map<String, Integer> usedNames = new HashMap<>();
                Iterator<Map.Entry<String, BlockTypeBucket>> it = bucketsByBlockId.entrySet().iterator();
                while (it.hasNext()) {
                    checkCancelled(cancellation);
                    Map.Entry<String, BlockTypeBucket> entry = it.next();
                    String blockId = entry.getKey();
                    BlockTypeBucket bucket = entry.getValue();
                    it.remove();
                    List<MeshBatch> batches = bucket.buildNonEmptyBatches();
                    if (batches.isEmpty()) {
                        continue;
                    }
                    String nodeName = "type_" + GltfExportSession.allocateUniqueSanitizedName(blockId, usedNames);
                    session.appendBlockTypeNode(nodeName, blockId, bucket.blockCount(), batches, cancellation);
                }
                session.setSummary(summary);
                return session.finish(worldContext, cancellation, progress);
            }
        }
    }

    private static final class CollectionState {
        private final VoxelAreaLoadResult area;
        private final BlockTextureSet textures;
        private final MeshBuildOptions meshOptions;
        private final boolean enhancedMaterials;
        private final long anchorWorldX;
        private final long anchorWorldZ;
        private final ExportSceneSummary.Builder summaryBuilder;
        private final Map<String, BlockTypeBucket> bucketsByBlockId;
        private final CancellationSignal cancellation;

        private final BlockNeighborhood.Cursor neighborhood;
        private final Predicate<BlockState> solid;
        private final Predicate<BlockState> blocksFlow;

        private final Map<String, BlockRenderClass> classifications = new HashMap<>();
        private final Map<BlockState, List<ModelOcclusion.Box>> occlusion = new HashMap<>();
        private final Map<BlockState, Boolean> solids = new HashMap<>();
        private final IdentityHashMap<BlockTextureSet.Surface, Boolean> ownCulled = new IdentityHashMap<>();
        private final IdentityHashMap<BlockTextureSet.Surface, IdentityHashMap<List<ModelOcclusion.Box>, Boolean>> neighborCulled =
                new IdentityHashMap<>();
        private int cachedCoverage;
        private long totalBlockCount;
        private long visibleFaceCount;

        CollectionState(
                VoxelAreaLoadResult area,
                BlockTextureSet textures,
                MeshBuildOptions meshOptions,
                boolean enhancedMaterials,
                long anchorWorldX,
                long anchorWorldZ,
                ExportSceneSummary.Builder summaryBuilder,
                Map<String, BlockTypeBucket> bucketsByBlockId,
                CancellationSignal cancellation) {
            this.area = area;
            this.textures = textures;
            this.meshOptions = meshOptions;
            this.enhancedMaterials = enhancedMaterials;
            this.anchorWorldX = anchorWorldX;
            this.anchorWorldZ = anchorWorldZ;
            this.summaryBuilder = summaryBuilder;
            this.bucketsByBlockId = bucketsByBlockId;
            this.cancellation = cancellation;
            this.neighborhood = new BlockNeighborhood(area, meshOptions).cursor();
            this.solid = s -> solids.computeIfAbsent(s, key -> {
                List<BlockTextureSet.Surface> surfaces = textures == null ? null : textures.surfaces(key);
                if (surfaces == null) {
                    return BlockClassifier.classify(key, meshOptions.solidLeaves()).kind() == BlockRenderClass.Kind.OPAQUE;
                }
                return ModelOcclusion.solidEnvelope(surfaces);
            });
            this.blocksFlow = textures != null && textures.fluidBarriers().isPresent()
                    ? s -> textures.fluidBarriers().orElseThrow().contains(s.name())
                    : solid;
        }

        long totalBlockCount() {
            return totalBlockCount;
        }

        long visibleFaceCount() {
            return visibleFaceCount;
        }

        void collectChunk(ChunkCoordinate coordinate, VoxelChunk chunk) throws ChunkDecodeException {
            if (!meshOptions.intersectsChunk(coordinate.x(), coordinate.z())) {
                return;
            }
            long originX = Math.multiplyExact((long) coordinate.x(), 16L);
            long originZ = Math.multiplyExact((long) coordinate.z(), 16L);

            for (ChunkSection section : chunk.sections()) {
                checkCancelled(cancellation);
                int sectionBaseY = Math.multiplyExact(section.sectionY(), 16);
                if (!meshOptions.intersectsSection(coordinate.x(), sectionBaseY, Math.addExact(sectionBaseY, 15), coordinate.z())) {
                    continue;
                }
                Map<BlockState, List<BlockTextureSet.Surface>> sectionTextures = new HashMap<>();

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
                            BlockRenderClass classification = classifications.computeIfAbsent(
                                    originalState.name(),
                                    ignored -> BlockClassifier.classify(originalState, meshOptions.solidLeaves()));
                            if (classification.isAir()) {
                                continue;
                            }

                            BlockState state = originalState;
                            if (textures != null) {
                                state = BlockTextureSet.visualState(
                                        state, chunk.blockEntity(worldX, y, worldZ).orElse(null));
                                state = textures.renderState(state, worldX, y, worldZ);
                            }
                            final BlockState renderState = state;
                            totalBlockCount++;

                            List<BlockTextureSet.Surface> texturedFaces = null;
                            if (textures != null) {
                                if (!sectionTextures.containsKey(renderState)) {
                                    sectionTextures.put(renderState, textures.surfaces(renderState));
                                }
                                texturedFaces = sectionTextures.get(renderState);
                            }
                            if (texturedFaces == null && classification.kind() == BlockRenderClass.Kind.FALLBACK) {
                                summaryBuilder.addWarning(MeshWarning.Code.FALLBACK_BLOCK, 1L);
                            }
                            if (textures != null) {
                                for (BlockResourceDiagnostic ignored : textures.diagnostics(renderState)) {
                                    MeshWarning.Code code = texturedFaces == null
                                            ? MeshWarning.Code.TEXTURE_FALLBACK
                                            : MeshWarning.Code.MODEL_APPROXIMATION;
                                    summaryBuilder.addWarning(code, 1L);
                                }
                            }

                            BlockTypeBucket bucket = bucketsByBlockId.computeIfAbsent(
                                    originalState.name(), ignored -> new BlockTypeBucket());
                            bucket.incrementBlockCount();

                            long relX = worldX - anchorWorldX;
                            long relZ = worldZ - anchorWorldZ;

                            if (texturedFaces != null) {
                                collectTexturedFaces(
                                        bucket,
                                        originalState,
                                        renderState,
                                        texturedFaces,
                                        worldX,
                                        y,
                                        worldZ,
                                        relX,
                                        relZ);
                            } else {
                                collectSolidFaces(
                                        bucket,
                                        originalState,
                                        renderState,
                                        classification,
                                        worldX,
                                        y,
                                        worldZ,
                                        relX,
                                        relZ);
                            }
                        }
                    }
                }
            }
            summaryBuilder.recordInstancedChunk(coordinate);
        }

        private void collectTexturedFaces(
                BlockTypeBucket bucket,
                BlockState originalState,
                BlockState renderState,
                List<BlockTextureSet.Surface> texturedFaces,
                long worldX,
                int y,
                long worldZ,
                long relX,
                long relZ) throws ChunkDecodeException {
            List<ModelOcclusion.Box> own = occlusion.computeIfAbsent(
                    renderState, ignored -> ModelOcclusion.boxes(texturedFaces));
            FluidGeometry fluidGeometry = null;

            for (BlockTextureSet.Surface originalSurface : texturedFaces) {
                BlockTextureSet.Surface surface = originalSurface;
                if (!surface.fluid() && !own.isEmpty() && ownCulled.computeIfAbsent(
                        originalSurface, face -> ModelOcclusion.covers(face, own, 0, 0, 0))) {
                    continue;
                }
                Direction cull = surface.cullFace();
                if (cull != null) {
                    Face side = Face.valueOf(cull.name());
                    long nx = worldX + side.deltaX;
                    int ny = Math.addExact(y, side.deltaY);
                    long nz = worldZ + side.deltaZ;
                    boolean outsideTarget = meshOptions.capSelectionBoundaries()
                            && isOutsideSelection(area.target(), nx, ny, nz, meshOptions);
                    BlockNeighborhood.Query neighbor = outsideTarget ? null : neighborhood.query(nx, ny, nz);
                    if (surface.fluid()) {
                        SavedFluid family = SavedFluid.of(originalState);
                        if (!outsideTarget && family != SavedFluid.NONE && family == SavedFluid.of(neighbor.state())) {
                            continue;
                        }
                        if (cull != Direction.DOWN) {
                            if (fluidGeometry == null) {
                                fluidGeometry = new FluidGeometry(
                                        originalState,
                                        (dx, dy, dz) -> neighborhood.query(
                                                worldX + dx, Math.addExact(y, dy), worldZ + dz).state(),
                                        solid,
                                        blocksFlow);
                            }
                            surface = fluidGeometry.surface(originalSurface, texturedFaces);
                        }
                        if (ModelOcclusion.covers(surface, own, 0, 0, 0)) {
                            continue;
                        }
                    }
                    if (!outsideTarget) {
                        BlockState neighborState = textures.renderState(neighbor.state(), nx, ny, nz);
                        List<BlockTextureSet.Surface> neighborFaces = textures.surfaces(neighborState);
                        List<ModelOcclusion.Box> boxes = occlusion.computeIfAbsent(
                                neighborState, ignored -> ModelOcclusion.boxes(neighborFaces));
                        if (!boxes.isEmpty()) {
                            if (surface.fluid()) {
                                if (ModelOcclusion.covers(surface, boxes, side.deltaX, side.deltaY, side.deltaZ)) {
                                    continue;
                                }
                            } else {
                                IdentityHashMap<List<ModelOcclusion.Box>, Boolean> byShape =
                                        neighborCulled.computeIfAbsent(surface, ignored -> new IdentityHashMap<>());
                                Boolean covered = byShape.get(boxes);
                                if (covered == null) {
                                    covered = ModelOcclusion.covers(
                                            surface, boxes, side.deltaX, side.deltaY, side.deltaZ);
                                    if (cachedCoverage < 4096) {
                                        byShape.put(boxes, covered);
                                        cachedCoverage++;
                                    }
                                }
                                if (covered) {
                                    continue;
                                }
                            }
                        }
                    }
                }
                int faceRgb = textures.surfaceColor(surface, worldX, y, worldZ);
                int overlayRgb = textures.overlayColor(surface, worldX, y, worldZ);
                BlockMaterialClassifier.MaterialProps props = enhancedMaterials
                        ? BlockMaterialClassifier.classifySurface(
                                originalState, surface.fluid(), surface.emission())
                        : BlockMaterialClassifier.MaterialProps.STANDARD;
                bucket.addTexturedFace(surface, relX, y, relZ, faceRgb, overlayRgb, props, enhancedMaterials);
                includeSurfaceBounds(summaryBuilder, surface, relX, y, relZ);
                visibleFaceCount++;
            }
        }

        private void collectSolidFaces(
                BlockTypeBucket bucket,
                BlockState originalState,
                BlockState renderState,
                BlockRenderClass classification,
                long worldX,
                int y,
                long worldZ,
                long relX,
                long relZ) throws ChunkDecodeException {
            BlockMaterialClassifier.MaterialProps props = enhancedMaterials
                    ? BlockMaterialClassifier.classify(originalState, 0)
                    : BlockMaterialClassifier.MaterialProps.STANDARD;
            for (Face face : Face.values()) {
                long nx = worldX + face.deltaX;
                int ny = Math.addExact(y, face.deltaY);
                long nz = worldZ + face.deltaZ;
                boolean outsideTarget = meshOptions.capSelectionBoundaries()
                        && isOutsideSelection(area.target(), nx, ny, nz, meshOptions);
                boolean visible;
                if (outsideTarget) {
                    visible = true;
                } else {
                    BlockNeighborhood.Query neighbor = neighborhood.query(nx, ny, nz);
                    if (neighbor.unavailableFailure()) {
                        summaryBuilder.addWarning(MeshWarning.Code.NEIGHBOR_UNAVAILABLE, 1L);
                    }
                    visible = visibleFace(renderState, classification, neighbor, meshOptions.solidLeaves());
                    BlockState neighborState = textures == null
                            ? neighbor.state()
                            : textures.renderState(neighbor.state(), nx, ny, nz);
                    if (textures != null && textures.surfaces(neighborState) != null) {
                        List<ModelOcclusion.Box> boxes = occlusion.computeIfAbsent(
                                neighborState, ignored -> ModelOcclusion.boxes(textures.surfaces(neighborState)));
                        visible = !ModelOcclusion.covers(face.surface(), boxes, face.deltaX, face.deltaY, face.deltaZ);
                    }
                }
                if (visible) {
                    bucket.addSolidFace(classification, face, relX, y, relZ, props);
                    summaryBuilder.includeAnchorBounds(relX, y, relZ, relX + 1.0, y + 1.0, relZ + 1.0);
                    visibleFaceCount++;
                }
            }
        }
    }

    private static void includeSurfaceBounds(
            ExportSceneSummary.Builder summaryBuilder,
            BlockTextureSet.Surface surface,
            long relX,
            int y,
            long relZ) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        List<Float> pos = surface.positions();
        for (int i = 0; i < 4; i++) {
            double px = relX + pos.get(i * 3);
            double py = y + pos.get(i * 3 + 1);
            double pz = relZ + pos.get(i * 3 + 2);
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            minZ = Math.min(minZ, pz);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
            maxZ = Math.max(maxZ, pz);
        }
        summaryBuilder.includeAnchorBounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean isOutsideSelection(
            ChunkRectangle target,
            long worldX,
            int y,
            long worldZ,
            MeshBuildOptions meshOptions) {
        int chunkX = Math.toIntExact(Math.floorDiv(worldX, 16L));
        int chunkZ = Math.toIntExact(Math.floorDiv(worldZ, 16L));
        return chunkX < target.minX() || chunkX > target.maxX()
                || chunkZ < target.minZ() || chunkZ > target.maxZ()
                || !meshOptions.includesBlock(worldX, y, worldZ);
    }

    private static boolean visibleFace(
            BlockState currentState,
            BlockRenderClass current,
            BlockNeighborhood.Query neighborQuery,
            boolean solidLeaves) {
        if (neighborQuery.unavailableFailure()) {
            return true;
        }
        BlockState neighborState = neighborQuery.state();
        BlockRenderClass neighbor = BlockClassifier.classify(neighborState, solidLeaves);
        if (current.isFluid()) {
            return neighbor.isAir();
        }
        if (neighbor.isAir() || neighbor.isFluid()) {
            return true;
        }
        if (current.kind() == BlockRenderClass.Kind.OPAQUE
                || current.kind() == BlockRenderClass.Kind.FALLBACK) {
            return neighbor.kind() != BlockRenderClass.Kind.OPAQUE
                    && neighbor.kind() != BlockRenderClass.Kind.FALLBACK;
        }
        return !currentState.equals(neighborState);
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("glTF block-type export cancelled");
        }
    }

    private enum Face {
        WEST(-1, 0, 0, -1, 0, 0, new float[]{
                0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0}),
        EAST(1, 0, 0, 1, 0, 0, new float[]{
                1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1}),
        DOWN(0, -1, 0, 0, -1, 0, new float[]{
                0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1}),
        UP(0, 1, 0, 0, 1, 0, new float[]{
                0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}),
        NORTH(0, 0, -1, 0, 0, -1, new float[]{
                1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0}),
        SOUTH(0, 0, 1, 0, 0, 1, new float[]{
                0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1});

        private final int deltaX;
        private final int deltaY;
        private final int deltaZ;
        private final float normalX;
        private final float normalY;
        private final float normalZ;
        private final float[] vertices;

        Face(
                int deltaX,
                int deltaY,
                int deltaZ,
                float normalX,
                float normalY,
                float normalZ,
                float[] vertices) {
            this.deltaX = deltaX;
            this.deltaY = deltaY;
            this.deltaZ = deltaZ;
            this.normalX = normalX;
            this.normalY = normalY;
            this.normalZ = normalZ;
            this.vertices = vertices;
        }

        private BlockTextureSet.Surface surface() {
            ArrayList<Float> posList = new ArrayList<>(12);
            for (float value : vertices) {
                posList.add(value);
            }
            Direction dir = Direction.valueOf(name());
            return new BlockTextureSet.Surface(
                    dir,
                    posList,
                    List.of(),
                    List.of(normalX, normalY, normalZ),
                    dir,
                    true,
                    RenderLayer.OPAQUE,
                    0);
        }
    }

    private record BatchKey(
            RenderLayer layer,
            int rgb,
            float alpha,
            boolean textured,
            boolean shaded,
            int emissionLevel,
            int metallicMilli,
            int roughnessMilli) {
    }

    private static final class BlockTypeBucket {
        private final Map<BatchKey, BatchBuilder> builders = new LinkedHashMap<>();
        private long blockCount;

        void incrementBlockCount() {
            blockCount++;
        }

        long blockCount() {
            return blockCount;
        }

        void addTexturedFace(
                BlockTextureSet.Surface surface,
                long relX,
                int y,
                long relZ,
                int faceRgb,
                int overlayRgb,
                BlockMaterialClassifier.MaterialProps props,
                boolean enhancedMaterials) {
            BatchKey key = new BatchKey(
                    surface.layer(),
                    0xFFFFFF,
                    1.0f,
                    true,
                    enhancedMaterials || surface.shade(),
                    props.emissionLevel(),
                    props.metallicMilli(),
                    props.roughnessMilli());
            BatchBuilder builder = builders.computeIfAbsent(key, BatchBuilder::new);
            builder.addTexturedFace(surface, relX, y, relZ, faceRgb, overlayRgb);
        }

        void addSolidFace(
                BlockRenderClass classification,
                Face face,
                long relX,
                int y,
                long relZ,
                BlockMaterialClassifier.MaterialProps props) {
            BatchKey key = new BatchKey(
                    classification.layer(),
                    classification.rgb(),
                    classification.alpha(),
                    false,
                    true,
                    props.emissionLevel(),
                    props.metallicMilli(),
                    props.roughnessMilli());
            BatchBuilder builder = builders.computeIfAbsent(key, BatchBuilder::new);
            builder.addSolidFace(face, relX, y, relZ);
        }

        List<MeshBatch> buildNonEmptyBatches() {
            if (builders.isEmpty()) {
                return List.of();
            }
            List<MeshBatch> out = new ArrayList<>(builders.size());
            for (BatchBuilder builder : builders.values()) {
                MeshBatch batch = builder.build();
                if (batch.vertexCount() > 0 && batch.indexCount() > 0) {
                    out.add(batch);
                }
            }
            builders.clear();
            return out;
        }
    }

    private static final class BatchBuilder {
        private final BatchKey material;
        private final FloatList positions = new FloatList(96);
        private final FloatList normals = new FloatList(96);
        private final FloatList uvs = new FloatList(64);
        private final IntList indices = new IntList(48);
        private IntList vertexRgb;
        private FloatList overlayUvs;
        private IntList overlayRgb;

        BatchBuilder(BatchKey material) {
            this.material = material;
        }

        void addSolidFace(Face face, long relX, int y, long relZ) {
            int base = positions.size() / 3;
            for (int i = 0; i < face.vertices.length; i += 3) {
                positions.add((float) (relX + (double) face.vertices[i]));
                positions.add(y + face.vertices[i + 1]);
                positions.add((float) (relZ + (double) face.vertices[i + 2]));
                normals.add(face.normalX);
                normals.add(face.normalY);
                normals.add(face.normalZ);
            }
            for (int idx : FACE_INDICES) {
                indices.add(base + idx);
            }
        }

        void addTexturedFace(
                BlockTextureSet.Surface surface,
                long relX,
                int y,
                long relZ,
                int faceRgb,
                int faceOverlayRgb) {
            int base = positions.size() / 3;
            if (vertexRgb == null && (faceRgb & 0xFFFFFF) != material.rgb()) {
                vertexRgb = new IntList(Math.max(32, base + 4));
                for (int v = 0; v < base; v++) {
                    vertexRgb.add(material.rgb());
                }
            }
            boolean hasOverlay = surface.hasOverlay() && faceOverlayRgb >= 0;
            if (overlayUvs == null && hasOverlay) {
                overlayUvs = new FloatList(Math.max(64, (base + 4) * 2));
                overlayRgb = new IntList(Math.max(32, base + 4));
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
                positions.add((float) (relX + (double) surfPos.get(i * 3)));
                positions.add(y + surfPos.get(i * 3 + 1));
                positions.add((float) (relZ + (double) surfPos.get(i * 3 + 2)));
                normals.add(surfNorm.get(0));
                normals.add(surfNorm.get(1));
                normals.add(surfNorm.get(2));
                uvs.add(surfUv.get(i * 2));
                uvs.add(surfUv.get(i * 2 + 1));
                if (vertexRgb != null) {
                    vertexRgb.add(faceRgb & 0xFFFFFF);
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
                    material.layer(),
                    material.rgb(),
                    material.alpha(),
                    1,
                    positions.toArray(),
                    normals.toArray(),
                    indices.toArray(),
                    uvs.toArray(),
                    material.shaded(),
                    vertexRgb == null ? new int[0] : vertexRgb.toArray(),
                    overlayUvs == null ? new float[0] : overlayUvs.toArray(),
                    overlayRgb == null ? new int[0] : overlayRgb.toArray(),
                    material.emissionLevel(),
                    material.metallicMilli() / 1000.0f,
                    material.roughnessMilli() / 1000.0f);
        }
    }

    private static final class FloatList {
        private float[] data;
        private int size;

        FloatList(int initialCapacity) {
            this.data = new float[Math.max(16, initialCapacity)];
        }

        void add(float value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = value;
        }

        int size() {
            return size;
        }

        float[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }

    private static final class IntList {
        private int[] data;
        private int size;

        IntList(int initialCapacity) {
            this.data = new int[Math.max(16, initialCapacity)];
        }

        void add(int value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = value;
        }

        int[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
