package com.mcworldexplorer.sdk;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.mesh.ChunkMeshSnapshot;
import com.mcworldexplorer.voxel.mesh.MeshBatch;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import com.mcworldexplorer.voxel.mesh.MeshBuildOptions;
import com.mcworldexplorer.voxel.mesh.RenderLayer;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;
import com.mcworldexplorer.voxel.resource.ResourceLocation;
import com.mcworldexplorer.voxel.resource.TextureAtlas;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class GltfSceneExporterTest {

    @TempDir
    Path tempDir;

    @Test
    void validatesFactoryAndFailFastOptionsBeforeAnyIo() {
        assertEquals(SceneExportFormat.GLB, GltfSceneExporter.glb().format());
        assertEquals(SceneExportFormat.GLTF, GltfSceneExporter.gltf().format());
        assertSame(GltfSceneExporter.glb(), GltfSceneExporter.forFormat(SceneExportFormat.GLB));
        assertSame(GltfSceneExporter.gltf(), GltfSceneExporter.forFormat(SceneExportFormat.GLTF));
        assertThrows(IllegalArgumentException.class, () -> GltfSceneExporter.forFormat(SceneExportFormat.WAVEFRONT_OBJ));
        assertThrows(NullPointerException.class, () -> GltfSceneExporter.forFormat(null));

        VoxelSceneSnapshot scene = singleSolidQuadScene(0, 0, 0x808080, true);
        Path instancedDir = tempDir.resolve("unsupported_instanced");
        SceneExportOptions instancedOpts = SceneExportOptions.builder()
                .granularity(ExportGranularity.PER_BLOCK_INSTANCED)
                .build();
        assertDoesNotThrow(() -> GltfSceneExporter.glb().validateOptions(instancedOpts));
        assertDoesNotThrow(() -> GltfSceneExporter.gltf().validateOptions(instancedOpts));
        assertThrows(UnsupportedOperationException.class,
                () -> GltfSceneExporter.glb().exportScene(scene, instancedDir, "never", instancedOpts));
        assertFalse(Files.exists(instancedDir));

        Path mismatchDir = tempDir.resolve("mismatch_opts");
        SceneExportOptions mismatchOpts = SceneExportOptions.builder()
                .solidLeaves(true)
                .build();
        assertThrows(IllegalArgumentException.class,
                () -> GltfSceneExporter.gltf().exportScene(scene, mismatchDir, "never", mismatchOpts));
        assertFalse(Files.exists(mismatchDir));
    }

    @Test
    void verifiesGlbBinaryHeaderChunkPaddingBufferViewsAccessorsNormalsAndIndexWidth() throws Exception {
        // Test non-unit normal, degenerate zero normal -> (0,1,0), and >65535 vertices -> UNSIGNED_INT (5125).
        int largeVertCount = 65540;
        float[] largePos = new float[largeVertCount * 3];
        float[] largeNorm = new float[largeVertCount * 3];
        for (int i = 0; i < largeVertCount; i++) {
            largePos[i * 3] = (i % 16);
            largePos[i * 3 + 1] = 1.0f + (i / 1000.0f);
            largePos[i * 3 + 2] = (i % 15);
            if (i == 0) {
                largeNorm[0] = 0; largeNorm[1] = 0; largeNorm[2] = 0; // degenerate zero normal
            } else {
                largeNorm[i * 3] = 0; largeNorm[i * 3 + 1] = 3.0f; largeNorm[i * 3 + 2] = 4.0f; // length 5
            }
        }
        int[] largeIndices = {0, 1, 2, 65536, 65537, 65538};
        MeshBatch largeBatch = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 2, largePos, largeNorm, largeIndices);

        // Small batch (<65535 vertices) -> UNSIGNED_SHORT (5123)
        float[] smallPos = {0, 0, 0, 1, 0, 0, 1, 1, 0};
        float[] smallNorm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] smallIndices = {0, 1, 2};
        MeshBatch smallBatch = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1, smallPos, smallNorm, smallIndices);

        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 16, 70, 16);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, 0L, 0L, List.of(largeBatch, smallBatch), bounds, 3, 1, largeVertCount + 3, 9, List.of());
        VoxelSceneSnapshot snapshot = new VoxelSceneSnapshot(
                0L, 0L, List.of(chunk), bounds, 3, 1, largeVertCount + 3, 9, List.of());

        Path outDir = tempDir.resolve("glb_contract");
        SceneExportResult result = GltfSceneExporter.glb().exportScene(
                snapshot, outDir, "contract", SceneExportOptions.defaults(), CancellationSignal.NONE);
        assertTrue(result.auxiliaryFiles().isEmpty());

        byte[] glbBytes = Files.readAllBytes(result.primaryFile());
        ParsedGltf parsed = parseGlb(glbBytes);
        JsonObject root = parsed.json();
        byte[] bin = parsed.bin();

        assertEquals("2.0", root.getAsJsonObject("asset").get("version").getAsString());
        assertFalse(root.has("extensionsUsed"), "All-shaded scene must omit extensionsUsed");
        assertTrue(parsed.binChunkLength() % 4 == 0);
        assertTrue(parsed.jsonChunkLength() % 4 == 0);

        verifyAllBufferViews(root, bin.length);

        JsonArray primitives = root.getAsJsonArray("meshes").get(0).getAsJsonObject().getAsJsonArray("primitives");
        assertEquals(2, primitives.size());

        // Check small primitive vs large primitive index component types and normal normalization.
        boolean sawShort = false;
        boolean sawInt = false;
        for (JsonElement elem : primitives) {
            JsonObject prim = elem.getAsJsonObject();
            JsonObject attrs = prim.getAsJsonObject("attributes");
            assertFalse(attrs.has("COLOR_0"), "Uniform solid white mesh must omit COLOR_0");

            int idxAccIdx = prim.get("indices").getAsInt();
            JsonObject idxAcc = root.getAsJsonArray("accessors").get(idxAccIdx).getAsJsonObject();
            int compType = idxAcc.get("componentType").getAsInt();
            int posAccIdx = attrs.get("POSITION").getAsInt();
            JsonObject posAcc = root.getAsJsonArray("accessors").get(posAccIdx).getAsJsonObject();
            int count = posAcc.get("count").getAsInt();

            float[] readPos = readFloatAccessor(root, bin, posAccIdx, 3);
            verifyPositionMinMax(posAcc, readPos);

            float[] readNorm = readFloatAccessor(root, bin, attrs.get("NORMAL").getAsInt(), 3);
            for (int v = 0; v < count; v++) {
                float nx = readNorm[v * 3];
                float ny = readNorm[v * 3 + 1];
                float nz = readNorm[v * 3 + 2];
                double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
                assertEquals(1.0, len, 1e-4, "NORMAL must be unit length");
            }

            if (count == 3) {
                assertEquals(5123, compType);
                sawShort = true;
            } else if (count == largeVertCount) {
                assertEquals(5125, compType);
                assertEquals(0.0f, readNorm[0], 1e-5f);
                assertEquals(1.0f, readNorm[1], 1e-5f);
                assertEquals(0.0f, readNorm[2], 1e-5f);
                assertEquals(0.6f, readNorm[4], 1e-5f);
                assertEquals(0.8f, readNorm[5], 1e-5f);
                sawInt = true;
            }
        }
        assertTrue(sawShort && sawInt);
    }

    @Test
    void convertsVertexColorsToLinearAndCompositesOverlaysWithoutBloatingBaseAtlas() throws Exception {
        // 32x32 atlas with two 4x4 tiles: base gray at (1,1), overlay white with 50% alpha at (7,1).
        BufferedImage baseImg = solidImage(4, 4, 0xFF808080);
        BufferedImage overlayImg = solidImage(4, 4, 0x80FFFFFF);
        TextureAtlas.Builder atlasBuilder = new TextureAtlas.Builder();
        TextureAtlas.Tile baseTile = atlasBuilder.add("base_gray", ResourceLocation.parse("minecraft:block/grass_side"), baseImg);
        TextureAtlas.Tile ovTile = atlasBuilder.add("ov_mask", ResourceLocation.parse("minecraft:block/grass_side_overlay"), overlayImg);
        TextureAtlas atlas = atlasBuilder.build();
        int origW = atlas.width();
        int origH = atlas.height();

        float bu0 = (float) baseTile.x() / origW;
        float bv0 = (float) baseTile.y() / origH;
        float bu1 = (float) (baseTile.x() + baseTile.width()) / origW;
        float bv1 = (float) (baseTile.y() + baseTile.height()) / origH;

        float ou0 = (float) ovTile.x() / origW;
        float ov0 = (float) ovTile.y() / origH;
        float ou1 = (float) (ovTile.x() + ovTile.width()) / origW;
        float ov1 = (float) (ovTile.y() + ovTile.height()) / origH;

        // Triangle 0: non-overlay biome-tinted face (0x91BD59)
        // Triangle 1: dual-layer coplanar overlay face (base 0xFFFFFF, overlay 0x91BD59)
        float[] pos = {
                0, 0, 0, 1, 0, 0, 1, 1, 0,
                0, 0, 1, 1, 0, 1, 1, 1, 1
        };
        float[] norm = {
                0, 0, 1, 0, 0, 1, 0, 0, 1,
                0, 0, 1, 0, 0, 1, 0, 0, 1
        };
        float[] uv = {
                bu0, bv0, bu1, bv0, bu1, bv1,
                bu0, bv0, bu1, bv0, bu1, bv1
        };
        int[] vRgb = {
                0x91BD59, 0x91BD59, 0x91BD59,
                0xFFFFFF, 0xFFFFFF, 0xFFFFFF
        };
        float[] ovUv = {
                0, 0, 0, 0, 0, 0,
                ou0, ov0, ou1, ov0, ou1, ov1
        };
        int[] ovRgb = {
                -1, -1, -1,
                0x91BD59, 0x91BD59, 0x91BD59
        };
        int[] indices = {0, 1, 2, 3, 4, 5};
        MeshBatch batch = new MeshBatch(
                RenderLayer.CUTOUT, 0xFFFFFF, 1.0f, 1, pos, norm, indices, uv, true, vRgb, ovUv, ovRgb);

        // Separate batch with only biome-tinted single-layer face (no overlay at all) -> atlas must keep exact original dimensions.
        float[] singleUv = {bu0, bv0, bu1, bv0, bu1, bv1};
        MeshBatch singleTintBatch = new MeshBatch(
                RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1,
                new float[]{2, 0, 0, 3, 0, 0, 3, 1, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                new int[]{0, 1, 2},
                singleUv,
                true,
                new int[]{0x91BD59, 0x91BD59, 0x91BD59},
                new float[0],
                new int[0]);

        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 3, 1, 1);

        // 1. Single-layer biome tint only: atlas height MUST NOT grow.
        ChunkMeshSnapshot noOverlayChunk = new ChunkMeshSnapshot(
                coord, 0, 0, List.of(singleTintBatch), bounds, 1, 0, 3, 3, List.of());
        VoxelSceneSnapshot noOverlaySnap = new VoxelSceneSnapshot(
                0, 0, List.of(noOverlayChunk), bounds, 1, 0, 3, 3, List.of(), Optional.of(atlas));
        Path noOvDir = tempDir.resolve("single_tint_only");
        SceneExportResult noOvRes = GltfSceneExporter.gltf().exportScene(noOverlaySnap, noOvDir, "single_tint");
        BufferedImage exportedOrigAtlas = ImageIO.read(noOvDir.resolve("single_tint_atlas.png").toFile());
        assertEquals(origW, exportedOrigAtlas.getWidth());
        assertEquals(origH, exportedOrigAtlas.getHeight());

        ParsedGltf noOvGltf = parseGltfFile(noOvRes.primaryFile(), noOvDir);
        JsonObject singleAttrs = noOvGltf.json().getAsJsonArray("meshes").get(0).getAsJsonObject()
                .getAsJsonArray("primitives").get(0).getAsJsonObject().getAsJsonObject("attributes");
        float[] readColors = readFloatAccessor(noOvGltf.json(), noOvGltf.bin(), singleAttrs.get("COLOR_0").getAsInt(), 3);
        assertEquals(srgbToLinear(0x91), readColors[0], 1e-5f);
        assertEquals(srgbToLinear(0xBD), readColors[1], 1e-5f);
        assertEquals(srgbToLinear(0x59), readColors[2], 1e-5f);

        // Also check UV was NOT flipped (top-left origin preserved).
        float[] readUvs = readFloatAccessor(noOvGltf.json(), noOvGltf.bin(), singleAttrs.get("TEXCOORD_0").getAsInt(), 2);
        assertEquals(bu0, readUvs[0], 1e-5f);
        assertEquals(bv0, readUvs[1], 1e-5f);
        assertEquals(bv1, readUvs[5], 1e-5f);

        // 2. Coplanar overlay batch: overlay vertices get COLOR_0 = [1, 1, 1], normal vertices keep linear biome color,
        // and composited pixels match Porter-Duff source-over.
        ChunkMeshSnapshot overlayChunk = new ChunkMeshSnapshot(
                coord, 0, 0, List.of(batch), bounds, 1, 1, 6, 6, List.of());
        VoxelSceneSnapshot overlaySnap = new VoxelSceneSnapshot(
                0, 0, List.of(overlayChunk), bounds, 1, 1, 6, 6, List.of(), Optional.of(atlas));
        Path ovDir = tempDir.resolve("overlay_baked");
        SceneExportResult ovRes = GltfSceneExporter.glb().exportScene(overlaySnap, ovDir, "ov_baked");
        ParsedGltf ovGlb = parseGlb(Files.readAllBytes(ovRes.primaryFile()));
        JsonObject ovAttrs = ovGlb.json().getAsJsonArray("meshes").get(0).getAsJsonObject()
                .getAsJsonArray("primitives").get(0).getAsJsonObject().getAsJsonObject("attributes");

        float[] ovColors = readFloatAccessor(ovGlb.json(), ovGlb.bin(), ovAttrs.get("COLOR_0").getAsInt(), 3);
        assertEquals(6 * 3, ovColors.length);
        // Normal triangle vertices [0..2]: linear 0x91BD59
        assertEquals(srgbToLinear(0x91), ovColors[0], 1e-5f);
        assertEquals(srgbToLinear(0xBD), ovColors[1], 1e-5f);
        assertEquals(srgbToLinear(0x59), ovColors[2], 1e-5f);
        // Overlay triangle vertices [3..5]: linear white [1, 1, 1]
        for (int v = 3; v < 6; v++) {
            assertEquals(1.0f, ovColors[v * 3], 1e-5f);
            assertEquals(1.0f, ovColors[v * 3 + 1], 1e-5f);
            assertEquals(1.0f, ovColors[v * 3 + 2], 1e-5f);
        }

        // Extract embedded PNG from GLB and sample overlay pixel.
        JsonObject imgObj = ovGlb.json().getAsJsonArray("images").get(0).getAsJsonObject();
        assertEquals("image/png", imgObj.get("mimeType").getAsString());
        byte[] embeddedPng = readBufferViewBytes(ovGlb.json(), ovGlb.bin(), imgObj.get("bufferView").getAsInt());
        BufferedImage embeddedAtlas = ImageIO.read(new ByteArrayInputStream(embeddedPng));
        assertTrue(embeddedAtlas.getHeight() > origH, "Overlay extension row must be appended below original atlas");

        float[] ovUvs = readFloatAccessor(ovGlb.json(), ovGlb.bin(), ovAttrs.get("TEXCOORD_0").getAsInt(), 2);
        // Normal vertex 0 keeps top-left region (y < origH)
        assertTrue(ovUvs[1] * embeddedAtlas.getHeight() < origH);
        // Overlay vertex 3 points into appended extension row (y >= origH)
        int sampleX = Math.clamp((int) Math.floor((ovUvs[3 * 2] + ovUvs[4 * 2]) * 0.5 * embeddedAtlas.getWidth()),
                0, embeddedAtlas.getWidth() - 1);
        int sampleY = Math.clamp((int) Math.floor((ovUvs[3 * 2 + 1] + ovUvs[5 * 2 + 1]) * 0.5 * embeddedAtlas.getHeight()),
                0, embeddedAtlas.getHeight() - 1);
        assertTrue(sampleY >= origH);
        int expectedComposited = ExportTileCompositor.compositeSourceOver(
                0xFF808080,
                ExportTileCompositor.multiplyRgb(0x80FFFFFF, 0x91BD59));
        assertEquals(expectedComposited, embeddedAtlas.getRGB(sampleX, sampleY));
    }

    @Test
    void mapsMaterialLayersAlphaModesDoubleSidedAndUnlitExtension() throws Exception {
        float[] pos = {0, 0, 0, 1, 0, 0, 1, 1, 0};
        float[] norm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] idx = {0, 1, 2};

        MeshBatch opaque = new MeshBatch(RenderLayer.OPAQUE, 0x804020, 1.0f, 1, pos, norm, idx, new float[0], true);
        MeshBatch cutout = new MeshBatch(RenderLayer.CUTOUT, 0x20A040, 1.0f, 1, pos, norm, idx, new float[0], true);
        MeshBatch translucent = new MeshBatch(RenderLayer.TRANSLUCENT, 0x3060FF, 0.5f, 1, pos, norm, idx, new float[0], true);
        MeshBatch unlit = new MeshBatch(RenderLayer.OPAQUE, 0xFFEE88, 1.0f, 1, pos, norm, idx, new float[0], false);

        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 1, 1, 0);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, 0, 0, List.of(opaque, cutout, translucent, unlit), bounds, 4, 0, 12, 12, List.of());
        VoxelSceneSnapshot snapshot = new VoxelSceneSnapshot(
                0, 0, List.of(chunk), bounds, 4, 0, 12, 12, List.of());

        Path outDir = tempDir.resolve("materials");
        SceneExportResult res = GltfSceneExporter.gltf().exportScene(snapshot, outDir, "mats");
        ParsedGltf parsed = parseGltfFile(res.primaryFile(), outDir);
        JsonObject root = parsed.json();

        JsonArray extUsed = root.getAsJsonArray("extensionsUsed");
        assertNotNull(extUsed);
        assertEquals(1, extUsed.size());
        assertEquals("KHR_materials_unlit", extUsed.get(0).getAsString());

        JsonArray mats = root.getAsJsonArray("materials");
        assertEquals(4, mats.size());

        JsonObject mOpaque = findMaterialByName(mats, "solid_opaque_804020");
        assertEquals("OPAQUE", mOpaque.get("alphaMode").getAsString());
        assertFalse(mOpaque.get("doubleSided").getAsBoolean());
        assertFalse(mOpaque.has("alphaCutoff"));
        assertFalse(mOpaque.has("extensions"));
        JsonObject pbr = mOpaque.getAsJsonObject("pbrMetallicRoughness");
        assertEquals(0.0, pbr.get("metallicFactor").getAsDouble(), 1e-6);
        assertEquals(1.0, pbr.get("roughnessFactor").getAsDouble(), 1e-6);
        assertEquals(srgbToLinear(0x80), pbr.getAsJsonArray("baseColorFactor").get(0).getAsDouble(), 1e-5);

        JsonObject mCutout = findMaterialByName(mats, "solid_cutout_20a040");
        assertEquals("MASK", mCutout.get("alphaMode").getAsString());
        assertEquals(0.5, mCutout.get("alphaCutoff").getAsDouble(), 1e-6);
        assertTrue(mCutout.get("doubleSided").getAsBoolean());

        JsonObject mBlend = findMaterialByName(mats, "solid_translucent_3060ff_a500");
        assertEquals("BLEND", mBlend.get("alphaMode").getAsString());
        assertTrue(mBlend.get("doubleSided").getAsBoolean());
        assertEquals(0.5, mBlend.getAsJsonObject("pbrMetallicRoughness")
                .getAsJsonArray("baseColorFactor").get(3).getAsDouble(), 1e-6);

        JsonObject mUnlit = findMaterialByName(mats, "solid_opaque_ffee88_unlit");
        assertTrue(mUnlit.getAsJsonObject("extensions").has("KHR_materials_unlit"));
    }

    @Test
    void supportsSeparateTexturesForGltfAndGlbIncludingSolidVariantsAndSubTileUvs() throws Exception {
        BufferedImage stoneImg = solidImage(16, 16, 0xFF7D7D7D);
        BufferedImage leavesImg = solidImage(16, 16, 0xFF3A8F3A);
        BufferedImage leavesSolidImg = solidImage(16, 16, 0xFF1F4E1F);
        BufferedImage stoneAltImg = solidImage(16, 16, 0xFF606060);

        TextureAtlas.Builder atlasBuilder = new TextureAtlas.Builder();
        TextureAtlas.Tile stoneTile = atlasBuilder.add(
                "minecraft:block/stone:hash1", ResourceLocation.parse("minecraft:block/stone"), stoneImg);
        TextureAtlas.Tile leavesTile = atlasBuilder.add(
                "minecraft:block/oak_leaves:hash2", ResourceLocation.parse("minecraft:block/oak_leaves"), leavesImg);
        TextureAtlas.Tile leavesSolidTile = atlasBuilder.add(
                "minecraft:block/oak_leaves#solid:hash3", ResourceLocation.parse("minecraft:block/oak_leaves"), leavesSolidImg);
        TextureAtlas.Tile stoneVariantTile = atlasBuilder.add(
                "minecraft:block/stone:hash4", ResourceLocation.parse("minecraft:block/stone"), stoneAltImg);
        TextureAtlas atlas = atlasBuilder.build();
        int aw = atlas.width();
        int ah = atlas.height();

        // Sub-tile cropped UV on stone (top half V in [0, 0.5] of the 16x16 tile).
        float su0 = (float) stoneTile.x() / aw;
        float sv0 = (float) stoneTile.y() / ah;
        float su1 = (float) (stoneTile.x() + stoneTile.width()) / aw;
        float svHalf = (float) (stoneTile.y() + stoneTile.height() * 0.5f) / ah;

        float[] pos = {0, 0, 0, 1, 0, 0, 1, 1, 0};
        float[] norm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] idx = {0, 1, 2};

        MeshBatch bStone = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1, pos, norm, idx,
                new float[]{su0, sv0, su1, sv0, su1, svHalf});
        MeshBatch bLeaves = new MeshBatch(RenderLayer.CUTOUT, 0xFFFFFF, 1.0f, 1, pos, norm, idx,
                tileUv(leavesTile, aw, ah));
        MeshBatch bLeavesSolid = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1, pos, norm, idx,
                tileUv(leavesSolidTile, aw, ah));
        MeshBatch bStoneVariant = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1, pos, norm, idx,
                tileUv(stoneVariantTile, aw, ah));

        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 1, 1, 0);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, 0, 0, List.of(bStone, bLeaves, bLeavesSolid, bStoneVariant), bounds, 4, 0, 12, 12, List.of());
        VoxelSceneSnapshot snapshot = new VoxelSceneSnapshot(
                0, 0, List.of(chunk), bounds, 4, 0, 12, 12, List.of(), Optional.of(atlas));

        SceneExportOptions sepOpts = SceneExportOptions.builder()
                .textureMode(ExportTextureMode.SEPARATE_TEXTURES)
                .writeMetadataSidecar(true)
                .build();

        // 1. GLTF separate textures
        Path gltfDir = tempDir.resolve("sep_gltf");
        SceneExportResult gltfRes = GltfSceneExporter.gltf().exportScene(snapshot, gltfDir, "sep_scene", sepOpts);
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/stone.png")));
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/stone_v2.png")));
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/oak_leaves.png")));
        assertTrue(Files.isRegularFile(gltfDir.resolve("textures/minecraft/block/oak_leaves_solid.png")));

        // Verify metadata sidecar uses forward-slash relative paths without host absolute paths or backslashes.
        JsonObject meta = JsonParser.parseString(
                Files.readString(gltfRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject filesNode = meta.getAsJsonObject("files");
        assertEquals("sep_scene.gltf", filesNode.get("primary").getAsString());
        List<String> auxStrings = new ArrayList<>();
        for (JsonElement e : filesNode.getAsJsonArray("auxiliary")) {
            String p = e.getAsString();
            assertFalse(p.contains("\\"), "Sidecar path must not contain backslash: " + p);
            assertFalse(p.contains(":"), "Sidecar path must not expose host drive: " + p);
            auxStrings.add(p);
        }
        assertTrue(auxStrings.contains("sep_scene.bin"));
        assertTrue(auxStrings.contains("textures/minecraft/block/stone.png"));
        assertTrue(auxStrings.contains("textures/minecraft/block/oak_leaves_solid.png"));
        assertTrue(auxStrings.contains("textures/minecraft/block/stone_v2.png"));

        // Verify sampler uses NEAREST_MIPMAP_LINEAR (9986) and sub-tile stone UV stayed in [0, 0.5] rather than stretching to [0, 1].
        ParsedGltf gltfParsed = parseGltfFile(gltfRes.primaryFile(), gltfDir);
        JsonObject sampler = gltfParsed.json().getAsJsonArray("samplers").get(0).getAsJsonObject();
        assertEquals(9728, sampler.get("magFilter").getAsInt());
        assertEquals(9986, sampler.get("minFilter").getAsInt());

        JsonObject firstPrim = gltfParsed.json().getAsJsonArray("meshes").get(0).getAsJsonObject()
                .getAsJsonArray("primitives").get(0).getAsJsonObject();
        float[] stoneUvs = readFloatAccessor(
                gltfParsed.json(), gltfParsed.bin(),
                firstPrim.getAsJsonObject("attributes").get("TEXCOORD_0").getAsInt(), 2);
        assertEquals(0.0f, stoneUvs[0], 1e-5f);
        assertEquals(0.0f, stoneUvs[1], 1e-5f);
        assertEquals(1.0f, stoneUvs[2], 1e-5f);
        assertEquals(0.5f, stoneUvs[5], 1e-4f);

        // Verify extracted PNG has no extruded border (exact 16x16 size and pixel color).
        BufferedImage stonePng = ImageIO.read(gltfDir.resolve("textures/minecraft/block/stone.png").toFile());
        assertEquals(16, stonePng.getWidth());
        assertEquals(16, stonePng.getHeight());
        assertEquals(0xFF7D7D7D, stonePng.getRGB(0, 0));

        // 2. GLB separate textures: embeds all 4 independent PNGs as bufferViews inside single .glb file.
        Path glbDir = tempDir.resolve("sep_glb");
        SceneExportResult glbRes = GltfSceneExporter.glb().exportScene(snapshot, glbDir, "sep_glb", sepOpts);
        assertTrue(glbRes.auxiliaryFiles().isEmpty());
        ParsedGltf glbParsed = parseGlb(Files.readAllBytes(glbRes.primaryFile()));
        JsonArray glbImages = glbParsed.json().getAsJsonArray("images");
        assertEquals(4, glbImages.size());
        for (JsonElement imgEl : glbImages) {
            JsonObject imgObj = imgEl.getAsJsonObject();
            assertFalse(imgObj.has("uri"));
            assertEquals("image/png", imgObj.get("mimeType").getAsString());
            byte[] pngData = readBufferViewBytes(glbParsed.json(), glbParsed.bin(), imgObj.get("bufferView").getAsInt());
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(pngData));
            assertEquals(16, decoded.getWidth());
            assertEquals(16, decoded.getHeight());
        }
    }

    @Test
    void separateTexturesPreservesDistinctUvsWhenFacesShareVertexIndex() throws Exception {
        BufferedImage stoneImg = solidImage(16, 16, 0xFF7D7D7D);
        TextureAtlas.Builder atlasBuilder = new TextureAtlas.Builder();
        TextureAtlas.Tile stoneTile = atlasBuilder.add(
                "minecraft:block/stone:shared", ResourceLocation.parse("minecraft:block/stone"), stoneImg);
        TextureAtlas atlas = atlasBuilder.build();
        int aw = atlas.width();
        int ah = atlas.height();

        float su0 = (float) stoneTile.x() / aw;
        float sv0 = (float) stoneTile.y() / ah;
        float su1 = (float) (stoneTile.x() + stoneTile.width()) / aw;
        float sv1 = (float) (stoneTile.y() + stoneTile.height()) / ah;
        float suMid = (su0 + su1) * 0.5f;

        float[] pos = {
                0, 0, 0,
                1, 0, 0,
                1, 1, 0,
                0, 1, 0
        };
        float[] norm = {
                0, 0, 1,
                0, 0, 1,
                0, 0, 1,
                0, 0, 1
        };
        float[] uv = {
                su0, sv0,
                su1, sv0,
                su1, sv1,
                suMid, sv0
        };
        int[] idx = {0, 1, 2, 0, 2, 3};
        MeshBatch batch = new MeshBatch(RenderLayer.OPAQUE, 0xFFFFFF, 1.0f, 1, pos, norm, idx, uv);
        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 1, 1, 0);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(coord, 0, 0, List.of(batch), bounds, 1, 1, 4, 6, List.of());
        VoxelSceneSnapshot snapshot = new VoxelSceneSnapshot(0, 0, List.of(chunk), bounds, 1, 1, 4, 6, List.of(), Optional.of(atlas));

        Path outDir = tempDir.resolve("sep_shared_uv");
        SceneExportResult res = GltfSceneExporter.gltf().exportScene(
                snapshot,
                outDir,
                "shared",
                SceneExportOptions.builder().textureMode(ExportTextureMode.SEPARATE_TEXTURES).build());
        ParsedGltf parsed = parseGltfFile(res.primaryFile(), outDir);
        JsonObject prim = parsed.json().getAsJsonArray("meshes").get(0).getAsJsonObject()
                .getAsJsonArray("primitives").get(0).getAsJsonObject();
        float[] outUvs = readFloatAccessor(parsed.json(), parsed.bin(),
                prim.getAsJsonObject("attributes").get("TEXCOORD_0").getAsInt(), 2);
        assertEquals(4, outUvs.length / 2);
        assertEquals(0.0f, outUvs[0], 1e-5f);
        assertEquals(0.0f, outUvs[1], 1e-5f);
        assertEquals(0.5f, outUvs[6], 1e-4f);
    }

    @Test
    void preservesSubPixelPrecisionAtMillionBlockCoordinatesAcrossAllOriginModes() throws Exception {
        // Chunk (62500, -62500) => worldOrigin (1_000_000, -1_000_000)
        long originX = 1_000_000L;
        long originZ = -1_000_000L;
        ChunkCoordinate coord = new ChunkCoordinate(62500, -62500);
        float[] localPos = {
                1.25f, 64.5f, 2.75f,
                5.25f, 68.5f, 6.75f,
                1.25f, 68.5f, 2.75f
        };
        float[] norm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] idx = {0, 1, 2};
        MeshBatch batch = new MeshBatch(RenderLayer.OPAQUE, 0x808080, 1.0f, 1, localPos, norm, idx);
        MeshBounds bounds = new MeshBounds(1.25, 64.5, 2.75, 5.25, 68.5, 6.75);
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, originX, originZ, List.of(batch), bounds, 1, 0, 3, 3, List.of());
        VoxelSceneSnapshot snapshot = new VoxelSceneSnapshot(
                originX, originZ, List.of(chunk), bounds, 1, 0, 3, 3, List.of());

        // 1. ANCHOR: chunk == anchor => offset is (0,0,0) => translation field omitted.
        Path anchorDir = tempDir.resolve("origin_anchor");
        SceneExportResult anchorRes = GltfSceneExporter.glb().exportScene(
                snapshot, anchorDir, "anchor",
                SceneExportOptions.builder().originMode(ExportOriginMode.ANCHOR).build());
        ParsedGltf anchorGltf = parseGlb(Files.readAllBytes(anchorRes.primaryFile()));
        JsonObject anchorNode = anchorGltf.json().getAsJsonArray("nodes").get(0).getAsJsonObject();
        assertEquals("chunk_62500_-62500", anchorNode.get("name").getAsString());
        assertFalse(anchorNode.has("translation"), "Zero translation must be omitted");

        // 2. WORLD: local POSITION stays [0..16], node.translation carries exact double-precision 1_000_000.0 offset.
        Path worldDir = tempDir.resolve("origin_world");
        SceneExportResult worldRes = GltfSceneExporter.gltf().exportScene(
                snapshot, worldDir, "world",
                SceneExportOptions.builder().originMode(ExportOriginMode.WORLD).build());
        ParsedGltf worldGltf = parseGltfFile(worldRes.primaryFile(), worldDir);
        JsonObject worldNode = worldGltf.json().getAsJsonArray("nodes").get(0).getAsJsonObject();
        JsonArray worldTrans = worldNode.getAsJsonArray("translation");
        assertEquals(1_000_000.0, worldTrans.get(0).getAsDouble(), 1e-9);
        assertEquals(0.0, worldTrans.get(1).getAsDouble(), 1e-9);
        assertEquals(-1_000_000.0, worldTrans.get(2).getAsDouble(), 1e-9);

        int worldPosAcc = worldGltf.json().getAsJsonArray("meshes").get(0).getAsJsonObject()
                .getAsJsonArray("primitives").get(0).getAsJsonObject()
                .getAsJsonObject("attributes").get("POSITION").getAsInt();
        float[] storedLocalPos = readFloatAccessor(worldGltf.json(), worldGltf.bin(), worldPosAcc, 3);
        assertEquals(1.25f, storedLocalPos[0], 1e-6f);
        assertEquals(64.5f, storedLocalPos[1], 1e-6f);
        assertEquals(2.75f, storedLocalPos[2], 1e-6f);

        // 3. CENTERED: bounds center = (3.25, 66.5, 4.75), minY = 64.5
        Path centeredDir = tempDir.resolve("origin_centered");
        SceneExportResult centeredRes = GltfSceneExporter.glb().exportScene(
                snapshot, centeredDir, "centered",
                SceneExportOptions.builder().originMode(ExportOriginMode.CENTERED).build());
        ParsedGltf centeredGltf = parseGlb(Files.readAllBytes(centeredRes.primaryFile()));
        JsonArray cTrans = centeredGltf.json().getAsJsonArray("nodes").get(0).getAsJsonObject()
                .getAsJsonArray("translation");
        assertEquals(-3.25, cTrans.get(0).getAsDouble(), 1e-6);
        assertEquals(-64.5, cTrans.get(1).getAsDouble(), 1e-6);
        assertEquals(-4.75, cTrans.get(2).getAsDouble(), 1e-6);
    }

    @Test
    void rejectsNonFiniteGeometryAndAvoidsZeroByteBinFileOnEmptySnapshot() throws Exception {
        // 1. Empty snapshot in GLTF format must not commit an orphan 0-byte .bin file.
        ChunkCoordinate coord = new ChunkCoordinate(0, 0);
        MeshBounds emptyBounds = new MeshBounds(0, 0, 0, 0, 0, 0);
        ChunkMeshSnapshot emptyChunk = new ChunkMeshSnapshot(coord, 0, 0, List.of(), emptyBounds, 0, 0, 0, 0, List.of());
        VoxelSceneSnapshot emptySnap = new VoxelSceneSnapshot(0, 0, List.of(emptyChunk), emptyBounds, 0, 0, 0, 0, List.of());

        Path emptyOutDir = tempDir.resolve("empty_gltf");
        SceneExportResult emptyRes = GltfSceneExporter.gltf().exportScene(emptySnap, emptyOutDir, "empty_scene");
        assertTrue(Files.isRegularFile(emptyRes.primaryFile()));
        assertTrue(emptyRes.auxiliaryFiles().isEmpty());
        assertFalse(Files.exists(emptyOutDir.resolve("empty_scene.bin")));
        JsonObject emptyRoot = JsonParser.parseString(Files.readString(emptyRes.primaryFile(), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertFalse(emptyRoot.has("buffers"));

        // 2. Non-finite position must fail cleanly without leaving staged files behind.
        float[] badPos = {Float.NaN, 0, 0, 1, 0, 0, 1, 1, 0};
        float[] norm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] idx = {0, 1, 2};
        MeshBatch badBatch = new MeshBatch(RenderLayer.OPAQUE, 0x808080, 1.0f, 1, badPos, norm, idx);
        ChunkMeshSnapshot badChunk = new ChunkMeshSnapshot(coord, 0, 0, List.of(badBatch), emptyBounds, 1, 0, 3, 3, List.of());
        VoxelSceneSnapshot badSnap = new VoxelSceneSnapshot(0, 0, List.of(badChunk), emptyBounds, 1, 0, 3, 3, List.of());

        Path badOutDir = tempDir.resolve("bad_nan");
        assertThrows(java.io.IOException.class,
                () -> GltfSceneExporter.glb().exportScene(badSnap, badOutDir, "bad_nan"));
        try (var stream = Files.list(badOutDir)) {
            assertEquals(List.of(), stream.toList(), "Failed export must clean up all temp files");
        }
    }

    private static VoxelSceneSnapshot singleSolidQuadScene(long originX, long originZ, int rgb, boolean shaded) {
        float[] pos = {0, 0, 0, 1, 0, 0, 1, 1, 0};
        float[] norm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        int[] idx = {0, 1, 2};
        MeshBatch batch = new MeshBatch(RenderLayer.OPAQUE, rgb, 1.0f, 1, pos, norm, idx, new float[0], shaded);
        MeshBounds bounds = new MeshBounds(0, 0, 0, 1, 1, 0);
        ChunkCoordinate coord = new ChunkCoordinate((int) Math.floorDiv(originX, 16L), (int) Math.floorDiv(originZ, 16L));
        ChunkMeshSnapshot chunk = new ChunkMeshSnapshot(
                coord, originX, originZ, List.of(batch), bounds, 1, 0, 3, 3, List.of());
        return new VoxelSceneSnapshot(
                originX, originZ, List.of(chunk), bounds, 1, 0, 3, 3, List.of());
    }

    private static float[] tileUv(TextureAtlas.Tile tile, int atlasW, int atlasH) {
        float u0 = (float) tile.x() / atlasW;
        float v0 = (float) tile.y() / atlasH;
        float u1 = (float) (tile.x() + tile.width()) / atlasW;
        float v1 = (float) (tile.y() + tile.height()) / atlasH;
        return new float[]{u0, v0, u1, v0, u1, v1};
    }

    private static BufferedImage solidImage(int w, int h, int argb) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, argb);
            }
        }
        return img;
    }

    private static float srgbToLinear(int channel8) {
        double c = channel8 / 255.0;
        return (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
    }

    private static JsonObject findMaterialByName(JsonArray mats, String name) {
        for (JsonElement el : mats) {
            JsonObject obj = el.getAsJsonObject();
            if (name.equals(obj.get("name").getAsString())) {
                return obj;
            }
        }
        fail("Missing material: " + name);
        return null;
    }

    private record ParsedGltf(JsonObject json, byte[] bin, int jsonChunkLength, int binChunkLength) {
    }

    private static ParsedGltf parseGlb(byte[] glbBytes) {
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        int magic = buf.getInt();
        int version = buf.getInt();
        int length = buf.getInt();
        assertEquals(0x46546C67, magic);
        assertEquals(2, version);
        assertEquals(glbBytes.length, length);

        int jsonLen = buf.getInt();
        int jsonType = buf.getInt();
        assertEquals(0x4E4F534A, jsonType);
        assertEquals(0, jsonLen % 4);
        byte[] jsonBytes = new byte[jsonLen];
        buf.get(jsonBytes);
        JsonObject root = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();

        int binLen = 0;
        byte[] bin = new byte[0];
        if (buf.hasRemaining()) {
            binLen = buf.getInt();
            int binType = buf.getInt();
            assertEquals(0x004E4942, binType);
            assertEquals(0, binLen % 4);
            bin = new byte[binLen];
            buf.get(bin);
        }
        assertFalse(buf.hasRemaining());
        return new ParsedGltf(root, bin, jsonLen, binLen);
    }

    private static ParsedGltf parseGltfFile(Path gltfFile, Path dir) throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(gltfFile, StandardCharsets.UTF_8)).getAsJsonObject();
        byte[] bin = new byte[0];
        if (root.has("buffers")) {
            JsonObject bufObj = root.getAsJsonArray("buffers").get(0).getAsJsonObject();
            bin = Files.readAllBytes(dir.resolve(bufObj.get("uri").getAsString()));
            assertEquals(bufObj.get("byteLength").getAsInt(), bin.length);
        }
        return new ParsedGltf(root, bin, 0, bin.length);
    }

    private static void verifyAllBufferViews(JsonObject root, int binLength) {
        JsonArray bvs = root.getAsJsonArray("bufferViews");
        for (JsonElement el : bvs) {
            JsonObject bv = el.getAsJsonObject();
            int offset = bv.get("byteOffset").getAsInt();
            int len = bv.get("byteLength").getAsInt();
            assertEquals(0, offset % 4, "bufferView byteOffset must be 4-byte aligned");
            assertTrue(offset >= 0 && len > 0 && offset + len <= binLength,
                    "bufferView exceeds binary buffer bounds");
        }
    }

    private static void verifyPositionMinMax(JsonObject posAcc, float[] data) {
        JsonArray minArr = posAcc.getAsJsonArray("min");
        JsonArray maxArr = posAcc.getAsJsonArray("max");
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < data.length; i += 3) {
            minX = Math.min(minX, data[i]);
            minY = Math.min(minY, data[i + 1]);
            minZ = Math.min(minZ, data[i + 2]);
            maxX = Math.max(maxX, data[i]);
            maxY = Math.max(maxY, data[i + 1]);
            maxZ = Math.max(maxZ, data[i + 2]);
        }
        assertEquals(minX, minArr.get(0).getAsDouble(), 1e-5);
        assertEquals(minY, minArr.get(1).getAsDouble(), 1e-5);
        assertEquals(minZ, minArr.get(2).getAsDouble(), 1e-5);
        assertEquals(maxX, maxArr.get(0).getAsDouble(), 1e-5);
        assertEquals(maxY, maxArr.get(1).getAsDouble(), 1e-5);
        assertEquals(maxZ, maxArr.get(2).getAsDouble(), 1e-5);
    }

    private static float[] readFloatAccessor(JsonObject root, byte[] bin, int accessorIndex, int components) {
        JsonObject acc = root.getAsJsonArray("accessors").get(accessorIndex).getAsJsonObject();
        int bvIdx = acc.get("bufferView").getAsInt();
        int count = acc.get("count").getAsInt();
        JsonObject bv = root.getAsJsonArray("bufferViews").get(bvIdx).getAsJsonObject();
        int offset = bv.get("byteOffset").getAsInt();
        ByteBuffer buf = ByteBuffer.wrap(bin, offset, count * components * 4).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[count * components];
        for (int i = 0; i < out.length; i++) {
            out[i] = buf.getFloat();
        }
        return out;
    }

    private static byte[] readBufferViewBytes(JsonObject root, byte[] bin, int bvIndex) {
        JsonObject bv = root.getAsJsonArray("bufferViews").get(bvIndex).getAsJsonObject();
        int offset = bv.get("byteOffset").getAsInt();
        int len = bv.get("byteLength").getAsInt();
        byte[] out = new byte[len];
        System.arraycopy(bin, offset, out, 0, len);
        return out;
    }
}
