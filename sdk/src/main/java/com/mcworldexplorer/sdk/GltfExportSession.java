package com.mcworldexplorer.sdk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBatch;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.MeshWarning;
import com.mcworldexplorer.voxel.mesh.RenderLayer;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;
import com.mcworldexplorer.voxel.resource.ResourceLocation;
import com.mcworldexplorer.voxel.resource.TextureAtlas;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/**
 * Stateful pure-Java glTF 2.0 ({@code .glb} / {@code .gltf}) writer supporting both in-memory
 * {@link VoxelSceneSnapshot} traversal and single-pass per-chunk streaming from {@link McWorld}.
 */
final class GltfExportSession implements AutoCloseable {
    private static final int GLB_MAGIC = 0x46546C67; // "glTF"
    private static final int GLB_VERSION = 2;
    private static final int GLB_CHUNK_JSON = 0x4E4F534A; // "JSON"
    private static final int GLB_CHUNK_BIN = 0x004E4942; // "BIN\0"

    private static final int TARGET_ARRAY_BUFFER = 34962;
    private static final int TARGET_ELEMENT_ARRAY_BUFFER = 34963;

    private static final int COMPONENT_UNSIGNED_SHORT = 5123;
    private static final int COMPONENT_UNSIGNED_INT = 5125;
    private static final int COMPONENT_FLOAT = 5126;

    private static final int FILTER_NEAREST = 9728;
    private static final int FILTER_NEAREST_MIPMAP_LINEAR = 9986;
    private static final int WRAP_CLAMP_TO_EDGE = 33071;

    private static final int IO_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_PATH_SEGMENT = 128;
    private static final int MAX_ATLAS_DIMENSION = 16_384;
    private static final long MAX_ATLAS_PIXELS = (long) MAX_ATLAS_DIMENSION * MAX_ATLAS_DIMENSION;
    private static final Pattern SAFE_SEGMENT_CHARS = Pattern.compile("[^A-Za-z0-9._-]");

    private static final float[] SRGB_TO_LINEAR = buildSrgbToLinearLut();

    private static final Gson PRETTY_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    private static final Gson COMPACT_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    private final SceneExportFormat format;
    private final ExportStaging staging;
    private final String safeName;
    private final SceneExportOptions options;
    private final TextureAtlas sourceAtlas;
    private final int[] sourcePixels;
    private final int sourceW;
    private final int sourceH;

    private final Path binaryPath;
    private final Path binTargetPath;
    private final FileChannel binaryChannel;
    private final ByteBuffer ioBuffer = ByteBuffer.allocate(IO_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN);

    private final ExportSceneSummary.Builder summaryBuilder;
    private ExportSceneSummary overrideSummary;

    private final List<Map<String, Object>> bufferViews = new ArrayList<>();
    private final List<Map<String, Object>> accessors = new ArrayList<>();
    private final List<Map<String, Object>> meshes = new ArrayList<>();
    private final List<ChunkNodeRecord> chunkNodes = new ArrayList<>();
    private final List<InstancedNodeRecord> instancedNodes = new ArrayList<>();
    private final List<BlockGroupRecord> blockNodeGroups = new ArrayList<>();
    private final List<BlockTypeNodeRecord> blockTypeNodes = new ArrayList<>();
    private final List<TexCoordPatchSpan> texCoordPatchSpans = new ArrayList<>();

    private final Map<MaterialKey, Integer> materialIndices = new LinkedHashMap<>();
    private final List<MaterialSpec> materials = new ArrayList<>();

    private final OverlayAtlasExtension overlayExtension;
    private final SeparateTextureRegistry separateTextures;

    private boolean usesUnlitExtension;
    private boolean usesGpuInstancingExtension;
    private boolean usesEmissiveStrengthExtension;
    private int emissiveMaterialCount;
    private int prototypeMeshCount;
    private int totalVertices;
    private int totalFaces;
    private long totalInstanceCount;
    private int processedChunkCount;
    private boolean finished;

    private GltfExportSession(
            SceneExportFormat format,
            ExportStaging staging,
            String safeName,
            SceneExportOptions options,
            long anchorWorldX,
            long anchorWorldZ,
            TextureAtlas sourceAtlas,
            Path binaryPath,
            Path binTargetPath,
            FileChannel binaryChannel) {
        this.format = format;
        this.staging = staging;
        this.safeName = safeName;
        this.options = options;
        this.sourceAtlas = sourceAtlas;
        this.sourcePixels = sourceAtlas == null ? null : sourceAtlas.pixels();
        this.sourceW = sourceAtlas == null ? 0 : sourceAtlas.width();
        this.sourceH = sourceAtlas == null ? 0 : sourceAtlas.height();
        this.binaryPath = binaryPath;
        this.binTargetPath = binTargetPath;
        this.binaryChannel = binaryChannel;
        this.summaryBuilder = ExportSceneSummary.builder(anchorWorldX, anchorWorldZ);
        this.overlayExtension = options.textureMode() == ExportTextureMode.BAKED_ATLAS && sourceAtlas != null
                ? new OverlayAtlasExtension(sourceW, sourceH)
                : null;
        this.separateTextures = options.textureMode() == ExportTextureMode.SEPARATE_TEXTURES && sourceAtlas != null
                ? new SeparateTextureRegistry()
                : null;
    }

    static GltfExportSession open(
            SceneExportFormat format,
            Path outputDirectory,
            String baseName,
            SceneExportOptions options,
            long anchorWorldX,
            long anchorWorldZ,
            TextureAtlas sourceAtlas,
            CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(cancellation, "cancellation");
        String safeName = ExportStaging.validateBaseName(baseName);
        checkCancelled(cancellation);

        ExportStaging staging = ExportStaging.open(outputDirectory);
        boolean success = false;
        try {
            Path binTarget = format == SceneExportFormat.GLTF
                    ? staging.resolveTarget(safeName + ".bin")
                    : null;
            Path binaryPath = format == SceneExportFormat.GLTF
                    ? staging.stage(binTarget, safeName + "_bin")
                    : staging.createScratchFile(safeName + "_glb_bin");
            FileChannel channel = FileChannel.open(
                    binaryPath,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING);
            GltfExportSession session = new GltfExportSession(
                    format,
                    staging,
                    safeName,
                    options,
                    anchorWorldX,
                    anchorWorldZ,
                    sourceAtlas,
                    binaryPath,
                    binTarget,
                    channel);
            success = true;
            return session;
        } finally {
            if (!success) {
                staging.close();
            }
        }
    }

    void appendChunk(ChunkMeshSnapshot chunk, CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(chunk, "chunk");
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);

        summaryBuilder.addChunk(chunk);
        processedChunkCount++;

        List<Map<String, Object>> primitives = writeMeshBatches(
                chunk.batches(),
                "Textured scene snapshot is missing source TextureAtlas",
                cancellation);

        if (!primitives.isEmpty()) {
            int meshIndex = meshes.size();
            Map<String, Object> mesh = new LinkedHashMap<>();
            mesh.put("primitives", primitives);
            meshes.add(mesh);

            String nodeName = "chunk_" + chunk.coordinate().x() + "_" + chunk.coordinate().z();
            chunkNodes.add(new ChunkNodeRecord(nodeName, chunk.worldOriginX(), chunk.worldOriginZ(), meshIndex));
        }
    }

    void setSnapshotWarnings(VoxelSceneSnapshot snapshot) {
        this.overrideSummary = ExportSceneSummary.fromSnapshot(snapshot);
    }

    void setSummary(ExportSceneSummary summary) {
        this.overrideSummary = Objects.requireNonNull(summary, "summary");
    }

    void appendInstancedPrototype(
            String nodeName,
            List<MeshBatch> prototypeBatches,
            float[] localTranslations,
            int[] instanceBiomeRgb,
            Map<String, Object> extras,
            CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(nodeName, "nodeName");
        Objects.requireNonNull(prototypeBatches, "prototypeBatches");
        Objects.requireNonNull(localTranslations, "localTranslations");
        Objects.requireNonNull(instanceBiomeRgb, "instanceBiomeRgb");
        Objects.requireNonNull(extras, "extras");
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);

        if (localTranslations.length == 0 || localTranslations.length % 3 != 0) {
            throw new IllegalArgumentException("localTranslations length must be a positive multiple of 3");
        }
        int instanceCount = localTranslations.length / 3;
        if (instanceBiomeRgb.length != instanceCount) {
            throw new IllegalArgumentException("instanceBiomeRgb length must match instanceCount");
        }

        List<Map<String, Object>> primitives = writeMeshBatches(
                prototypeBatches,
                "Textured instanced prototype is missing source TextureAtlas",
                cancellation);
        if (primitives.isEmpty()) {
            return;
        }

        int meshIndex = meshes.size();
        Map<String, Object> mesh = new LinkedHashMap<>();
        mesh.put("primitives", primitives);
        meshes.add(mesh);

        int translationAcc = writeInstanceTranslationAccessor(localTranslations, instanceCount);
        int biomeRgbAcc = writeInstanceLinearColorAccessor(instanceBiomeRgb, instanceCount);
        usesGpuInstancingExtension = true;
        totalInstanceCount += instanceCount;
        instancedNodes.add(new InstancedNodeRecord(nodeName, meshIndex, translationAcc, biomeRgbAcc, extras));
    }

    int appendPrototypeMesh(
            String meshName,
            List<MeshBatch> prototypeBatches,
            CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(meshName, "meshName");
        Objects.requireNonNull(prototypeBatches, "prototypeBatches");
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);

        List<Map<String, Object>> primitives = writeMeshBatches(
                prototypeBatches,
                "Textured block prototype is missing source TextureAtlas",
                cancellation);
        if (primitives.isEmpty()) {
            return -1;
        }

        int meshIndex = meshes.size();
        Map<String, Object> mesh = new LinkedHashMap<>();
        mesh.put("name", meshName);
        mesh.put("primitives", primitives);
        meshes.add(mesh);
        prototypeMeshCount++;
        return meshIndex;
    }

    void appendBlockNodeGroup(String groupName, String blockId, List<BlockNodeChild> children) {
        Objects.requireNonNull(groupName, "groupName");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(children, "children");
        if (children.isEmpty()) {
            return;
        }
        List<BlockNodeChild> copy = List.copyOf(children);
        totalInstanceCount += copy.size();
        blockNodeGroups.add(new BlockGroupRecord(groupName, blockId, copy.size(), copy));
    }

    void appendBlockTypeNode(
            String nodeName,
            String blockId,
            long blockCount,
            List<MeshBatch> batches,
            CancellationSignal cancellation) throws IOException {
        Objects.requireNonNull(nodeName, "nodeName");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(batches, "batches");
        Objects.requireNonNull(cancellation, "cancellation");
        checkCancelled(cancellation);

        List<Map<String, Object>> primitives = writeMeshBatches(
                batches,
                "Textured block-type mesh is missing source TextureAtlas",
                cancellation);
        if (primitives.isEmpty()) {
            return;
        }

        int meshIndex = meshes.size();
        Map<String, Object> mesh = new LinkedHashMap<>();
        mesh.put("name", nodeName);
        mesh.put("primitives", primitives);
        meshes.add(mesh);
        blockTypeNodes.add(new BlockTypeNodeRecord(nodeName, meshIndex, blockId, blockCount));
    }

    private List<Map<String, Object>> writeMeshBatches(
            List<MeshBatch> batches,
            String missingAtlasMessage,
            CancellationSignal cancellation) throws IOException {
        List<Map<String, Object>> primitives = new ArrayList<>();
        for (MeshBatch batch : batches) {
            checkCancelled(cancellation);
            if (batch.vertexCount() == 0 || batch.indexCount() == 0) {
                continue;
            }
            if (!batch.textured()) {
                primitives.add(writeSolidBatch(batch));
            } else {
                if (sourceAtlas == null) {
                    throw new IOException(missingAtlasMessage);
                }
                if (options.textureMode() == ExportTextureMode.BAKED_ATLAS) {
                    primitives.add(writeBakedAtlasBatch(batch));
                } else {
                    writeSeparateTextureBatch(batch, primitives);
                }
            }
        }
        return primitives;
    }

    static String allocateUniqueSanitizedName(String rawBlockId, Map<String, Integer> usedNames) {
        Objects.requireNonNull(rawBlockId, "rawBlockId");
        Objects.requireNonNull(usedNames, "usedNames");
        String base = SAFE_SEGMENT_CHARS.matcher(rawBlockId).replaceAll("_");
        if (base.isEmpty()) {
            base = "block";
        }
        Integer count = usedNames.get(base);
        if (count == null) {
            usedNames.put(base, 1);
            return base;
        }
        int next = count + 1;
        String candidate = base + "_" + next;
        while (usedNames.containsKey(candidate)) {
            next++;
            candidate = base + "_" + next;
        }
        usedNames.put(base, next);
        usedNames.put(candidate, 1);
        return candidate;
    }

    void addWarning(MeshWarning.Code code, long occurrences) {
        summaryBuilder.addWarning(code, occurrences);
    }

    int processedChunkCount() {
        return processedChunkCount;
    }

    boolean hasRenderableGeometry() {
        return summaryBuilder.hasRenderableGeometry();
    }

    SceneExportResult finish(
            ExportMetadataWriter.WorldContext worldContext,
            CancellationSignal cancellation,
            SceneExportProgress progress) throws IOException {
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(progress, "progress");
        checkCancelled(cancellation);

        int totalSteps = options.writeMetadataSidecar() ? 4 : 3;
        progress.onProgress(SceneExportProgress.Stage.WRITING_EXPORT, 0, totalSteps, "正在整理 glTF 二进制缓冲与贴图");

        flushIoBuffer();
        if (options.textureMode() == ExportTextureMode.BAKED_ATLAS
                && overlayExtension != null
                && !overlayExtension.isEmpty()) {
            patchBakedAtlasTexCoords(cancellation);
        }

        List<TextureAssetSpec> textureAssets = prepareTextureAssets();
        boolean hasTextures = !textureAssets.isEmpty();

        List<Map<String, Object>> samplers = new ArrayList<>();
        List<Map<String, Object>> images = new ArrayList<>();
        List<Map<String, Object>> textures = new ArrayList<>();
        List<Path> auxiliaryFiles = new ArrayList<>();

        if (hasTextures) {
            Map<String, Object> sampler = new LinkedHashMap<>();
            sampler.put("magFilter", FILTER_NEAREST);
            sampler.put("minFilter", options.textureMode() == ExportTextureMode.BAKED_ATLAS
                    ? FILTER_NEAREST
                    : FILTER_NEAREST_MIPMAP_LINEAR);
            sampler.put("wrapS", WRAP_CLAMP_TO_EDGE);
            sampler.put("wrapT", WRAP_CLAMP_TO_EDGE);
            samplers.add(sampler);

            progress.onProgress(SceneExportProgress.Stage.WRITING_EXPORT, 1, totalSteps, "正在写出 glTF 贴图资产");
            for (int i = 0; i < textureAssets.size(); i++) {
                checkCancelled(cancellation);
                TextureAssetSpec asset = textureAssets.get(i);
                Map<String, Object> imageObj = new LinkedHashMap<>();
                if (format == SceneExportFormat.GLB) {
                    byte[] pngBytes = encodePng(asset.image());
                    int bvIndex = appendRawBufferView(pngBytes);
                    imageObj.put("bufferView", bvIndex);
                    imageObj.put("mimeType", "image/png");
                } else {
                    Path targetImg = asset.relativePath().indexOf('/') >= 0
                            ? staging.resolveRelativePath(asset.relativePath())
                            : staging.resolveTarget(asset.relativePath());
                    Path stagedImg = staging.stage(targetImg, safeName + "_tex_" + i);
                    if (!ImageIO.write(asset.image(), "png", stagedImg.toFile())) {
                        throw new IOException("No PNG ImageIO writer available for " + targetImg);
                    }
                    imageObj.put("uri", asset.relativePath());
                    auxiliaryFiles.add(targetImg);
                }
                images.add(imageObj);

                Map<String, Object> texObj = new LinkedHashMap<>();
                texObj.put("sampler", 0);
                texObj.put("source", i);
                textures.add(texObj);
            }
        }

        flushIoBuffer();
        long rawBinLength = binaryChannel.position();
        if (rawBinLength > 0) {
            int pad = alignPadding(rawBinLength);
            for (int i = 0; i < pad; i++) {
                writeByte((byte) 0);
            }
            flushIoBuffer();
        }
        long paddedBinLength = binaryChannel.position();
        binaryChannel.close();

        checkCancelled(cancellation);
        progress.onProgress(SceneExportProgress.Stage.WRITING_EXPORT, 2, totalSteps, "正在生成 glTF 场景清单");

        ExportSceneSummary summary = overrideSummary != null ? overrideSummary : summaryBuilder.build();
        ExportMetadataWriter.OriginOffset originOffset =
                ExportMetadataWriter.computeOriginOffset(summary, options.originMode(), options.granularity());

        Map<String, Object> root = buildGltfJson(
                summary,
                originOffset,
                paddedBinLength,
                samplers,
                images,
                textures);

        Path primaryTarget = staging.resolveTarget(safeName + "." + format.primaryExtension());
        if (format == SceneExportFormat.GLTF) {
            if (paddedBinLength > 0) {
                auxiliaryFiles.add(0, binTargetPath);
            } else {
                staging.unstage(binTargetPath);
            }
            Path stagedGltf = staging.stage(primaryTarget, safeName + "_gltf");
            String jsonText = PRETTY_GSON.toJson(root) + "\n";
            Files.writeString(stagedGltf, jsonText, StandardCharsets.UTF_8);
        } else {
            Path stagedGlb = staging.stage(primaryTarget, safeName + "_glb");
            writeGlbFile(stagedGlb, root, paddedBinLength, cancellation);
        }

        Optional<Path> writtenMetadata = Optional.empty();
        if (options.writeMetadataSidecar()) {
            checkCancelled(cancellation);
            progress.onProgress(SceneExportProgress.Stage.WRITING_EXPORT, 3, totalSteps, "正在写入导出元数据");
            Path metadataTarget = staging.resolveTarget(safeName + ".export.json");
            Path stagedMetadata = staging.stage(metadataTarget, safeName + "_meta");
            ExportMetadataWriter.InstancedStats instancedStats = switch (options.granularity()) {
                case PER_BLOCK_INSTANCED ->
                        new ExportMetadataWriter.InstancedStats(instancedNodes.size(), totalInstanceCount);
                case PER_BLOCK_NODES ->
                        new ExportMetadataWriter.InstancedStats(
                                prototypeMeshCount,
                                totalInstanceCount,
                                blockNodeGroups.size());
                default -> null;
            };
            ExportMetadataWriter.write(
                    stagedMetadata,
                    staging.directory(),
                    format,
                    summary,
                    options,
                    originOffset,
                    primaryTarget,
                    auxiliaryFiles,
                    totalVertices,
                    totalFaces,
                    materials.size(),
                    hasTextures,
                    worldContext,
                    instancedStats,
                    emissiveMaterialCount);
            writtenMetadata = Optional.of(metadataTarget);
        }

        progress.onProgress(SceneExportProgress.Stage.WRITING_EXPORT, totalSteps, totalSteps, "glTF 导出文件已暂存");
        progress.onProgress(SceneExportProgress.Stage.COMMITTING, 0, 1, "正在提交导出文件");
        staging.commitAll(cancellation);
        finished = true;
        progress.onProgress(SceneExportProgress.Stage.COMMITTING, 1, 1, "导出完成");

        return new DefaultSceneExportResult(
                format,
                primaryTarget,
                auxiliaryFiles,
                writtenMetadata,
                totalVertices,
                totalFaces,
                materials.size());
    }

    @Override
    public void close() {
        try {
            if (binaryChannel.isOpen()) {
                binaryChannel.close();
            }
        } catch (IOException ignored) {
        }
        staging.close();
    }

    private Map<String, Object> writeSolidBatch(MeshBatch batch) throws IOException {
        int vertexCount = batch.vertexCount();
        int[] indices = batch.indices();
        float[] positions = batch.positions();
        float[] normals = batch.normals();

        boolean uniformColor = isUniformColor(batch);
        int materialRgb = uniformColor ? batch.vertexColor(0) : 0xFFFFFF;
        int alphaMilli = Math.round(batch.alpha() * 1000.0f);
        int materialIndex = registerMaterial(materialKeyForBatch(
                false, -1, batch, materialRgb, alphaMilli));

        int posAcc = writeVec3PositionAccessor(positions, vertexCount);
        int normAcc = writeVec3NormalAccessor(normals, vertexCount);
        int colorAcc = -1;
        if (!uniformColor) {
            int[] colors = new int[vertexCount];
            for (int i = 0; i < vertexCount; i++) {
                colors[i] = batch.vertexColor(i);
            }
            colorAcc = writeVec3LinearColorAccessor(colors, vertexCount);
        }
        int idxAcc = writeIndexAccessor(indices, vertexCount);

        totalVertices += vertexCount;
        totalFaces += indices.length / 3;
        return buildPrimitive(materialIndex, posAcc, normAcc, -1, colorAcc, idxAcc);
    }

    private Map<String, Object> writeBakedAtlasBatch(MeshBatch batch) throws IOException {
        int alphaMilli = Math.round(batch.alpha() * 1000.0f);
        int materialIndex = registerMaterial(materialKeyForBatch(
                true, 0, batch, 0xFFFFFF, alphaMilli));

        boolean hasOverlays = batch.hasOverlays();
        int[] overlayRgb = hasOverlays ? batch.overlayRgb() : null;
        int[] indices = batch.indices();

        boolean anyOverlay = false;
        if (hasOverlays) {
            for (int i = 0; i < indices.length; i += 3) {
                if (overlayRgb[indices[i]] >= 0) {
                    anyOverlay = true;
                    break;
                }
            }
        }

        if (!anyOverlay) {
            int vertexCount = batch.vertexCount();
            float[] positions = batch.positions();
            float[] normals = batch.normals();
            float[] uvs = batch.textureCoordinates();

            boolean allWhite = true;
            int[] colors = new int[vertexCount];
            for (int i = 0; i < vertexCount; i++) {
                int c = batch.vertexColor(i);
                colors[i] = c;
                if (c != 0xFFFFFF) {
                    allWhite = false;
                }
            }

            int posAcc = writeVec3PositionAccessor(positions, vertexCount);
            int normAcc = writeVec3NormalAccessor(normals, vertexCount);
            TexCoordAccessorResult uvRes = writeVec2TexCoordAccessor(uvs, vertexCount);
            texCoordPatchSpans.add(new TexCoordPatchSpan(uvRes.byteOffset(), vertexCount, false));

            int colorAcc = allWhite ? -1 : writeVec3LinearColorAccessor(colors, vertexCount);
            int idxAcc = writeIndexAccessor(indices, vertexCount);

            totalVertices += vertexCount;
            totalFaces += indices.length / 3;
            return buildPrimitive(materialIndex, posAcc, normAcc, uvRes.accessorIndex(), colorAcc, idxAcc);
        }

        // Split into deduplicated non-overlay vertices first, followed by deduplicated/baked overlay triangles.
        float[] srcPos = batch.positions();
        float[] srcNorm = batch.normals();
        float[] srcUv = batch.textureCoordinates();
        float[] srcOvUv = batch.overlayTextureCoordinates();

        int srcVertCount = batch.vertexCount();
        int[] remap = new int[srcVertCount];
        Arrays.fill(remap, -1);

        FloatBuilder outPos = new FloatBuilder(srcVertCount * 3);
        FloatBuilder outNorm = new FloatBuilder(srcVertCount * 3);
        FloatBuilder outUv = new FloatBuilder(srcVertCount * 2);
        IntBuilder outColors = new IntBuilder(srcVertCount);
        IntBuilder outIndices = new IntBuilder(indices.length);

        boolean allWhite = true;
        for (int i = 0; i < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            if (overlayRgb[i0] >= 0) {
                continue;
            }
            int[] tri = {i0, i1, i2};
            for (int oldIdx : tri) {
                int mapped = remap[oldIdx];
                if (mapped < 0) {
                    mapped = outColors.size();
                    remap[oldIdx] = mapped;
                    int p3 = oldIdx * 3;
                    int p2 = oldIdx * 2;
                    outPos.add3(srcPos[p3], srcPos[p3 + 1], srcPos[p3 + 2]);
                    outNorm.add3(srcNorm[p3], srcNorm[p3 + 1], srcNorm[p3 + 2]);
                    outUv.add2(srcUv[p2], srcUv[p2 + 1]);
                    int c = batch.vertexColor(oldIdx);
                    outColors.add(c);
                    if (c != 0xFFFFFF) {
                        allWhite = false;
                    }
                }
                outIndices.add(mapped);
            }
        }

        int normalVertCount = outColors.size();
        for (int i = 0; i < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            if (overlayRgb[i0] < 0) {
                continue;
            }

            float u0 = srcUv[i0 * 2], v0 = srcUv[i0 * 2 + 1];
            float u1 = srcUv[i1 * 2], v1 = srcUv[i1 * 2 + 1];
            float u2 = srcUv[i2 * 2], v2 = srcUv[i2 * 2 + 1];
            ExportTileCompositor.Rect baseRect = ExportTileCompositor.pixelRect(
                    u0, v0, u1, v1, u2, v2, sourceW, sourceH);
            int baseRgb = batch.vertexColor(i0);

            float minU = (float) baseRect.x0() / sourceW;
            float maxU = (float) baseRect.x1() / sourceW;
            float minV = (float) baseRect.y0() / sourceH;
            float maxV = (float) baseRect.y1() / sourceH;

            float lu0 = ExportTileCompositor.normalizeCoord(u0, minU, maxU);
            float lv0 = ExportTileCompositor.normalizeCoord(v0, minV, maxV);
            float lu1 = ExportTileCompositor.normalizeCoord(u1, minU, maxU);
            float lv1 = ExportTileCompositor.normalizeCoord(v1, minV, maxV);
            float lu2 = ExportTileCompositor.normalizeCoord(u2, minU, maxU);
            float lv2 = ExportTileCompositor.normalizeCoord(v2, minV, maxV);

            float ou0 = srcOvUv[i0 * 2], ov0 = srcOvUv[i0 * 2 + 1];
            float ou1 = srcOvUv[i1 * 2], ov1 = srcOvUv[i1 * 2 + 1];
            float ou2 = srcOvUv[i2 * 2], ov2 = srcOvUv[i2 * 2 + 1];
            ExportTileCompositor.Rect overlayRect = ExportTileCompositor.pixelRect(
                    ou0, ov0, ou1, ov1, ou2, ov2, sourceW, sourceH);
            int ovRgb = overlayRgb[i0];

            float ominU = (float) overlayRect.x0() / sourceW;
            float omaxU = (float) overlayRect.x1() / sourceW;
            float ominV = (float) overlayRect.y0() / sourceH;
            float omaxV = (float) overlayRect.y1() / sourceH;
            ExportTileCompositor.OverlayMapping mapping = ExportTileCompositor.OverlayMapping.fromTriangles(
                    lu0, lv0, lu1, lv1, lu2, lv2,
                    ExportTileCompositor.normalizeCoord(ou0, ominU, omaxU),
                    ExportTileCompositor.normalizeCoord(ov0, ominV, omaxV),
                    ExportTileCompositor.normalizeCoord(ou1, ominU, omaxU),
                    ExportTileCompositor.normalizeCoord(ov1, ominV, omaxV),
                    ExportTileCompositor.normalizeCoord(ou2, ominU, omaxU),
                    ExportTileCompositor.normalizeCoord(ov2, ominV, omaxV));

            OverlayTileKey key = new OverlayTileKey(
                    baseRect.x0(), baseRect.y0(), baseRect.x1(), baseRect.y1(), baseRgb,
                    overlayRect.x0(), overlayRect.y0(), overlayRect.x1(), overlayRect.y1(), ovRgb,
                    mapping);
            OverlayTileEntry tile = overlayExtension.bakeOrReuse(key, sourcePixels, sourceW);

            float[] lus = {lu0, lu1, lu2};
            float[] lvs = {lv0, lv1, lv2};
            int[] verts = {i0, i1, i2};
            for (int k = 0; k < 3; k++) {
                int oldIdx = verts[k];
                int newIdx = outColors.size();
                int p3 = oldIdx * 3;
                outPos.add3(srcPos[p3], srcPos[p3 + 1], srcPos[p3 + 2]);
                outNorm.add3(srcNorm[p3], srcNorm[p3 + 1], srcNorm[p3 + 2]);
                // Temporarily store pixel coordinates (x, sourceH + relY) for O(1) patch once final atlas size is known.
                outUv.add2(tile.relX() + lus[k] * tile.width(), sourceH + tile.relY() + lvs[k] * tile.height());
                outColors.add(0xFFFFFF);
                outIndices.add(newIdx);
            }
        }

        int totalVertCount = outColors.size();
        int overlayVertCount = totalVertCount - normalVertCount;
        int posAcc = writeVec3PositionAccessor(outPos.array(), totalVertCount);
        int normAcc = writeVec3NormalAccessor(outNorm.array(), totalVertCount);
        TexCoordAccessorResult uvRes = writeVec2TexCoordAccessor(outUv.array(), totalVertCount);
        if (normalVertCount > 0) {
            texCoordPatchSpans.add(new TexCoordPatchSpan(uvRes.byteOffset(), normalVertCount, false));
        }
        if (overlayVertCount > 0) {
            texCoordPatchSpans.add(new TexCoordPatchSpan(
                    uvRes.byteOffset() + (long) normalVertCount * 8L,
                    overlayVertCount,
                    true));
        }
        int colorAcc = allWhite ? -1 : writeVec3LinearColorAccessor(outColors.array(), totalVertCount);
        int[] finalIndices = outIndices.array();
        int idxAcc = writeIndexAccessor(finalIndices, totalVertCount);

        totalVertices += totalVertCount;
        totalFaces += finalIndices.length / 3;
        return buildPrimitive(materialIndex, posAcc, normAcc, uvRes.accessorIndex(), colorAcc, idxAcc);
    }

    private void writeSeparateTextureBatch(MeshBatch batch, List<Map<String, Object>> primitives) throws IOException {
        float[] srcPos = batch.positions();
        float[] srcNorm = batch.normals();
        float[] srcUv = batch.textureCoordinates();
        int[] indices = batch.indices();
        boolean hasOverlays = batch.hasOverlays();
        float[] srcOvUv = hasOverlays ? batch.overlayTextureCoordinates() : null;
        int[] overlayRgb = hasOverlays ? batch.overlayRgb() : null;
        int alphaMilli = Math.round(batch.alpha() * 1000.0f);

        Map<Integer, SeparatePrimitiveBuilder> buckets = new LinkedHashMap<>();

        for (int i = 0; i < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];

            float u0 = srcUv[i0 * 2], v0 = srcUv[i0 * 2 + 1];
            float u1 = srcUv[i1 * 2], v1 = srcUv[i1 * 2 + 1];
            float u2 = srcUv[i2 * 2], v2 = srcUv[i2 * 2 + 1];

            ExportTileCompositor.Rect baseRect = ExportTileCompositor.pixelRect(
                    u0, v0, u1, v1, u2, v2, sourceW, sourceH);

            if (hasOverlays && overlayRgb[i0] >= 0) {
                int baseRgb = batch.vertexColor(i0);
                float minU = (float) baseRect.x0() / sourceW;
                float maxU = (float) baseRect.x1() / sourceW;
                float minV = (float) baseRect.y0() / sourceH;
                float maxV = (float) baseRect.y1() / sourceH;

                float lu0 = ExportTileCompositor.normalizeCoord(u0, minU, maxU);
                float lv0 = ExportTileCompositor.normalizeCoord(v0, minV, maxV);
                float lu1 = ExportTileCompositor.normalizeCoord(u1, minU, maxU);
                float lv1 = ExportTileCompositor.normalizeCoord(v1, minV, maxV);
                float lu2 = ExportTileCompositor.normalizeCoord(u2, minU, maxU);
                float lv2 = ExportTileCompositor.normalizeCoord(v2, minV, maxV);

                float ou0 = srcOvUv[i0 * 2], ov0 = srcOvUv[i0 * 2 + 1];
                float ou1 = srcOvUv[i1 * 2], ov1 = srcOvUv[i1 * 2 + 1];
                float ou2 = srcOvUv[i2 * 2], ov2 = srcOvUv[i2 * 2 + 1];
                ExportTileCompositor.Rect overlayRect = ExportTileCompositor.pixelRect(
                        ou0, ov0, ou1, ov1, ou2, ov2, sourceW, sourceH);
                int ovRgb = overlayRgb[i0];

                float ominU = (float) overlayRect.x0() / sourceW;
                float omaxU = (float) overlayRect.x1() / sourceW;
                float ominV = (float) overlayRect.y0() / sourceH;
                float omaxV = (float) overlayRect.y1() / sourceH;
                ExportTileCompositor.OverlayMapping mapping = ExportTileCompositor.OverlayMapping.fromTriangles(
                        lu0, lv0, lu1, lv1, lu2, lv2,
                        ExportTileCompositor.normalizeCoord(ou0, ominU, omaxU),
                        ExportTileCompositor.normalizeCoord(ov0, ominV, omaxV),
                        ExportTileCompositor.normalizeCoord(ou1, ominU, omaxU),
                        ExportTileCompositor.normalizeCoord(ov1, ominV, omaxV),
                        ExportTileCompositor.normalizeCoord(ou2, ominU, omaxU),
                        ExportTileCompositor.normalizeCoord(ov2, ominV, omaxV));

                OverlayTileKey key = new OverlayTileKey(
                        baseRect.x0(), baseRect.y0(), baseRect.x1(), baseRect.y1(), baseRgb,
                        overlayRect.x0(), overlayRect.y0(), overlayRect.x1(), overlayRect.y1(), ovRgb,
                        mapping);
                int texIdx = separateTextures.registerOverlay(key, sourcePixels, sourceW);
                SeparatePrimitiveBuilder builder = buckets.computeIfAbsent(
                        texIdx, k -> new SeparatePrimitiveBuilder(batch.vertexCount()));
                builder.addUnsharedTriangle(
                        srcPos, srcNorm,
                        i0, lu0, lv0,
                        i1, lu1, lv1,
                        i2, lu2, lv2);
            } else {
                int centerX = (baseRect.x0() + baseRect.x1()) / 2;
                int centerY = (baseRect.y0() + baseRect.y1()) / 2;
                Optional<TextureAtlas.TileEntry> entryOpt = sourceAtlas.findEntryAtPixel(centerX, centerY);
                if (entryOpt.isEmpty()) {
                    entryOpt = sourceAtlas.findEntryAtPixel(baseRect.x0(), baseRect.y0());
                }

                int texIdx;
                float minU;
                float maxU;
                float minV;
                float maxV;
                if (entryOpt.isPresent()) {
                    TextureAtlas.TileEntry entry = entryOpt.get();
                    TextureAtlas.Tile tile = entry.tile();
                    texIdx = separateTextures.registerTileEntry(entry, sourceAtlas);
                    minU = (float) tile.x() / sourceW;
                    maxU = (float) (tile.x() + tile.width()) / sourceW;
                    minV = (float) tile.y() / sourceH;
                    maxV = (float) (tile.y() + tile.height()) / sourceH;
                } else {
                    texIdx = separateTextures.registerFallbackRect(baseRect, sourcePixels, sourceW);
                    minU = (float) baseRect.x0() / sourceW;
                    maxU = (float) baseRect.x1() / sourceW;
                    minV = (float) baseRect.y0() / sourceH;
                    maxV = (float) baseRect.y1() / sourceH;
                }

                float lu0 = ExportTileCompositor.normalizeCoord(u0, minU, maxU);
                float lv0 = ExportTileCompositor.normalizeCoord(v0, minV, maxV);
                float lu1 = ExportTileCompositor.normalizeCoord(u1, minU, maxU);
                float lv1 = ExportTileCompositor.normalizeCoord(v1, minV, maxV);
                float lu2 = ExportTileCompositor.normalizeCoord(u2, minU, maxU);
                float lv2 = ExportTileCompositor.normalizeCoord(v2, minV, maxV);

                SeparatePrimitiveBuilder builder = buckets.computeIfAbsent(
                        texIdx, k -> new SeparatePrimitiveBuilder(batch.vertexCount()));
                builder.addIndexedVertex(i0, srcPos, srcNorm, lu0, lv0, batch.vertexColor(i0));
                builder.addIndexedVertex(i1, srcPos, srcNorm, lu1, lv1, batch.vertexColor(i1));
                builder.addIndexedVertex(i2, srcPos, srcNorm, lu2, lv2, batch.vertexColor(i2));
            }
        }

        for (Map.Entry<Integer, SeparatePrimitiveBuilder> bucket : buckets.entrySet()) {
            int texIdx = bucket.getKey();
            SeparatePrimitiveBuilder pb = bucket.getValue();
            if (pb.vertexCount() == 0 || pb.indexCount() == 0) {
                continue;
            }
            int materialIndex = registerMaterial(materialKeyForBatch(
                    true, texIdx, batch, 0xFFFFFF, alphaMilli));
            int vertCount = pb.vertexCount();
            int posAcc = writeVec3PositionAccessor(pb.positions.array(), vertCount);
            int normAcc = writeVec3NormalAccessor(pb.normals.array(), vertCount);
            TexCoordAccessorResult uvRes = writeVec2TexCoordAccessor(pb.uvs.array(), vertCount);
            int colorAcc = pb.allWhite ? -1 : writeVec3LinearColorAccessor(pb.colors.array(), vertCount);
            int[] primIndices = pb.indices.array();
            int idxAcc = writeIndexAccessor(primIndices, vertCount);

            totalVertices += vertCount;
            totalFaces += primIndices.length / 3;
            primitives.add(buildPrimitive(materialIndex, posAcc, normAcc, uvRes.accessorIndex(), colorAcc, idxAcc));
        }
    }

    private static boolean isUniformColor(MeshBatch batch) {
        if (!batch.hasVertexColors()) {
            return true;
        }
        int first = batch.vertexColor(0);
        int count = batch.vertexCount();
        for (int i = 1; i < count; i++) {
            if (batch.vertexColor(i) != first) {
                return false;
            }
        }
        return true;
    }

    private MaterialKey materialKeyForBatch(
            boolean textured,
            int textureIndex,
            MeshBatch batch,
            int rgb,
            int alphaMilli) {
        if (options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR) {
            int effectiveEmission = options.emissiveStrength() > 0.0 ? batch.emissionLevel() : 0;
            // ENHANCED_PBR relies on physically based lighting rather than KHR_materials_unlit;
            // normalizing shaded=true avoids glowing foliage/water in dark renders and prevents duplicate materials.
            return new MaterialKey(
                    textured,
                    textureIndex,
                    batch.layer(),
                    rgb,
                    alphaMilli,
                    true,
                    effectiveEmission,
                    Math.round(batch.metallicFactor() * 1000.0f),
                    Math.round(batch.roughnessFactor() * 1000.0f));
        }
        return new MaterialKey(
                textured,
                textureIndex,
                batch.layer(),
                rgb,
                alphaMilli,
                batch.shaded(),
                0,
                0,
                1000);
    }

    private boolean isEmissiveMaterial(MaterialKey key) {
        return options.materialProfile() == ExportMaterialProfile.ENHANCED_PBR
                && key.emissionLevel() > 0
                && options.emissiveStrength() > 0.0;
    }

    private int registerMaterial(MaterialKey key) {
        Integer existing = materialIndices.get(key);
        if (existing != null) {
            return existing;
        }
        int index = materials.size();
        materialIndices.put(key, index);
        materials.add(new MaterialSpec(key));
        if (isEmissiveMaterial(key)) {
            emissiveMaterialCount++;
            if (options.emissiveStrength() != 1.0) {
                usesEmissiveStrengthExtension = true;
            }
        } else if (!key.shaded()) {
            usesUnlitExtension = true;
        }
        return index;
    }

    private Map<String, Object> buildPrimitive(
            int materialIndex,
            int posAccessor,
            int normalAccessor,
            int texCoordAccessor,
            int colorAccessor,
            int indexAccessor) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("POSITION", posAccessor);
        attributes.put("NORMAL", normalAccessor);
        if (texCoordAccessor >= 0) {
            attributes.put("TEXCOORD_0", texCoordAccessor);
        }
        if (colorAccessor >= 0) {
            attributes.put("COLOR_0", colorAccessor);
        }
        Map<String, Object> primitive = new LinkedHashMap<>();
        primitive.put("attributes", attributes);
        primitive.put("indices", indexAccessor);
        primitive.put("material", materialIndex);
        return primitive;
    }

    private int writeVec3PositionAccessor(float[] positions, int vertexCount) throws IOException {
        long byteOffset = alignForBufferView();
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < vertexCount; i++) {
            int base = i * 3;
            float x = normalizeZero(positions[base]);
            float y = normalizeZero(positions[base + 1]);
            float z = normalizeZero(positions[base + 2]);
            requireFiniteVec3("position", x, y, z);
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            writeFloat(x);
            writeFloat(y);
            writeFloat(z);
        }
        long byteLength = (long) vertexCount * 12L;
        int bv = addBufferView(byteOffset, byteLength, TARGET_ARRAY_BUFFER);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", vertexCount);
        acc.put("type", "VEC3");
        acc.put("min", List.of((double) normalizeZero(minX), (double) normalizeZero(minY), (double) normalizeZero(minZ)));
        acc.put("max", List.of((double) normalizeZero(maxX), (double) normalizeZero(maxY), (double) normalizeZero(maxZ)));
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private int writeVec3NormalAccessor(float[] normals, int vertexCount) throws IOException {
        long byteOffset = alignForBufferView();
        for (int i = 0; i < vertexCount; i++) {
            int base = i * 3;
            float nx = normals[base];
            float ny = normals[base + 1];
            float nz = normals[base + 2];
            double lenSq = (double) nx * nx + (double) ny * ny + (double) nz * nz;
            if (!Double.isFinite(lenSq) || lenSq < 1e-12) {
                nx = 0.0f;
                ny = 1.0f;
                nz = 0.0f;
            } else if (Math.abs(lenSq - 1.0) > 1e-6) {
                double invLen = 1.0 / Math.sqrt(lenSq);
                nx = (float) (nx * invLen);
                ny = (float) (ny * invLen);
                nz = (float) (nz * invLen);
            }
            writeFloat(normalizeZero(nx));
            writeFloat(normalizeZero(ny));
            writeFloat(normalizeZero(nz));
        }
        long byteLength = (long) vertexCount * 12L;
        int bv = addBufferView(byteOffset, byteLength, TARGET_ARRAY_BUFFER);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", vertexCount);
        acc.put("type", "VEC3");
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private TexCoordAccessorResult writeVec2TexCoordAccessor(float[] uvs, int vertexCount) throws IOException {
        long byteOffset = alignForBufferView();
        for (int i = 0; i < vertexCount; i++) {
            int base = i * 2;
            float u = normalizeZero(uvs[base]);
            float v = normalizeZero(uvs[base + 1]);
            if (!Float.isFinite(u) || !Float.isFinite(v)) {
                throw new IOException("Non-finite glTF TEXCOORD_0 value: (" + u + ", " + v + ")");
            }
            writeFloat(u);
            writeFloat(v);
        }
        long byteLength = (long) vertexCount * 8L;
        int bv = addBufferView(byteOffset, byteLength, TARGET_ARRAY_BUFFER);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", vertexCount);
        acc.put("type", "VEC2");
        accessors.add(acc);
        return new TexCoordAccessorResult(accessors.size() - 1, byteOffset);
    }

    private int writeVec3LinearColorAccessor(int[] srgbColors, int vertexCount) throws IOException {
        long byteOffset = alignForBufferView();
        for (int i = 0; i < vertexCount; i++) {
            int rgb = srgbColors[i];
            writeFloat(SRGB_TO_LINEAR[(rgb >>> 16) & 0xFF]);
            writeFloat(SRGB_TO_LINEAR[(rgb >>> 8) & 0xFF]);
            writeFloat(SRGB_TO_LINEAR[rgb & 0xFF]);
        }
        long byteLength = (long) vertexCount * 12L;
        int bv = addBufferView(byteOffset, byteLength, TARGET_ARRAY_BUFFER);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", vertexCount);
        acc.put("type", "VEC3");
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private int writeIndexAccessor(int[] indices, int vertexCount) throws IOException {
        long byteOffset = alignForBufferView();
        boolean useShort = vertexCount <= 65535;
        if (useShort) {
            for (int idx : indices) {
                writeShort((short) idx);
            }
        } else {
            for (int idx : indices) {
                writeInt(idx);
            }
        }
        long byteLength = (long) indices.length * (useShort ? 2L : 4L);
        int bv = addBufferView(byteOffset, byteLength, TARGET_ELEMENT_ARRAY_BUFFER);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", useShort ? COMPONENT_UNSIGNED_SHORT : COMPONENT_UNSIGNED_INT);
        acc.put("count", indices.length);
        acc.put("type", "SCALAR");
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private int writeInstanceTranslationAccessor(float[] translations, int instanceCount) throws IOException {
        long byteOffset = alignForBufferView();
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < instanceCount; i++) {
            int base = i * 3;
            float x = normalizeZero(translations[base]);
            float y = normalizeZero(translations[base + 1]);
            float z = normalizeZero(translations[base + 2]);
            requireFiniteVec3("instance translation", x, y, z);
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            writeFloat(x);
            writeFloat(y);
            writeFloat(z);
        }
        long byteLength = (long) instanceCount * 12L;
        // Instance attribute bufferViews for EXT_mesh_gpu_instancing must omit target.
        int bv = addBufferView(byteOffset, byteLength, -1);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", instanceCount);
        acc.put("type", "VEC3");
        acc.put("min", List.of((double) normalizeZero(minX), (double) normalizeZero(minY), (double) normalizeZero(minZ)));
        acc.put("max", List.of((double) normalizeZero(maxX), (double) normalizeZero(maxY), (double) normalizeZero(maxZ)));
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private int writeInstanceLinearColorAccessor(int[] srgbColors, int instanceCount) throws IOException {
        long byteOffset = alignForBufferView();
        for (int i = 0; i < instanceCount; i++) {
            int rgb = srgbColors[i];
            writeFloat(SRGB_TO_LINEAR[(rgb >>> 16) & 0xFF]);
            writeFloat(SRGB_TO_LINEAR[(rgb >>> 8) & 0xFF]);
            writeFloat(SRGB_TO_LINEAR[rgb & 0xFF]);
        }
        long byteLength = (long) instanceCount * 12L;
        // Instance attribute bufferViews for EXT_mesh_gpu_instancing must omit target.
        int bv = addBufferView(byteOffset, byteLength, -1);

        Map<String, Object> acc = new LinkedHashMap<>();
        acc.put("bufferView", bv);
        acc.put("componentType", COMPONENT_FLOAT);
        acc.put("count", instanceCount);
        acc.put("type", "VEC3");
        accessors.add(acc);
        return accessors.size() - 1;
    }

    private int appendRawBufferView(byte[] bytes) throws IOException {
        long byteOffset = alignForBufferView();
        writeBytes(bytes);
        return addBufferView(byteOffset, bytes.length, -1);
    }

    private int addBufferView(long byteOffset, long byteLength, int target) {
        Map<String, Object> bv = new LinkedHashMap<>();
        bv.put("buffer", 0);
        bv.put("byteOffset", byteOffset);
        bv.put("byteLength", byteLength);
        if (target >= 0) {
            bv.put("target", target);
        }
        bufferViews.add(bv);
        return bufferViews.size() - 1;
    }

    private void patchBakedAtlasTexCoords(CancellationSignal cancellation) throws IOException {
        int exportW = overlayExtension.exportWidth();
        int exportH = overlayExtension.exportHeight();
        if (exportW == sourceW && exportH == sourceH) {
            return;
        }
        double scaleBaseU = (double) sourceW / exportW;
        double scaleBaseV = (double) sourceH / exportH;
        double invExportW = 1.0 / exportW;
        double invExportH = 1.0 / exportH;

        ByteBuffer patchBuf = ByteBuffer.allocate(IO_BUFFER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        long endPosition = binaryChannel.position();
        for (TexCoordPatchSpan span : texCoordPatchSpans) {
            checkCancelled(cancellation);
            long remainingBytes = (long) span.vertexCount() * 8L;
            long cursor = span.byteOffset();
            while (remainingBytes > 0) {
                int chunkBytes = (int) Math.min(remainingBytes, (long) (IO_BUFFER_BYTES / 8) * 8L);
                patchBuf.clear().limit(chunkBytes);
                readFully(binaryChannel, patchBuf, cursor);
                patchBuf.flip();
                for (int off = 0; off < chunkBytes; off += 8) {
                    float u = patchBuf.getFloat(off);
                    float v = patchBuf.getFloat(off + 4);
                    if (span.overlayPixels()) {
                        patchBuf.putFloat(off, (float) (u * invExportW));
                        patchBuf.putFloat(off + 4, (float) (v * invExportH));
                    } else {
                        patchBuf.putFloat(off, (float) (u * scaleBaseU));
                        patchBuf.putFloat(off + 4, (float) (v * scaleBaseV));
                    }
                }
                patchBuf.rewind();
                writeFully(binaryChannel, patchBuf, cursor);
                cursor += chunkBytes;
                remainingBytes -= chunkBytes;
            }
        }
        binaryChannel.position(endPosition);
    }

    private List<TextureAssetSpec> prepareTextureAssets() throws IOException {
        boolean needsAtlas = materials.stream().anyMatch(m -> m.key().textured());
        if (!needsAtlas) {
            return List.of();
        }
        if (options.textureMode() == ExportTextureMode.BAKED_ATLAS) {
            BufferedImage image = overlayExtension.buildAtlasImage(sourcePixels);
            return List.of(new TextureAssetSpec(safeName + "_atlas.png", image));
        }
        return separateTextures.assets();
    }

    private Map<String, Object> buildGltfJson(
            ExportSceneSummary summary,
            ExportMetadataWriter.OriginOffset originOffset,
            long paddedBinLength,
            List<Map<String, Object>> samplers,
            List<Map<String, Object>> images,
            List<Map<String, Object>> textures) {
        Map<String, Object> root = new LinkedHashMap<>();

        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("version", "2.0");
        asset.put("generator", "MC-World-Explorer-SDK " + WorldExplorerSdk.version());
        root.put("asset", asset);

        if (usesGpuInstancingExtension || usesEmissiveStrengthExtension || usesUnlitExtension) {
            List<String> extensionsUsed = new ArrayList<>(3);
            if (usesGpuInstancingExtension) {
                extensionsUsed.add("EXT_mesh_gpu_instancing");
            }
            if (usesEmissiveStrengthExtension) {
                extensionsUsed.add("KHR_materials_emissive_strength");
            }
            if (usesUnlitExtension) {
                extensionsUsed.add("KHR_materials_unlit");
            }
            root.put("extensionsUsed", extensionsUsed);
        }

        root.put("scene", 0);
        Map<String, Object> sceneObj = new LinkedHashMap<>();
        List<Map<String, Object>> nodes;
        if (!blockNodeGroups.isEmpty()) {
            int totalNodes = blockNodeGroups.size();
            for (BlockGroupRecord group : blockNodeGroups) {
                totalNodes += group.children().size();
            }
            nodes = new ArrayList<>(totalNodes);
            List<Integer> rootNodeIndices = new ArrayList<>(blockNodeGroups.size());
            long anchorX = summary.anchorWorldX();
            long anchorZ = summary.anchorWorldZ();
            long snapMinY = Double.isFinite(summary.bounds().minY())
                    ? (long) Math.floor(summary.bounds().minY())
                    : 0L;
            double[] groupBaseTrans;
            long childShiftX;
            long childShiftZ;
            switch (options.originMode()) {
                case CENTERED -> {
                    long snapCenterX = Double.isFinite(summary.bounds().centerX())
                            ? Math.round(summary.bounds().centerX())
                            : 0L;
                    long snapCenterZ = Double.isFinite(summary.bounds().centerZ())
                            ? Math.round(summary.bounds().centerZ())
                            : 0L;
                    groupBaseTrans = new double[]{0.0, 0.0, 0.0};
                    childShiftX = -snapCenterX;
                    childShiftZ = -snapCenterZ;
                }
                case ANCHOR -> {
                    groupBaseTrans = new double[]{0.0, normalizeZeroDouble((double) snapMinY), 0.0};
                    childShiftX = 0L;
                    childShiftZ = 0L;
                }
                case WORLD -> {
                    groupBaseTrans = new double[]{
                            normalizeZeroDouble((double) anchorX),
                            normalizeZeroDouble((double) snapMinY),
                            normalizeZeroDouble((double) anchorZ)
                    };
                    childShiftX = 0L;
                    childShiftZ = 0L;
                }
                default -> throw new IllegalStateException("Unexpected originMode: " + options.originMode());
            }
            boolean hasBaseTrans = isNonZeroTranslation(groupBaseTrans);
            List<Double> baseTransList = hasBaseTrans
                    ? List.of(groupBaseTrans[0], groupBaseTrans[1], groupBaseTrans[2])
                    : null;

            for (BlockGroupRecord group : blockNodeGroups) {
                int groupNodeIdx = nodes.size();
                rootNodeIndices.add(groupNodeIdx);

                List<Integer> childIndices = new ArrayList<>(group.children().size());
                Map<String, Object> groupNode = new LinkedHashMap<>();
                groupNode.put("name", group.name());
                if (hasBaseTrans) {
                    groupNode.put("translation", baseTransList);
                }
                groupNode.put("children", childIndices);
                Map<String, Object> groupExtras = new LinkedHashMap<>();
                groupExtras.put("blockId", group.blockId());
                groupExtras.put("blockCount", group.blockCount());
                groupNode.put("extras", groupExtras);
                nodes.add(groupNode);

                for (BlockNodeChild child : group.children()) {
                    int childIdx = nodes.size();
                    childIndices.add(childIdx);

                    Map<String, Object> childNode = new LinkedHashMap<>();
                    childNode.put("name", child.name());
                    childNode.put("mesh", child.meshIndex());
                    double lx = normalizeZeroDouble((double) ((child.worldX() - anchorX) + childShiftX));
                    double ly = normalizeZeroDouble((double) (child.y() - snapMinY));
                    double lz = normalizeZeroDouble((double) ((child.worldZ() - anchorZ) + childShiftZ));
                    if (lx != 0.0 || ly != 0.0 || lz != 0.0) {
                        childNode.put("translation", List.of(lx, ly, lz));
                    }
                    Map<String, Object> childExtras = new LinkedHashMap<>();
                    childExtras.put("blockId", child.blockId());
                    if (child.cleanProperties() != null && !child.cleanProperties().isEmpty()) {
                        childExtras.put("properties", child.cleanProperties());
                    }
                    childExtras.put("worldPosition", List.of(child.worldX(), child.y(), child.worldZ()));
                    if (child.biomeTintHex() != null) {
                        childExtras.put("biomeTintHex", child.biomeTintHex());
                    }
                    childNode.put("extras", childExtras);
                    nodes.add(childNode);
                }
            }
            sceneObj.put("nodes", rootNodeIndices);
        } else if (!blockTypeNodes.isEmpty()) {
            nodes = new ArrayList<>(blockTypeNodes.size());
            List<Integer> rootNodeIndices = new ArrayList<>(blockTypeNodes.size());
            double[] baseTrans = computeAnchorBaseTranslation(summary, options.originMode());
            boolean hasBaseTrans = isNonZeroTranslation(baseTrans);
            List<Double> baseTransList = hasBaseTrans
                    ? List.of(baseTrans[0], baseTrans[1], baseTrans[2])
                    : null;
            for (int i = 0; i < blockTypeNodes.size(); i++) {
                BlockTypeNodeRecord rec = blockTypeNodes.get(i);
                rootNodeIndices.add(i);
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("name", rec.name());
                node.put("mesh", rec.meshIndex());
                if (hasBaseTrans) {
                    node.put("translation", baseTransList);
                }
                Map<String, Object> extras = new LinkedHashMap<>();
                extras.put("blockId", rec.blockId());
                extras.put("blockCount", rec.blockCount());
                node.put("extras", extras);
                nodes.add(node);
            }
            sceneObj.put("nodes", rootNodeIndices);
        } else if (!instancedNodes.isEmpty()) {
            nodes = new ArrayList<>(instancedNodes.size());
            List<Integer> rootNodeIndices = new ArrayList<>(instancedNodes.size());
            double[] baseTrans = computeAnchorBaseTranslation(summary, options.originMode());
            boolean hasTranslation = isNonZeroTranslation(baseTrans);
            List<Double> transList = hasTranslation
                    ? List.of(baseTrans[0], baseTrans[1], baseTrans[2])
                    : null;
            for (int i = 0; i < instancedNodes.size(); i++) {
                InstancedNodeRecord rec = instancedNodes.get(i);
                rootNodeIndices.add(i);
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("name", rec.name());
                node.put("mesh", rec.meshIndex());
                if (hasTranslation) {
                    node.put("translation", transList);
                }
                Map<String, Object> instancingAttrs = new LinkedHashMap<>();
                instancingAttrs.put("TRANSLATION", rec.translationAccessorIndex());
                instancingAttrs.put("_MCWE_BIOME_RGB", rec.biomeRgbAccessorIndex());
                Map<String, Object> instancingExt = new LinkedHashMap<>();
                instancingExt.put("attributes", instancingAttrs);
                Map<String, Object> extensions = new LinkedHashMap<>();
                extensions.put("EXT_mesh_gpu_instancing", instancingExt);
                node.put("extensions", extensions);
                node.put("extras", rec.extras());
                nodes.add(node);
            }
            sceneObj.put("nodes", rootNodeIndices);
        } else if (!chunkNodes.isEmpty()) {
            nodes = new ArrayList<>(chunkNodes.size());
            List<Integer> rootNodeIndices = new ArrayList<>(chunkNodes.size());
            for (int i = 0; i < chunkNodes.size(); i++) {
                ChunkNodeRecord rec = chunkNodes.get(i);
                rootNodeIndices.add(i);
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("name", rec.name());
                node.put("mesh", rec.meshIndex());

                double[] trans = computeChunkTranslation(rec, summary, options.originMode());
                if (isNonZeroTranslation(trans)) {
                    node.put("translation", List.of(trans[0], trans[1], trans[2]));
                }
                nodes.add(node);
            }
            sceneObj.put("nodes", rootNodeIndices);
        } else {
            nodes = List.of();
        }
        root.put("scenes", List.of(sceneObj));
        if (!nodes.isEmpty()) {
            root.put("nodes", nodes);
        }
        if (!meshes.isEmpty()) {
            root.put("meshes", meshes);
        }

        if (!materials.isEmpty()) {
            List<Map<String, Object>> matList = new ArrayList<>(materials.size());
            for (MaterialSpec spec : materials) {
                matList.add(buildMaterialJson(spec.key()));
            }
            root.put("materials", matList);
        }
        if (!textures.isEmpty()) {
            root.put("textures", textures);
        }
        if (!images.isEmpty()) {
            root.put("images", images);
        }
        if (!samplers.isEmpty()) {
            root.put("samplers", samplers);
        }
        if (!accessors.isEmpty()) {
            root.put("accessors", accessors);
        }
        if (!bufferViews.isEmpty()) {
            root.put("bufferViews", bufferViews);
        }
        if (paddedBinLength > 0) {
            Map<String, Object> buffer = new LinkedHashMap<>();
            if (format == SceneExportFormat.GLTF) {
                buffer.put("uri", safeName + ".bin");
            }
            buffer.put("byteLength", paddedBinLength);
            root.put("buffers", List.of(buffer));
        }

        return root;
    }

    private Map<String, Object> buildMaterialJson(MaterialKey key) {
        Map<String, Object> mat = new LinkedHashMap<>();
        mat.put("name", key.materialName());

        Map<String, Object> pbr = new LinkedHashMap<>();
        double alpha = key.alphaMilli() / 1000.0;
        double baseR = 1.0;
        double baseG = 1.0;
        double baseB = 1.0;
        if (key.textured()) {
            pbr.put("baseColorFactor", List.of(1.0, 1.0, 1.0, alpha));
            Map<String, Object> baseColorTex = new LinkedHashMap<>();
            baseColorTex.put("index", key.textureIndex());
            pbr.put("baseColorTexture", baseColorTex);
        } else {
            baseR = SRGB_TO_LINEAR[(key.rgb() >>> 16) & 0xFF];
            baseG = SRGB_TO_LINEAR[(key.rgb() >>> 8) & 0xFF];
            baseB = SRGB_TO_LINEAR[key.rgb() & 0xFF];
            pbr.put("baseColorFactor", List.of(baseR, baseG, baseB, alpha));
        }
        pbr.put("metallicFactor", key.metallicMilli() / 1000.0);
        pbr.put("roughnessFactor", key.roughnessMilli() / 1000.0);
        mat.put("pbrMetallicRoughness", pbr);

        switch (key.layer()) {
            case OPAQUE, FALLBACK -> {
                mat.put("alphaMode", "OPAQUE");
                mat.put("doubleSided", false);
            }
            case CUTOUT -> {
                mat.put("alphaMode", "MASK");
                mat.put("alphaCutoff", 0.5);
                mat.put("doubleSided", true);
            }
            case TRANSLUCENT, FLUID -> {
                mat.put("alphaMode", "BLEND");
                mat.put("doubleSided", true);
            }
        }

        if (isEmissiveMaterial(key)) {
            double ratio = key.emissionLevel() / 15.0;
            if (key.textured()) {
                mat.put("emissiveFactor", List.of(ratio, ratio, ratio));
                Map<String, Object> emissiveTex = new LinkedHashMap<>();
                emissiveTex.put("index", key.textureIndex());
                mat.put("emissiveTexture", emissiveTex);
            } else {
                mat.put("emissiveFactor", List.of(baseR * ratio, baseG * ratio, baseB * ratio));
            }
            if (options.emissiveStrength() != 1.0) {
                Map<String, Object> emissiveStrengthExt = new LinkedHashMap<>();
                emissiveStrengthExt.put("emissiveStrength", options.emissiveStrength());
                Map<String, Object> extensions = new LinkedHashMap<>();
                extensions.put("KHR_materials_emissive_strength", emissiveStrengthExt);
                mat.put("extensions", extensions);
            }
        } else if (!key.shaded()) {
            Map<String, Object> extensions = new LinkedHashMap<>();
            extensions.put("KHR_materials_unlit", Map.of());
            mat.put("extensions", extensions);
        }

        return mat;
    }

    private void writeGlbFile(
            Path stagedGlb,
            Map<String, Object> root,
            long paddedBinLength,
            CancellationSignal cancellation) throws IOException {
        byte[] jsonBytes = COMPACT_GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
        int jsonPad = alignPadding(jsonBytes.length);
        long paddedJsonLen = (long) jsonBytes.length + jsonPad;
        long binChunkTotal = paddedBinLength > 0 ? 8L + paddedBinLength : 0L;
        long totalLength = 12L + 8L + paddedJsonLen + binChunkTotal;
        if (totalLength > Integer.MAX_VALUE) {
            throw new IOException("GLB container exceeds 2 GiB specification limit: " + totalLength + " bytes");
        }

        try (FileChannel out = FileChannel.open(
                stagedGlb,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer header = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
            header.putInt(GLB_MAGIC);
            header.putInt(GLB_VERSION);
            header.putInt((int) totalLength);
            header.putInt((int) paddedJsonLen);
            header.putInt(GLB_CHUNK_JSON);
            header.flip();
            writeFullySequential(out, header);

            writeFullySequential(out, ByteBuffer.wrap(jsonBytes));
            if (jsonPad > 0) {
                byte[] spaces = new byte[jsonPad];
                Arrays.fill(spaces, (byte) 0x20);
                writeFullySequential(out, ByteBuffer.wrap(spaces));
            }

            if (paddedBinLength > 0) {
                ByteBuffer binHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
                binHeader.putInt((int) paddedBinLength);
                binHeader.putInt(GLB_CHUNK_BIN);
                binHeader.flip();
                writeFullySequential(out, binHeader);

                try (FileChannel binIn = FileChannel.open(binaryPath, StandardOpenOption.READ)) {
                    ByteBuffer copyBuf = ByteBuffer.allocate(IO_BUFFER_BYTES);
                    while (true) {
                        checkCancelled(cancellation);
                        copyBuf.clear();
                        int read = binIn.read(copyBuf);
                        if (read < 0) {
                            break;
                        }
                        copyBuf.flip();
                        writeFullySequential(out, copyBuf);
                    }
                }
            }
        }
    }

    private long alignForBufferView() throws IOException {
        long current = currentBinaryPosition();
        int pad = alignPadding(current);
        for (int i = 0; i < pad; i++) {
            writeByte((byte) 0);
        }
        return current + pad;
    }

    private long currentBinaryPosition() throws IOException {
        return binaryChannel.position() + ioBuffer.position();
    }

    private void writeByte(byte value) throws IOException {
        ensureIoSpace(1);
        ioBuffer.put(value);
    }

    private void writeShort(short value) throws IOException {
        ensureIoSpace(2);
        ioBuffer.putShort(value);
    }

    private void writeInt(int value) throws IOException {
        ensureIoSpace(4);
        ioBuffer.putInt(value);
    }

    private void writeFloat(float value) throws IOException {
        ensureIoSpace(4);
        ioBuffer.putFloat(value);
    }

    private void writeBytes(byte[] bytes) throws IOException {
        int offset = 0;
        while (offset < bytes.length) {
            if (ioBuffer.remaining() == 0) {
                flushIoBuffer();
            }
            int chunk = Math.min(bytes.length - offset, ioBuffer.remaining());
            ioBuffer.put(bytes, offset, chunk);
            offset += chunk;
        }
    }

    private void ensureIoSpace(int bytes) throws IOException {
        if (ioBuffer.remaining() < bytes) {
            flushIoBuffer();
        }
    }

    private void flushIoBuffer() throws IOException {
        if (ioBuffer.position() > 0) {
            ioBuffer.flip();
            writeFullySequential(binaryChannel, ioBuffer);
            ioBuffer.clear();
        }
    }

    private static int alignPadding(long length) {
        int rem = (int) (length & 3L);
        return rem == 0 ? 0 : 4 - rem;
    }

    private static float normalizeZero(float value) {
        return value == 0.0f ? 0.0f : value;
    }

    private static void requireFiniteVec3(String label, float x, float y, float z) throws IOException {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            throw new IOException("Non-finite glTF " + label + " value: (" + x + ", " + y + ", " + z + ")");
        }
    }

    private static double[] computeAnchorBaseTranslation(
            ExportSceneSummary summary,
            ExportOriginMode originMode) {
        return switch (originMode) {
            case ANCHOR -> new double[]{0.0, 0.0, 0.0};
            case CENTERED -> {
                MeshBounds bounds = summary.bounds();
                yield new double[]{
                        normalizeZeroDouble(-bounds.centerX()),
                        normalizeZeroDouble(-bounds.minY()),
                        normalizeZeroDouble(-bounds.centerZ())
                };
            }
            case WORLD -> new double[]{
                    normalizeZeroDouble((double) summary.anchorWorldX()),
                    0.0,
                    normalizeZeroDouble((double) summary.anchorWorldZ())
            };
        };
    }

    private static double[] computeChunkTranslation(
            ChunkNodeRecord rec,
            ExportSceneSummary summary,
            ExportOriginMode originMode) {
        return switch (originMode) {
            case ANCHOR -> new double[]{
                    normalizeZeroDouble((double) (rec.worldOriginX() - summary.anchorWorldX())),
                    0.0,
                    normalizeZeroDouble((double) (rec.worldOriginZ() - summary.anchorWorldZ()))
            };
            case CENTERED -> {
                MeshBounds bounds = summary.bounds();
                yield new double[]{
                        normalizeZeroDouble((double) (rec.worldOriginX() - summary.anchorWorldX()) - bounds.centerX()),
                        normalizeZeroDouble(-bounds.minY()),
                        normalizeZeroDouble((double) (rec.worldOriginZ() - summary.anchorWorldZ()) - bounds.centerZ())
                };
            }
            case WORLD -> new double[]{
                    normalizeZeroDouble((double) rec.worldOriginX()),
                    0.0,
                    normalizeZeroDouble((double) rec.worldOriginZ())
            };
        };
    }

    private static boolean isNonZeroTranslation(double[] translation) {
        return translation[0] != 0.0 || translation[1] != 0.0 || translation[2] != 0.0;
    }

    private static double normalizeZeroDouble(double value) {
        return value == 0.0 ? 0.0 : value;
    }

    private static void writeFullySequential(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long pos = position;
        while (buffer.hasRemaining()) {
            int written = channel.write(buffer, pos);
            pos += written;
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long pos = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, pos);
            if (read < 0) {
                throw new IOException("Unexpected EOF while patching glTF binary buffer at offset " + pos);
            }
            pos += read;
        }
    }

    private static byte[] encodePng(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("No PNG ImageIO writer available");
        }
        return out.toByteArray();
    }

    private static float[] buildSrgbToLinearLut() {
        float[] lut = new float[256];
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            double lin = c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
            lut[i] = (float) lin;
        }
        lut[0] = 0.0f;
        lut[255] = 1.0f;
        return lut;
    }

    private static void checkCancelled(CancellationSignal cancellation) {
        if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("glTF export cancelled");
        }
    }

    record BlockNodeChild(
            String name,
            int meshIndex,
            long worldX,
            int y,
            long worldZ,
            String blockId,
            Map<String, String> cleanProperties,
            String biomeTintHex) {
    }

    private record BlockGroupRecord(
            String name,
            String blockId,
            long blockCount,
            List<BlockNodeChild> children) {
    }

    private record BlockTypeNodeRecord(
            String name,
            int meshIndex,
            String blockId,
            long blockCount) {
    }

    private record ChunkNodeRecord(String name, long worldOriginX, long worldOriginZ, int meshIndex) {
    }

    private record InstancedNodeRecord(
            String name,
            int meshIndex,
            int translationAccessorIndex,
            int biomeRgbAccessorIndex,
            Map<String, Object> extras) {
    }

    private record TexCoordAccessorResult(int accessorIndex, long byteOffset) {
    }

    private record TexCoordPatchSpan(long byteOffset, int vertexCount, boolean overlayPixels) {
    }

    private record TextureAssetSpec(String relativePath, BufferedImage image) {
    }

    private record MaterialKey(
            boolean textured,
            int textureIndex,
            RenderLayer layer,
            int rgb,
            int alphaMilli,
            boolean shaded,
            int emissionLevel,
            int metallicMilli,
            int roughnessMilli) {
        String materialName() {
            String layerName = layer.name().toLowerCase(Locale.ROOT);
            String shadeTag = (!shaded && emissionLevel == 0) ? "_unlit" : "";
            String pbrTag = buildPbrTag();
            if (textured) {
                return alphaMilli >= 1000
                        ? "tex" + textureIndex + "_" + layerName + shadeTag + pbrTag
                        : "tex" + textureIndex + "_" + layerName + "_a" + alphaMilli + shadeTag + pbrTag;
            }
            String hex = String.format(Locale.ROOT, "%06x", rgb & 0xFFFFFF);
            return alphaMilli >= 1000
                    ? "solid_" + layerName + "_" + hex + shadeTag + pbrTag
                    : "solid_" + layerName + "_" + hex + "_a" + alphaMilli + shadeTag + pbrTag;
        }

        private String buildPbrTag() {
            if (emissionLevel == 0 && metallicMilli == 0 && roughnessMilli == 1000) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            if (emissionLevel > 0) {
                sb.append("_e").append(emissionLevel);
            }
            if (metallicMilli != 0) {
                sb.append("_m").append(metallicMilli);
            }
            if (roughnessMilli != 1000) {
                sb.append("_r").append(roughnessMilli);
            }
            return sb.toString();
        }
    }

    private record MaterialSpec(MaterialKey key) {
    }

    private record OverlayTileKey(
            int bx0, int by0, int bx1, int by1, int baseRgb,
            int ox0, int oy0, int ox1, int oy1, int overlayRgb,
            ExportTileCompositor.OverlayMapping mapping) {
    }

    private record OverlayTileEntry(int relX, int relY, int width, int height, int[] pixels) {
    }

    private static final class OverlayAtlasExtension {
        private final int sourceW;
        private final int sourceH;
        private int exportW;
        private final Map<OverlayTileKey, OverlayTileEntry> tiles = new LinkedHashMap<>();
        private int cursorX;
        private int cursorY;
        private int rowHeight;

        OverlayAtlasExtension(int sourceW, int sourceH) {
            this.sourceW = sourceW;
            this.sourceH = sourceH;
            this.exportW = sourceW;
        }

        boolean isEmpty() {
            return tiles.isEmpty();
        }

        int exportWidth() {
            return exportW;
        }

        int exportHeight() {
            return sourceH + cursorY + rowHeight;
        }

        OverlayTileEntry bakeOrReuse(OverlayTileKey key, int[] sourcePixels, int atlasW) throws IOException {
            OverlayTileEntry existing = tiles.get(key);
            if (existing != null) {
                return existing;
            }
            int bw = key.bx1() - key.bx0();
            int bh = key.by1() - key.by0();
            int ow = key.ox1() - key.ox0();
            int oh = key.oy1() - key.oy0();
            int w = Math.max(bw, ow);
            int h = Math.max(bh, oh);
            if (w < 1 || h < 1) {
                throw new IOException("Overlay tile dimensions out of range: " + w + "x" + h);
            }
            if (w + 2 > exportW) {
                if (w + 2 > MAX_ATLAS_DIMENSION) {
                    throw new IOException("Overlay tile width exceeds glTF atlas limit: " + (w + 2));
                }
                exportW = w + 2;
            }
            if (cursorX + w + 2 > exportW) {
                cursorX = 0;
                cursorY += rowHeight;
                rowHeight = 0;
            }
            long nextRowHeight = Math.max(rowHeight, h + 2);
            long nextExportHeight = (long) sourceH + cursorY + nextRowHeight;
            if (nextExportHeight > MAX_ATLAS_DIMENSION
                    || (long) exportW * nextExportHeight > MAX_ATLAS_PIXELS) {
                throw new IOException("Export overlay atlas exceeds maximum dimensions: "
                        + exportW + "x" + nextExportHeight);
            }
            int[] baked = ExportTileCompositor.renderBakedPixels(
                    sourcePixels,
                    atlasW,
                    key.bx0(), key.by0(), key.bx1(), key.by1(), key.baseRgb(),
                    true,
                    key.ox0(), key.oy0(), key.ox1(), key.oy1(), key.overlayRgb(),
                    key.mapping());

            OverlayTileEntry entry = new OverlayTileEntry(cursorX + 1, cursorY + 1, w, h, baked);
            tiles.put(key, entry);
            cursorX += w + 2;
            rowHeight = (int) nextRowHeight;
            return entry;
        }

        BufferedImage buildAtlasImage(int[] sourcePixels) throws IOException {
            int finalW = exportWidth();
            int finalH = exportHeight();
            long totalPixels = Math.multiplyExact((long) finalW, (long) finalH);
            if (finalW < 1 || finalH < 1 || finalW > MAX_ATLAS_DIMENSION || finalH > MAX_ATLAS_DIMENSION
                    || totalPixels > MAX_ATLAS_PIXELS) {
                throw new IOException("Export atlas dimensions exceed safe limits: " + finalW + "x" + finalH);
            }
            int[] outPixels = new int[(int) totalPixels];
            for (int y = 0; y < sourceH; y++) {
                System.arraycopy(sourcePixels, y * sourceW, outPixels, y * finalW, sourceW);
            }
            for (OverlayTileEntry tile : tiles.values()) {
                int w = tile.width();
                int h = tile.height();
                int[] baked = tile.pixels();
                int baseOriginY = sourceH + tile.relY() - 1;
                int baseOriginX = tile.relX() - 1;
                for (int py = -1; py <= h; py++) {
                    int clampedY = Math.clamp(py, 0, h - 1);
                    int destRowOffset = (baseOriginY + py + 1) * finalW + baseOriginX;
                    System.arraycopy(baked, clampedY * w, outPixels, destRowOffset + 1, w);
                    outPixels[destRowOffset] = baked[clampedY * w];
                    outPixels[destRowOffset + w + 1] = baked[clampedY * w + w - 1];
                }
            }
            BufferedImage image = new BufferedImage(finalW, finalH, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, finalW, finalH, outPixels, 0, finalW);
            return image;
        }
    }

    private static final class SeparateTextureRegistry {
        private final Map<TextureAtlas.Tile, Integer> tileToTextureIdx = new HashMap<>();
        private final Map<OverlayTileKey, Integer> overlayToTextureIdx = new HashMap<>();
        private final Map<ExportTileCompositor.Rect, Integer> rectToTextureIdx = new HashMap<>();
        private final Map<String, Integer> usedRelativePaths = new HashMap<>();
        private final List<TextureAssetSpec> assets = new ArrayList<>();
        private int overlayCounter;
        private int unnamedCounter;
        private int regionCounter;

        int registerTileEntry(TextureAtlas.TileEntry entry, TextureAtlas atlas) {
            TextureAtlas.Tile tile = entry.tile();
            Integer existing = tileToTextureIdx.get(tile);
            if (existing != null) {
                return existing;
            }
            String candidate = buildCandidatePath(entry);
            String uniquePath = allocateUniquePath(candidate);
            BufferedImage img = atlas.extractTileImage(tile);
            int index = assets.size();
            assets.add(new TextureAssetSpec(uniquePath, img));
            tileToTextureIdx.put(tile, index);
            return index;
        }

        int registerOverlay(OverlayTileKey key, int[] sourcePixels, int sourceW) throws IOException {
            Integer existing = overlayToTextureIdx.get(key);
            if (existing != null) {
                return existing;
            }
            int bw = key.bx1() - key.bx0();
            int bh = key.by1() - key.by0();
            int ow = key.ox1() - key.ox0();
            int oh = key.oy1() - key.oy0();
            int w = Math.max(bw, ow);
            int h = Math.max(bh, oh);
            if (w < 1 || h < 1) {
                throw new IOException("Overlay tile dimensions out of range: " + w + "x" + h);
            }
            int[] baked = ExportTileCompositor.renderBakedPixels(
                    sourcePixels,
                    sourceW,
                    key.bx0(), key.by0(), key.bx1(), key.by1(), key.baseRgb(),
                    true,
                    key.ox0(), key.oy0(), key.ox1(), key.oy1(), key.overlayRgb(),
                    key.mapping());
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, w, h, baked, 0, w);

            String uniquePath = allocateUniquePath("textures/_overlays/overlay_" + (++overlayCounter) + ".png");
            int index = assets.size();
            assets.add(new TextureAssetSpec(uniquePath, img));
            overlayToTextureIdx.put(key, index);
            return index;
        }

        int registerFallbackRect(ExportTileCompositor.Rect rect, int[] sourcePixels, int sourceW) {
            Integer existing = rectToTextureIdx.get(rect);
            if (existing != null) {
                return existing;
            }
            int w = rect.width();
            int h = rect.height();
            int[] pixels = new int[w * h];
            for (int row = 0; row < h; row++) {
                System.arraycopy(sourcePixels, (rect.y0() + row) * sourceW + rect.x0(), pixels, row * w, w);
            }
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, w, h, pixels, 0, w);

            String uniquePath = allocateUniquePath("textures/_regions/region_" + (++regionCounter) + ".png");
            int index = assets.size();
            assets.add(new TextureAssetSpec(uniquePath, img));
            rectToTextureIdx.put(rect, index);
            return index;
        }

        List<TextureAssetSpec> assets() {
            return assets;
        }

        private String buildCandidatePath(TextureAtlas.TileEntry entry) {
            ResourceLocation source = entry.sourceTexture();
            if (source == null) {
                return "textures/_unnamed/tile_" + (++unnamedCounter) + ".png";
            }
            boolean solidVariant = entry.key().contains("#solid");
            String ns = sanitizeSegment(source.namespace(), "ns");
            String[] rawParts = source.path().split("/", -1);
            StringBuilder sb = new StringBuilder("textures/").append(ns);
            for (int i = 0; i < rawParts.length; i++) {
                String seg = rawParts[i];
                if (i == rawParts.length - 1 && solidVariant) {
                    seg = seg + "_solid";
                }
                if (i == rawParts.length - 1) {
                    seg = sanitizeFileSegmentWithPng(seg);
                    sb.append('/').append(seg);
                } else {
                    sb.append('/').append(sanitizeSegment(seg, "dir"));
                }
            }
            return sb.toString();
        }

        private String allocateUniquePath(String candidate) {
            Integer count = usedRelativePaths.get(candidate);
            if (count == null) {
                usedRelativePaths.put(candidate, 1);
                return candidate;
            }
            int next = count + 1;
            usedRelativePaths.put(candidate, next);
            int dot = candidate.lastIndexOf('.');
            String stem = dot > 0 ? candidate.substring(0, dot) : candidate;
            String ext = dot > 0 ? candidate.substring(dot) : "";
            String disambiguated = appendSuffixWithinLimit(stem, "_v" + next, ext);
            while (usedRelativePaths.containsKey(disambiguated)) {
                next++;
                disambiguated = appendSuffixWithinLimit(stem, "_v" + next, ext);
            }
            usedRelativePaths.put(disambiguated, 1);
            return disambiguated;
        }

        private static String appendSuffixWithinLimit(String pathStem, String suffix, String ext) {
            int lastSlash = pathStem.lastIndexOf('/');
            String prefix = lastSlash >= 0 ? pathStem.substring(0, lastSlash + 1) : "";
            String fileStem = lastSlash >= 0 ? pathStem.substring(lastSlash + 1) : pathStem;
            int maxStemLen = MAX_PATH_SEGMENT - suffix.length() - ext.length();
            if (fileStem.length() > maxStemLen) {
                fileStem = fileStem.substring(0, Math.max(1, maxStemLen));
            }
            return prefix + fileStem + suffix + ext;
        }

        private static String sanitizeSegment(String raw, String fallback) {
            String cleaned = SAFE_SEGMENT_CHARS.matcher(raw).replaceAll("_").replace("..", "_");
            if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
                cleaned = fallback;
            }
            if (cleaned.length() > MAX_PATH_SEGMENT) {
                String hash = shortHash(raw);
                cleaned = cleaned.substring(0, MAX_PATH_SEGMENT - 9) + "_" + hash;
            }
            return cleaned;
        }

        private static String sanitizeFileSegmentWithPng(String raw) {
            String cleaned = sanitizeSegment(raw, "texture");
            int maxBase = MAX_PATH_SEGMENT - 4; // ".png"
            if (cleaned.length() > maxBase) {
                String hash = shortHash(raw);
                cleaned = cleaned.substring(0, maxBase - 9) + "_" + hash;
            }
            return cleaned + ".png";
        }

        private static String shortHash(String input) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(input.getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest).substring(0, 8);
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private static final class SeparatePrimitiveBuilder {
        private record IndexedVertexKey(int oldVertexIndex, int luBits, int lvBits) {
        }

        final FloatBuilder positions;
        final FloatBuilder normals;
        final FloatBuilder uvs;
        final IntBuilder colors;
        final IntBuilder indices;
        private final Map<IndexedVertexKey, Integer> remap = new HashMap<>();
        boolean allWhite = true;

        SeparatePrimitiveBuilder(int initialCapacityHint) {
            int cap = Math.max(16, Math.min(256, initialCapacityHint));
            this.positions = new FloatBuilder(cap * 3);
            this.normals = new FloatBuilder(cap * 3);
            this.uvs = new FloatBuilder(cap * 2);
            this.colors = new IntBuilder(cap);
            this.indices = new IntBuilder(cap * 2);
        }

        void addIndexedVertex(
                int oldVertexIndex,
                float[] srcPos,
                float[] srcNorm,
                float lu,
                float lv,
                int vertexRgb) {
            IndexedVertexKey key = new IndexedVertexKey(
                    oldVertexIndex,
                    Float.floatToRawIntBits(lu),
                    Float.floatToRawIntBits(lv));
            Integer mapped = remap.get(key);
            if (mapped == null) {
                mapped = colors.size();
                remap.put(key, mapped);
                int p3 = oldVertexIndex * 3;
                positions.add3(srcPos[p3], srcPos[p3 + 1], srcPos[p3 + 2]);
                normals.add3(srcNorm[p3], srcNorm[p3 + 1], srcNorm[p3 + 2]);
                uvs.add2(lu, lv);
                colors.add(vertexRgb);
                if (vertexRgb != 0xFFFFFF) {
                    allWhite = false;
                }
            }
            indices.add(mapped);
        }

        void addUnsharedTriangle(
                float[] srcPos,
                float[] srcNorm,
                int i0, float lu0, float lv0,
                int i1, float lu1, float lv1,
                int i2, float lu2, float lv2) {
            appendUnsharedVertex(i0, srcPos, srcNorm, lu0, lv0);
            appendUnsharedVertex(i1, srcPos, srcNorm, lu1, lv1);
            appendUnsharedVertex(i2, srcPos, srcNorm, lu2, lv2);
        }

        private void appendUnsharedVertex(int oldVertexIndex, float[] srcPos, float[] srcNorm, float lu, float lv) {
            int newIdx = colors.size();
            int p3 = oldVertexIndex * 3;
            positions.add3(srcPos[p3], srcPos[p3 + 1], srcPos[p3 + 2]);
            normals.add3(srcNorm[p3], srcNorm[p3 + 1], srcNorm[p3 + 2]);
            uvs.add2(lu, lv);
            colors.add(0xFFFFFF);
            indices.add(newIdx);
        }

        int vertexCount() {
            return colors.size();
        }

        int indexCount() {
            return indices.size();
        }
    }

    private static final class FloatBuilder {
        private float[] data;
        private int size;

        FloatBuilder(int initialCapacity) {
            this.data = new float[Math.max(16, initialCapacity)];
        }

        void add2(float a, float b) {
            ensure(2);
            data[size++] = a;
            data[size++] = b;
        }

        void add3(float a, float b, float c) {
            ensure(3);
            data[size++] = a;
            data[size++] = b;
            data[size++] = c;
        }

        float[] array() {
            return Arrays.copyOf(data, size);
        }

        private void ensure(int extra) {
            if (size + extra > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + extra));
            }
        }
    }

    private static final class IntBuilder {
        private int[] data;
        private int size;

        IntBuilder(int initialCapacity) {
            this.data = new int[Math.max(16, initialCapacity)];
        }

        void add(int value) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length * 2);
            }
            data[size++] = value;
        }

        int size() {
            return size;
        }

        int[] array() {
            return Arrays.copyOf(data, size);
        }
    }
}
