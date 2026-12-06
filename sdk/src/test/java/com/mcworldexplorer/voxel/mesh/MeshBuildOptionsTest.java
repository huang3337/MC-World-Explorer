package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.preview.WorldDimension;
import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.ChunkCoordinate;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.data.ChunkSection;
import com.mcworldexplorer.voxel.data.VoxelChunk;
import com.mcworldexplorer.voxel.io.CancellationSignal;
import com.mcworldexplorer.voxel.io.ChunkLoadResult;
import com.mcworldexplorer.voxel.io.VoxelAreaLoadResult;
import com.mcworldexplorer.voxel.resource.BlockModelResolver;
import com.mcworldexplorer.voxel.resource.BlockResourceSource;
import com.mcworldexplorer.voxel.resource.BlockTextureSet;
import com.mcworldexplorer.voxel.resource.ClientResourceArchive;
import com.mcworldexplorer.voxel.resource.ModelBlockContext;
import com.mcworldexplorer.voxel.resource.ModelRule;
import com.mcworldexplorer.voxel.resource.ModelRuleRegistry;
import com.mcworldexplorer.voxel.resource.ResourceLocation;
import com.mcworldexplorer.voxel.resource.TextureAtlas;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MeshBuildOptionsTest {

    @Test
    void validatesExcludedIdsAndIdentifiesLeafBlocks() {
        MeshBuildOptions defaults = MeshBuildOptions.defaults();
        assertFalse(defaults.capSelectionBoundaries());
        assertFalse(defaults.solidLeaves());
        assertTrue(defaults.excludedBlockIds().isEmpty());

        MeshBuildOptions custom = MeshBuildOptions.builder()
                .capSelectionBoundaries(true)
                .solidLeaves(true)
                .excludeBlockId("minecraft:water")
                .excludeBlockId("minecraft:bedrock")
                .build();
        assertTrue(custom.capSelectionBoundaries());
        assertTrue(custom.solidLeaves());
        assertEquals(List.of("minecraft:bedrock", "minecraft:water"), List.copyOf(custom.excludedBlockIds()));
        assertTrue(custom.isExcluded("minecraft:water"));
        assertFalse(custom.isExcluded("minecraft:stone"));

        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().excludeBlockId("stone"));
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().excludeBlockId("MINECRAFT:stone"));
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().excludeBlockId(" "));

        assertTrue(MeshBuildOptions.isLeafBlock("minecraft:leaves"));
        assertTrue(MeshBuildOptions.isLeafBlock("minecraft:leaves2"));
        assertTrue(MeshBuildOptions.isLeafBlock("minecraft:oak_leaves"));
        assertTrue(MeshBuildOptions.isLeafBlock("modid:maple_leaves"));
        assertFalse(MeshBuildOptions.isLeafBlock("minecraft:oak_log"));
        assertFalse(MeshBuildOptions.isLeafBlock("minecraft:stone"));
    }

    @Test
    void excludedBlocksDisappearAndExposeNeighborStoneFaces() throws Exception {
        ChunkCoordinate target = new ChunkCoordinate(0, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 0, 0);
        VoxelChunk chunk = chunk(0, 0, Map.of(
                index(4, 4, 4), state("minecraft:stone"),
                index(4, 3, 4), state("minecraft:bedrock"),
                index(5, 4, 4), state("minecraft:water")));
        VoxelAreaLoadResult area = area(rect, Map.of(target, ChunkLoadResult.success(target, chunk, 0, 0)));

        MeshBuildOptions excludeBedrockAndWater = MeshBuildOptions.builder()
                .excludeBlockId("minecraft:bedrock")
                .excludeBlockId("minecraft:water")
                .build();

        ChunkMeshSnapshot defaultMesh = new ChunkMesher().build(area, target, CancellationSignal.NONE);
        assertEquals(3, defaultMesh.blockCount());

        ChunkMeshSnapshot filteredMesh = new ChunkMesher(null, excludeBedrockAndWater)
                .build(area, target, CancellationSignal.NONE);
        assertEquals(1, filteredMesh.blockCount());
        assertEquals(6, filteredMesh.faceCount(), "Stone must expose all 6 faces once adjacent bedrock and water are excluded");
        assertEquals(1, filteredMesh.targets().entryCount());

        VoxelSceneSnapshot filteredSnapshot = new VoxelSceneBuilder(null, excludeBedrockAndWater)
                .build(area, CancellationSignal.NONE)
                .snapshot().orElseThrow();
        VoxelTargetIndex targetIndex = new VoxelTargetIndex(filteredSnapshot);
        // Aiming at excluded bedrock (4,3,4) and excluded water (5,4,4) must not hit anything.
        assertTrue(targetIndex.query(4.5, 2.5, 4.5, 0, 1, 0).hit()
                .map(hit -> !hit.entry().original().name().equals("minecraft:bedrock")).orElse(true));
        assertTrue(targetIndex.query(5.5, 4.5, 4.5, 0, 0, 1).hit().isEmpty());
        assertEquals("minecraft:stone",
                targetIndex.query(4.5, 5.5, 4.5, 0, -1, 0).hit().orElseThrow().entry().original().name());

        // Also verify BlockTextureSet skips excluded states during resource preparation.
        BlockResourceSource source = texturedSource(false);
        BlockTextureSet textures = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, excludeBedrockAndWater);
        assertNotNull(textures.surfaces(state("minecraft:stone")));
        assertNull(textures.surfaces(state("minecraft:bedrock")));
    }

    @Test
    void capSelectionBoundariesPreservesBoundaryFacesWithoutBreakingContextualState() throws Exception {
        ChunkCoordinate inside = new ChunkCoordinate(0, 0);
        ChunkCoordinate eastOutside = new ChunkCoordinate(1, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 0, 0);

        // Place boundary stone at x=15 and water at (15,4,6); outside neighbor has solid stone and water.
        VoxelChunk insideChunk = chunk(0, 0, Map.of(
                index(15, 4, 4), state("minecraft:stone"),
                index(15, 4, 6), state("minecraft:water")));
        VoxelChunk outsideChunk = chunk(1, 0, Map.of(
                index(0, 4, 4), state("minecraft:stone"),
                index(0, 4, 6), state("minecraft:water")));
        VoxelAreaLoadResult area = area(rect, Map.of(
                inside, ChunkLoadResult.success(inside, insideChunk, 0, 0),
                eastOutside, ChunkLoadResult.success(eastOutside, outsideChunk, 0, 0)));

        // Solid-color mode
        ChunkMeshSnapshot uncappedSolid = new ChunkMesher(null, MeshBuildOptions.defaults())
                .build(area, inside, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedSolid = new ChunkMesher(null, MeshBuildOptions.builder().capSelectionBoundaries(true).build())
                .build(area, inside, CancellationSignal.NONE);
        assertEquals(uncappedSolid.faceCount() + 2, cappedSolid.faceCount(),
                "Capping must expose east boundary faces for both stone and water");

        // Textured mode + contextual neighbor-dependent blockstate preservation at x=15
        VoxelChunk ctxInside = chunk(0, 0, Map.of(
                index(15, 4, 4), state("minecraft:stone"),
                index(15, 4, 8), state("test:fence_connector")));
        VoxelChunk ctxOutside = chunk(1, 0, Map.of(
                index(0, 4, 4), state("minecraft:stone"),
                index(0, 4, 8), state("minecraft:stone")));
        VoxelAreaLoadResult ctxArea = area(rect, Map.of(
                inside, ChunkLoadResult.success(inside, ctxInside, 0, 0),
                eastOutside, ChunkLoadResult.success(eastOutside, ctxOutside, 0, 0)));

        ModelRuleRegistry fenceRules = contextualEastConnectorRules();
        BlockResourceSource fenceSource = contextualFenceSource();
        BlockTextureSet uncappedTex = BlockTextureSet.load(
                fenceSource, ctxArea, CancellationSignal.NONE, fenceRules,
                BlockTextureSet.PreparationProgress.NONE, MeshBuildOptions.defaults());
        MeshBuildOptions capOptions = MeshBuildOptions.builder().capSelectionBoundaries(true).build();
        BlockTextureSet cappedTex = BlockTextureSet.load(
                fenceSource, ctxArea, CancellationSignal.NONE, fenceRules,
                BlockTextureSet.PreparationProgress.NONE, capOptions);

        // Contextual renderState at boundary must remain identical (east connection preserved).
        BlockState uncappedFenceState = uncappedTex.renderState(state("test:fence_connector"), 15, 4, 8);
        BlockState cappedFenceState = cappedTex.renderState(state("test:fence_connector"), 15, 4, 8);
        assertEquals(uncappedFenceState, cappedFenceState);
        assertEquals(2, cappedTex.surfaces(cappedFenceState).size(),
                "Contextual rule must still observe outside stone and emit post + east arm");

        ChunkMeshSnapshot uncappedTexturedMesh = new ChunkMesher(uncappedTex, MeshBuildOptions.defaults())
                .build(ctxArea, inside, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedTexturedMesh = new ChunkMesher(cappedTex, capOptions)
                .build(ctxArea, inside, CancellationSignal.NONE);
        assertEquals(uncappedTexturedMesh.faceCount() + 2, cappedTexturedMesh.faceCount(),
                "Capping must expose east face of boundary stone and east end of connected fence");
    }

    @Test
    void solidLeavesMakesSolidAndTexturedLeavesOpaqueDarkBackedAndCulled() throws Exception {
        ChunkCoordinate target = new ChunkCoordinate(0, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 0, 0);
        VoxelChunk chunk = chunk(0, 0, Map.of(
                index(4, 4, 4), state("minecraft:oak_leaves"),
                index(5, 4, 4), state("modid:maple_leaves")));
        VoxelAreaLoadResult area = area(rect, Map.of(target, ChunkLoadResult.success(target, chunk, 0, 0)));

        // Solid-color mode
        ChunkMeshSnapshot defaultSolid = new ChunkMesher(null, MeshBuildOptions.defaults())
                .build(area, target, CancellationSignal.NONE);
        assertEquals(12, defaultSolid.faceCount());
        assertTrue(defaultSolid.batches().stream().anyMatch(b -> b.layer() == RenderLayer.CUTOUT));

        MeshBuildOptions solidLeavesOpts = MeshBuildOptions.builder().solidLeaves(true).build();
        ChunkMeshSnapshot solidLeafMesh = new ChunkMesher(null, solidLeavesOpts)
                .build(area, target, CancellationSignal.NONE);
        assertEquals(10, solidLeafMesh.faceCount(), "Adjacent solid leaves must cull shared internal face");
        assertTrue(solidLeafMesh.batches().stream().allMatch(b -> b.layer() == RenderLayer.OPAQUE));

        // Textured mode: white transparent pixels (0x00FFFFFF) must become dark opaque (alpha=255) without bright white spots,
        // and non-leaf block sharing the same texture must remain CUTOUT with distinct atlas tile.
        VoxelChunk mixedChunk = chunk(0, 0, Map.of(
                index(4, 4, 4), state("minecraft:oak_leaves"),
                index(5, 4, 4), state("minecraft:oak_leaves"),
                index(8, 4, 8), state("minecraft:vine")));
        VoxelAreaLoadResult mixedArea = area(rect, Map.of(target, ChunkLoadResult.success(target, mixedChunk, 0, 0)));
        BlockResourceSource texSource = texturedSource(true);

        BlockTextureSet defaultTex = BlockTextureSet.load(
                texSource, mixedArea, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, MeshBuildOptions.defaults());
        BlockTextureSet solidLeafTex = BlockTextureSet.load(
                texSource, mixedArea, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, solidLeavesOpts);

        var leafSurfaces = solidLeafTex.surfaces(state("minecraft:oak_leaves"));
        assertNotNull(leafSurfaces);
        assertTrue(leafSurfaces.stream().allMatch(s -> s.layer() == RenderLayer.OPAQUE));
        var vineSurfaces = solidLeafTex.surfaces(state("minecraft:vine"));
        assertNotNull(vineSurfaces);
        assertTrue(vineSurfaces.stream().allMatch(s -> s.layer() == RenderLayer.CUTOUT));

        // Verify darkened opaque tile pixels in atlas
        TextureAtlas atlas = solidLeafTex.atlas();
        List<TextureAtlas.TileEntry> leafEntries = atlas.entries().stream()
                .filter(e -> ResourceLocation.parse("minecraft:block/leaf_cutout").equals(e.sourceTexture())
                        && e.key().contains("#solid:"))
                .toList();
        assertEquals(1, leafEntries.size());
        int[] leafPixels = atlas.extractTilePixels(leafEntries.getFirst().tile());
        for (int argb : leafPixels) {
            assertEquals(255, (argb >>> 24) & 0xFF, "All solid leaf pixels must have alpha=255");
        }
        // Pixel (0,0) had alpha=0 with 0x00FFFFFF white-transparent backing; opaque color (1,0) was 0xFF408040.
        // Darkened fill = 0.35 * (64, 128, 64) = (22, 45, 22), not white.
        int filled = leafPixels[0];
        assertEquals(0xFF162D16, filled);

        ChunkMeshSnapshot defaultTexturedMesh = new ChunkMesher(defaultTex, MeshBuildOptions.defaults())
                .build(mixedArea, target, CancellationSignal.NONE);
        ChunkMeshSnapshot solidLeafTexturedMesh = new ChunkMesher(solidLeafTex, solidLeavesOpts)
                .build(mixedArea, target, CancellationSignal.NONE);
        assertEquals(defaultTexturedMesh.faceCount() - 2, solidLeafTexturedMesh.faceCount(),
                "Two adjacent solid-leaf cubes must cull the 2 shared internal faces");
    }

    private static BlockResourceSource texturedSource(boolean sharedLeafAndVineTexture) throws Exception {
        BufferedImage leafImg = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        leafImg.setRGB(0, 0, 0x00FFFFFF); // transparent white-backed texel
        leafImg.setRGB(1, 0, 0xFF408040); // opaque green texel
        ByteArrayOutputStream leafPng = new ByteArrayOutputStream();
        ImageIO.write(leafImg, "png", leafPng);

        BufferedImage stoneImg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        stoneImg.setRGB(0, 0, 0xFF808080);
        ByteArrayOutputStream stonePng = new ByteArrayOutputStream();
        ImageIO.write(stoneImg, "png", stonePng);

        Map<String, byte[]> entries = new HashMap<>();
        entries.put("assets/minecraft/textures/block/leaf_cutout.png", leafPng.toByteArray());
        entries.put("assets/minecraft/textures/block/stone.png", stonePng.toByteArray());

        String cubeAll = "{\"textures\":{\"all\":\"%s\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        entries.put("assets/minecraft/blockstates/stone.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/stone.json",
                cubeAll.formatted("minecraft:block/stone").getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/blockstates/bedrock.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/bedrock\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/bedrock.json",
                cubeAll.formatted("minecraft:block/stone").getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/blockstates/oak_leaves.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/oak_leaves\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/oak_leaves.json",
                cubeAll.formatted("minecraft:block/leaf_cutout").getBytes(StandardCharsets.UTF_8));
        if (sharedLeafAndVineTexture) {
            entries.put("assets/minecraft/blockstates/vine.json",
                    "{\"variants\":{\"\":{\"model\":\"minecraft:block/vine\"}}}".getBytes(StandardCharsets.UTF_8));
            entries.put("assets/minecraft/models/block/vine.json",
                    cubeAll.formatted("minecraft:block/leaf_cutout").getBytes(StandardCharsets.UTF_8));
        }
        return inMemorySource(entries);
    }

    private static ModelRuleRegistry contextualEastConnectorRules() {
        ModelRule rule = new ModelRule() {
            @Override
            public ResourceLocation id() {
                return ResourceLocation.parse("test:east_connector");
            }

            @Override
            public String version() {
                return "1.0";
            }

            @Override
            public Set<ResourceLocation> loaders() {
                return Set.of(ResourceLocation.parse("test:east_connector"));
            }

            @Override
            public Set<String> fields() {
                return Set.of("post", "east_arm");
            }

            @Override
            public Set<ModelBlockContext.Offset> neighbors() {
                return Set.of(new ModelBlockContext.Offset(1, 0, 0));
            }

            @Override
            public List<BlockModelResolver.Part> resolve(Context context) throws java.io.IOException {
                try {
                    List<BlockModelResolver.Part> parts = new ArrayList<>(context.child(
                            context.definition().getAsJsonObject("post")));
                    var eastNeighbor = context.blockContext()
                            .map(ctx -> ctx.at(1, 0, 0))
                            .flatMap(ModelBlockContext.Sample::state)
                            .map(BlockState::name)
                            .orElse("");
                    if ("minecraft:stone".equals(eastNeighbor)) {
                        parts.addAll(context.child(context.definition().getAsJsonObject("east_arm")));
                    }
                    return parts;
                } catch (Exception failure) {
                    throw new java.io.IOException("Failed to resolve test connector", failure);
                }
            }
        };
        return ModelRuleRegistry.defaults().with(rule);
    }

    private static BlockResourceSource contextualFenceSource() throws Exception {
        BufferedImage img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFF997755);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(img, "png", png);

        Map<String, byte[]> entries = new HashMap<>();
        entries.put("assets/minecraft/textures/block/planks.png", png.toByteArray());
        String stoneCube = "{\"textures\":{\"all\":\"minecraft:block/planks\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        String fenceModel = "{\"loader\":\"test:east_connector\","
                + "\"post\":{\"textures\":{\"all\":\"minecraft:block/planks\"},\"elements\":[{\"from\":[6,0,6],\"to\":[10,16,10],\"faces\":{\"up\":{\"texture\":\"#all\"}}}]},"
                + "\"east_arm\":{\"textures\":{\"all\":\"minecraft:block/planks\"},\"elements\":[{\"from\":[10,6,7],\"to\":[16,15,9],\"faces\":{\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}}";
        entries.put("assets/minecraft/blockstates/stone.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/stone.json", stoneCube.getBytes(StandardCharsets.UTF_8));
        entries.put("assets/test/blockstates/fence_connector.json",
                "{\"variants\":{\"\":{\"model\":\"test:block/fence_connector\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/test/models/block/fence_connector.json", fenceModel.getBytes(StandardCharsets.UTF_8));
        return inMemorySource(entries);
    }

    @Test
    void validatesYRangeBoundsAndHelpers() {
        MeshBuildOptions defaults = MeshBuildOptions.defaults();
        assertTrue(defaults.minY().isEmpty());
        assertTrue(defaults.maxY().isEmpty());
        assertTrue(defaults.includesY(Integer.MIN_VALUE));
        assertTrue(defaults.includesY(0));
        assertTrue(defaults.includesY(Integer.MAX_VALUE));
        assertTrue(defaults.intersectsSection(-64, -49));

        MeshBuildOptions legacyThreeArg = new MeshBuildOptions(true, false, Set.of("minecraft:water"));
        assertTrue(legacyThreeArg.minY().isEmpty());
        assertTrue(legacyThreeArg.maxY().isEmpty());

        MeshBuildOptions negativeRange = MeshBuildOptions.builder()
                .yRange(-64, -1)
                .build();
        assertEquals(-64, negativeRange.minY().orElseThrow());
        assertEquals(-1, negativeRange.maxY().orElseThrow());
        assertFalse(negativeRange.includesY(-65));
        assertTrue(negativeRange.includesY(-64));
        assertTrue(negativeRange.includesY(-1));
        assertFalse(negativeRange.includesY(0));
        assertFalse(negativeRange.intersectsSection(-80, -65));
        assertTrue(negativeRange.intersectsSection(-80, -64));
        assertTrue(negativeRange.intersectsSection(-16, -1));
        assertFalse(negativeRange.intersectsSection(0, 15));
        assertFalse(negativeRange.intersectsSection(-10, -20));

        MeshBuildOptions minOnly = MeshBuildOptions.builder().minY(10).maxY(20).clearMaxY().build();
        assertEquals(10, minOnly.minY().orElseThrow());
        assertTrue(minOnly.maxY().isEmpty());
        assertFalse(minOnly.includesY(9));
        assertTrue(minOnly.includesY(10));
        assertTrue(minOnly.includesY(1000));
        assertFalse(minOnly.intersectsSection(-16, -1));
        assertTrue(minOnly.intersectsSection(0, 15));

        MeshBuildOptions maxOnly = MeshBuildOptions.builder().minY(10).maxY(20).clearMinY().build();
        assertTrue(maxOnly.minY().isEmpty());
        assertEquals(20, maxOnly.maxY().orElseThrow());
        assertTrue(maxOnly.includesY(-100));
        assertTrue(maxOnly.includesY(20));
        assertFalse(maxOnly.includesY(21));
        assertTrue(maxOnly.intersectsSection(16, 31));
        assertFalse(maxOnly.intersectsSection(32, 47));

        assertThrows(IllegalArgumentException.class,
                () -> new MeshBuildOptions(false, false, Set.of(), 10, 9));
        assertThrows(IllegalArgumentException.class,
                () -> MeshBuildOptions.builder().yRange(10, 9));
        assertThrows(IllegalArgumentException.class,
                () -> MeshBuildOptions.builder().minY(10).maxY(9).build());

        MeshBuildOptions sameRange = new MeshBuildOptions(false, false, Set.of(), -64, -1);
        assertEquals(negativeRange, sameRange);
        assertEquals(negativeRange.hashCode(), sameRange.hashCode());
        assertNotEquals(defaults, negativeRange);
        assertTrue(negativeRange.toString().contains("minY=-64"));
        assertTrue(negativeRange.toString().contains("maxY=-1"));
    }

    @Test
    void yRangeClipsMultiLayerChunkWithUncappedOcclusionAndCappedSealing() throws Exception {
        ChunkCoordinate target = new ChunkCoordinate(0, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 0, 0);
        Map<Integer, BlockState> sec0Blocks = new LinkedHashMap<>();
        for (int y = 0; y <= 3; y++) {
            sec0Blocks.put(index(4, y, 4), state("minecraft:bedrock"));
        }
        for (int y = 4; y <= 7; y++) {
            sec0Blocks.put(index(4, y, 4), state("minecraft:stone"));
        }
        for (int y = 8; y <= 11; y++) {
            sec0Blocks.put(index(4, y, 4), state("minecraft:oak_planks"));
        }
        VoxelChunk multiSectionChunk = new VoxelChunk(0, 0, List.of(
                section(0, sec0Blocks),
                section(1, Map.of(index(4, 4, 4), state("minecraft:gold_block")))));
        VoxelAreaLoadResult area = area(rect, Map.of(target, ChunkLoadResult.success(target, multiSectionChunk, 0, 0)));

        MeshBuildOptions uncappedOpts = MeshBuildOptions.builder().yRange(4, 7).build();
        MeshBuildOptions cappedOpts = MeshBuildOptions.builder().yRange(4, 7).capSelectionBoundaries(true).build();

        // Solid-color mode
        ChunkMeshSnapshot uncappedSolid = new ChunkMesher(null, uncappedOpts).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedSolid = new ChunkMesher(null, cappedOpts).build(area, target, CancellationSignal.NONE);
        assertEquals(4, uncappedSolid.blockCount());
        assertEquals(4.0, uncappedSolid.bounds().minY(), 1e-6);
        assertEquals(8.0, uncappedSolid.bounds().maxY(), 1e-6);
        assertEquals(16, uncappedSolid.faceCount(), "Uncapped Y=4..7 column must be occluded by Y=3 bedrock and Y=8 oak_planks");
        assertEquals(0, countFacesWithNormalY(uncappedSolid, -1.0f));
        assertEquals(0, countFacesWithNormalY(uncappedSolid, 1.0f));

        assertEquals(4, cappedSolid.blockCount());
        assertEquals(4.0, cappedSolid.bounds().minY(), 1e-6);
        assertEquals(8.0, cappedSolid.bounds().maxY(), 1e-6);
        assertEquals(18, cappedSolid.faceCount(), "Capped Y=4..7 column must preserve bottom cap at Y=4 and top cap at Y=7");
        assertEquals(1, countFacesWithNormalY(cappedSolid, -1.0f));
        assertEquals(1, countFacesWithNormalY(cappedSolid, 1.0f));

        // Textured mode: adjacent Y=3 and Y=8 blocks must be prepared for neighbor occlusion while distant section 1 is skipped.
        BlockResourceSource source = multiLayerSource();
        BlockTextureSet uncappedTex = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, uncappedOpts);
        assertNotNull(uncappedTex.surfaces(state("minecraft:stone")));
        assertNotNull(uncappedTex.surfaces(state("minecraft:bedrock")));
        assertNotNull(uncappedTex.surfaces(state("minecraft:oak_planks")));
        assertNull(uncappedTex.surfaces(state("minecraft:gold_block")));

        ChunkMeshSnapshot uncappedTextured = new ChunkMesher(uncappedTex, uncappedOpts).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedTextured = new ChunkMesher(uncappedTex, cappedOpts).build(area, target, CancellationSignal.NONE);
        assertEquals(16, uncappedTextured.faceCount());
        assertEquals(0, countFacesWithNormalY(uncappedTextured, -1.0f));
        assertEquals(0, countFacesWithNormalY(uncappedTextured, 1.0f));
        assertEquals(18, cappedTextured.faceCount());
        assertEquals(1, countFacesWithNormalY(cappedTextured, -1.0f));
        assertEquals(1, countFacesWithNormalY(cappedTextured, 1.0f));
    }

    @Test
    void yRangeFluidClippingPreservesSurfaceHeightAndBoundaryCaps() throws Exception {
        ChunkCoordinate target = new ChunkCoordinate(0, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 0, 0);
        Map<Integer, BlockState> sec3Blocks = new LinkedHashMap<>();
        // Section Y=3 covers world Y=48..63; localY 11=Y59 stone, localY 12..15=Y60..63 water
        sec3Blocks.put(index(4, 11, 4), state("minecraft:stone"));
        for (int ly = 12; ly <= 15; ly++) {
            sec3Blocks.put(index(4, ly, 4), new BlockState("minecraft:water", Map.of("level", "0")));
        }
        VoxelChunk fluidChunk = new VoxelChunk(0, 0, List.of(section(3, sec3Blocks)));
        VoxelAreaLoadResult area = area(rect, Map.of(target, ChunkLoadResult.success(target, fluidChunk, 0, 0)));
        BlockResourceSource source = fluidAndStoneSource();

        // Case 1: Clip [60, 63] where Y=59 is stone and Y=64 is air -> water surface height matches unclipped world geometry.
        BlockTextureSet unclippedTex = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, MeshBuildOptions.defaults());
        ChunkMeshSnapshot unclippedMesh = new ChunkMesher(unclippedTex, MeshBuildOptions.defaults())
                .build(area, target, CancellationSignal.NONE);
        double expectedWaterSurfaceY = unclippedMesh.bounds().maxY();
        assertTrue(expectedWaterSurfaceY > 63.5 && expectedWaterSurfaceY < 63.9);

        MeshBuildOptions fullWaterUncapped = MeshBuildOptions.builder().yRange(60, 63).build();
        MeshBuildOptions fullWaterCapped = MeshBuildOptions.builder().yRange(60, 63).capSelectionBoundaries(true).build();
        BlockTextureSet tex60to63 = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, fullWaterUncapped);

        ChunkMeshSnapshot mesh60to63Uncapped = new ChunkMesher(tex60to63, fullWaterUncapped).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot mesh60to63Capped = new ChunkMesher(tex60to63, fullWaterCapped).build(area, target, CancellationSignal.NONE);
        assertEquals(4, mesh60to63Uncapped.blockCount());
        assertEquals(expectedWaterSurfaceY, mesh60to63Uncapped.bounds().maxY(), 1e-6);
        assertEquals(0, countFacesWithNormalY(mesh60to63Uncapped, -1.0f));
        assertEquals(1, countFacesWithNormalY(mesh60to63Uncapped, 1.0f));
        assertEquals(1, countFacesWithNormalY(mesh60to63Capped, -1.0f));
        assertEquals(1, countFacesWithNormalY(mesh60to63Capped, 1.0f));
        assertEquals(mesh60to63Uncapped.faceCount() + 1, mesh60to63Capped.faceCount());

        // Case 2: Clip [60, 62] where real-world Y=63 is also water -> Y=62 keeps full height (63.0) and caps top only when enabled.
        MeshBuildOptions midWaterUncapped = MeshBuildOptions.builder().yRange(60, 62).build();
        MeshBuildOptions midWaterCapped = MeshBuildOptions.builder().yRange(60, 62).capSelectionBoundaries(true).build();
        BlockTextureSet tex60to62 = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, midWaterUncapped);

        ChunkMeshSnapshot mesh60to62Uncapped = new ChunkMesher(tex60to62, midWaterUncapped).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot mesh60to62Capped = new ChunkMesher(tex60to62, midWaterCapped).build(area, target, CancellationSignal.NONE);
        assertEquals(3, mesh60to62Uncapped.blockCount());
        assertEquals(63.0, mesh60to62Uncapped.bounds().maxY(), 1e-4);
        assertEquals(0, countFacesWithNormalY(mesh60to62Uncapped, -1.0f));
        assertEquals(0, countFacesWithNormalY(mesh60to62Uncapped, 1.0f));
        assertEquals(1, countFacesWithNormalY(mesh60to62Capped, -1.0f));
        assertEquals(1, countFacesWithNormalY(mesh60to62Capped, 1.0f));
        assertEquals(63.0, mesh60to62Capped.bounds().maxY(), 1e-4);
        assertEquals(mesh60to62Uncapped.faceCount() + 2, mesh60to62Capped.faceCount());
    }

    @Test
    void validatesThreeAxisBoxConstructorsHelpersAndLargeCoordinates() {
        MeshBuildOptions defaults = MeshBuildOptions.defaults();
        assertTrue(defaults.minX().isEmpty());
        assertTrue(defaults.maxX().isEmpty());
        assertTrue(defaults.minZ().isEmpty());
        assertTrue(defaults.maxZ().isEmpty());
        assertTrue(defaults.includesX(Long.MIN_VALUE));
        assertTrue(defaults.includesZ(Long.MAX_VALUE));
        assertTrue(defaults.includesBlock(16_000_005L, 64, -16_000_005L));
        assertTrue(defaults.intersectsChunk(1_000_000, -1_000_000));
        assertTrue(defaults.intersectsSection(1_000_000, -64, 319, -1_000_000));

        MeshBuildOptions legacyThreeArg = new MeshBuildOptions(true, false, Set.of("minecraft:water"));
        MeshBuildOptions legacyFiveArg = new MeshBuildOptions(true, false, Set.of("minecraft:water"), 10, 20);
        MeshBuildOptions fullEquivalent = new MeshBuildOptions(
                true, false, Set.of("minecraft:water"), null, null, 10, 20, null, null);
        assertTrue(legacyThreeArg.minX().isEmpty());
        assertEquals(legacyFiveArg, fullEquivalent);
        assertEquals(legacyFiveArg.hashCode(), fullEquivalent.hashCode());

        // Million-level coordinates (chunk 1_000_000 covers X=[16_000_000..16_000_015])
        MeshBuildOptions millionBox = MeshBuildOptions.builder()
                .blockBox(16_000_002L, -10, -16_000_010L, 16_000_018L, 20, -15_999_990L)
                .build();
        assertEquals(16_000_002L, millionBox.minX().orElseThrow());
        assertEquals(16_000_018L, millionBox.maxX().orElseThrow());
        assertEquals(-10, millionBox.minY().orElseThrow());
        assertEquals(20, millionBox.maxY().orElseThrow());
        assertEquals(-16_000_010L, millionBox.minZ().orElseThrow());
        assertEquals(-15_999_990L, millionBox.maxZ().orElseThrow());

        assertFalse(millionBox.includesBlock(16_000_001L, 0, -16_000_000L));
        assertTrue(millionBox.includesBlock(16_000_002L, -10, -16_000_010L));
        assertTrue(millionBox.includesBlock(16_000_018L, 20, -15_999_990L));
        assertFalse(millionBox.includesBlock(16_000_019L, 0, -16_000_000L));
        assertFalse(millionBox.includesBlock(16_000_010L, 21, -16_000_000L));
        assertFalse(millionBox.includesBlock(16_000_010L, 0, -15_999_989L));

        assertFalse(millionBox.intersectsChunk(999_999, -1_000_000));
        assertTrue(millionBox.intersectsChunk(1_000_000, -1_000_001));
        assertTrue(millionBox.intersectsChunk(1_000_001, -1_000_000));
        assertFalse(millionBox.intersectsChunk(1_000_002, -1_000_000));
        assertFalse(millionBox.intersectsChunk(1_000_000, -999_999));

        assertTrue(millionBox.intersectsSection(1_000_000, -16, -1, -1_000_000));
        assertFalse(millionBox.intersectsSection(1_000_000, -32, -17, -1_000_000));
        assertFalse(millionBox.intersectsSection(1_000_002, 0, 15, -1_000_000));

        assertTrue(millionBox.intersectsChunkRange(ChunkRectangle.target(999_999, -1_000_002, 1_000_000, -1_000_001)));
        assertFalse(millionBox.intersectsChunkRange(ChunkRectangle.target(999_998, -1_000_002, 999_999, -1_000_001)));

        // Long extreme boundary tests
        MeshBuildOptions extremeMinMax = MeshBuildOptions.builder()
                .xRange(Long.MIN_VALUE, Long.MAX_VALUE)
                .zRange(Long.MIN_VALUE, Long.MAX_VALUE)
                .build();
        assertTrue(extremeMinMax.includesX(Long.MIN_VALUE));
        assertTrue(extremeMinMax.includesX(Long.MAX_VALUE));
        assertTrue(extremeMinMax.intersectsChunk(Integer.MIN_VALUE / 16, Integer.MAX_VALUE / 16));

        // clearMinX/MaxX/MinZ/MaxZ
        MeshBuildOptions cleared = MeshBuildOptions.builder()
                .xRange(10L, 20L)
                .zRange(-5L, 5L)
                .clearMinX()
                .clearMaxZ()
                .build();
        assertTrue(cleared.minX().isEmpty());
        assertEquals(20L, cleared.maxX().orElseThrow());
        assertEquals(-5L, cleared.minZ().orElseThrow());
        assertTrue(cleared.maxZ().isEmpty());
        assertTrue(cleared.includesBlock(-1_000_000L, 0, 1_000_000L));
        assertFalse(cleared.includesBlock(21L, 0, 0L));
        assertFalse(cleared.includesBlock(0L, 0, -6L));

        // Validation failures on X/Y/Z and atomic blockBox failure check
        assertThrows(IllegalArgumentException.class,
                () -> new MeshBuildOptions(false, false, Set.of(), 5L, 4L, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new MeshBuildOptions(false, false, Set.of(), null, null, null, null, 5L, 4L));
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().xRange(10L, 9L));
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().zRange(10L, 9L));
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().minX(10L).maxX(9L).build());
        assertThrows(IllegalArgumentException.class, () -> MeshBuildOptions.builder().minZ(10L).maxZ(9L).build());

        MeshBuildOptions.Builder partialBuilder = MeshBuildOptions.builder().xRange(1L, 2L).yRange(3, 4).zRange(5L, 6L);
        assertThrows(IllegalArgumentException.class, () -> partialBuilder.blockBox(10L, 0, 0L, 20L, 5, -1L));
        MeshBuildOptions untouched = partialBuilder.build();
        assertEquals(1L, untouched.minX().orElseThrow());
        assertEquals(2L, untouched.maxX().orElseThrow());
        assertEquals(5L, untouched.minZ().orElseThrow());
        assertEquals(6L, untouched.maxZ().orElseThrow());
        assertTrue(untouched.toString().contains("minX=1"));
        assertTrue(untouched.toString().contains("maxZ=6"));
    }

    @Test
    void threeDimensionalBoxClipsSolidTexturedAndFluidBlocksWithOneBlockCollectBuffer() throws Exception {
        ChunkCoordinate target = new ChunkCoordinate(0, 0);
        ChunkCoordinate outsideTarget = new ChunkCoordinate(1, 0);
        ChunkRectangle rect = ChunkRectangle.target(0, 0, 1, 0);

        // Build a 3x3x3 stone core at [4..6] x [4..6] x [4..6] completely surrounded by bedrock at [3..7]^3 shell,
        // plus a distant gold_block at (12, 4, 12) and a block in chunk (1,0).
        Map<Integer, BlockState> sec0 = new LinkedHashMap<>();
        for (int y = 3; y <= 7; y++) {
            for (int z = 3; z <= 7; z++) {
                for (int x = 3; x <= 7; x++) {
                    boolean inCore = x >= 4 && x <= 6 && y >= 4 && y <= 6 && z >= 4 && z <= 6;
                    sec0.put(index(x, y, z), state(inCore ? "minecraft:stone" : "minecraft:bedrock"));
                }
            }
        }
        sec0.put(index(12, 4, 12), state("minecraft:gold_block"));
        VoxelChunk c0 = chunk(0, 0, sec0);
        VoxelChunk c1 = chunk(1, 0, Map.of(index(2, 4, 2), state("minecraft:oak_planks")));
        VoxelAreaLoadResult area = area(rect, Map.of(
                target, ChunkLoadResult.success(target, c0, 0, 0),
                outsideTarget, ChunkLoadResult.success(outsideTarget, c1, 0, 0)));

        MeshBuildOptions uncappedBox = MeshBuildOptions.builder().blockBox(4L, 4, 4L, 6L, 6, 6L).build();
        MeshBuildOptions cappedBox = MeshBuildOptions.builder()
                .blockBox(4L, 4, 4L, 6L, 6, 6L)
                .capSelectionBoundaries(true)
                .build();

        // 1. Solid mode: uncapped is occluded on all 6 faces by bedrock shell; capped seals all 6 cut planes (6 * 9 = 54 faces)
        ChunkMeshSnapshot uncappedSolid = new ChunkMesher(null, uncappedBox).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedSolid = new ChunkMesher(null, cappedBox).build(area, target, CancellationSignal.NONE);
        assertEquals(27, uncappedSolid.blockCount());
        assertEquals(0, uncappedSolid.faceCount());
        assertEquals(27, cappedSolid.blockCount());
        assertEquals(54, cappedSolid.faceCount());
        assertEquals(4.0, cappedSolid.bounds().minX(), 1e-6);
        assertEquals(7.0, cappedSolid.bounds().maxX(), 1e-6);
        assertEquals(4.0, cappedSolid.bounds().minZ(), 1e-6);
        assertEquals(7.0, cappedSolid.bounds().maxZ(), 1e-6);

        // Non-intersecting chunk returns empty snapshot immediately
        ChunkMeshSnapshot skippedChunk = new ChunkMesher(null, cappedBox).build(area, outsideTarget, CancellationSignal.NONE);
        assertEquals(0, skippedChunk.blockCount());
        assertEquals(0, skippedChunk.faceCount());

        // 2. Textured mode: 1-block buffer loads bedrock at [3..7] for occlusion, skips gold_block & oak_planks
        BlockResourceSource source = multiLayerSource();
        BlockTextureSet tex = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, uncappedBox);
        assertNotNull(tex.surfaces(state("minecraft:stone")));
        assertNotNull(tex.surfaces(state("minecraft:bedrock")));
        assertNull(tex.surfaces(state("minecraft:gold_block")));
        assertNull(tex.surfaces(state("minecraft:oak_planks")));

        ChunkMeshSnapshot uncappedTex = new ChunkMesher(tex, uncappedBox).build(area, target, CancellationSignal.NONE);
        ChunkMeshSnapshot cappedTex = new ChunkMesher(tex, cappedBox).build(area, target, CancellationSignal.NONE);
        assertEquals(0, uncappedTex.faceCount());
        assertEquals(54, cappedTex.faceCount());

        // Saturating Long.MIN_VALUE / Long.MAX_VALUE collect buffer does not overflow
        MeshBuildOptions extremeCollectOpts = MeshBuildOptions.builder()
                .xRange(Long.MIN_VALUE, Long.MAX_VALUE)
                .zRange(Long.MIN_VALUE, Long.MAX_VALUE)
                .build();
        BlockTextureSet extremeTex = BlockTextureSet.load(
                source, area, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, extremeCollectOpts);
        assertNotNull(extremeTex.surfaces(state("minecraft:gold_block")));

        // 3. Fluid X/Z clipping preserves real-world surface height and caps X cut face
        Map<Integer, BlockState> fluidSec = new LinkedHashMap<>();
        fluidSec.put(index(4, 10, 4), new BlockState("minecraft:water", Map.of("level", "0")));
        fluidSec.put(index(5, 10, 4), new BlockState("minecraft:water", Map.of("level", "0")));
        VoxelChunk fluidChunk = new VoxelChunk(0, 0, List.of(section(3, fluidSec))); // Y=58
        ChunkRectangle singleRect = ChunkRectangle.target(0, 0, 0, 0);
        VoxelAreaLoadResult fluidArea = area(singleRect, Map.of(target, ChunkLoadResult.success(target, fluidChunk, 0, 0)));
        BlockResourceSource fluidSource = fluidAndStoneSource();

        MeshBuildOptions xWaterUncapped = MeshBuildOptions.builder().blockBox(4L, 58, 4L, 4L, 58, 4L).build();
        MeshBuildOptions xWaterCapped = MeshBuildOptions.builder().blockBox(4L, 58, 4L, 4L, 58, 4L).capSelectionBoundaries(true).build();
        BlockTextureSet fluidTex = BlockTextureSet.load(
                fluidSource, fluidArea, CancellationSignal.NONE, ModelRuleRegistry.defaults(),
                BlockTextureSet.PreparationProgress.NONE, xWaterUncapped);
        ChunkMeshSnapshot waterUncappedMesh = new ChunkMesher(fluidTex, xWaterUncapped).build(fluidArea, target, CancellationSignal.NONE);
        ChunkMeshSnapshot waterCappedMesh = new ChunkMesher(fluidTex, xWaterCapped).build(fluidArea, target, CancellationSignal.NONE);
        assertEquals(1, waterUncappedMesh.blockCount());
        assertEquals(waterUncappedMesh.faceCount() + 1, waterCappedMesh.faceCount(),
                "Capping must expose east face at X=4 cut plane against adjacent X=5 water");
        assertTrue(waterUncappedMesh.bounds().maxY() > 58.5 && waterUncappedMesh.bounds().maxY() < 58.9);
    }

    private static BlockResourceSource inMemorySource(Map<String, byte[]> entries) {
        return new BlockResourceSource() {
            @Override
            public Optional<byte[]> read(ResourceLocation.Kind kind, ResourceLocation id) {
                return Optional.ofNullable(entries.get(id.entryName(kind)));
            }

            @Override
            public Optional<String> readJson(ResourceLocation.Kind kind, ResourceLocation id) {
                return read(kind, id).map(bytes -> new String(bytes, StandardCharsets.UTF_8));
            }

            @Override
            public ClientResourceArchive.Fingerprint fingerprint() {
                return new ClientResourceArchive.Fingerprint(Path.of("fixture"), 1, 1, "mesh-build-options-test");
            }

            @Override
            public Optional<String> origin(ResourceLocation.Kind kind, ResourceLocation id) {
                return Optional.of("fixture");
            }
        };
    }

    private static VoxelAreaLoadResult area(ChunkRectangle rect, Map<ChunkCoordinate, ChunkLoadResult> overrides) {
        Map<ChunkCoordinate, ChunkLoadResult> results = new LinkedHashMap<>();
        for (ChunkCoordinate coordinate : rect.expanded(1).coordinates()) {
            results.put(coordinate, ChunkLoadResult.withoutChunk(
                    coordinate, com.mcworldexplorer.voxel.io.ChunkLoadStatus.MISSING, "missing", 0, 0));
        }
        results.putAll(overrides);
        Path world = Path.of(".").toAbsolutePath().normalize();
        return new VoxelAreaLoadResult(world, WorldDimension.overworld(world), rect, results);
    }

    private static int countFacesWithNormalY(ChunkMeshSnapshot snapshot, float expectedNy) {
        int triangles = 0;
        for (MeshBatch batch : snapshot.batches()) {
            float[] normals = batch.normals();
            int[] indices = batch.indices();
            for (int i = 0; i < indices.length; i += 3) {
                float ny = normals[indices[i] * 3 + 1];
                if (expectedNy > 0 ? ny > 0.9f : ny < -0.9f) {
                    triangles++;
                }
            }
        }
        return triangles / 2;
    }

    private static BlockResourceSource multiLayerSource() throws Exception {
        BufferedImage stoneImg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        stoneImg.setRGB(0, 0, 0xFF808080);
        ByteArrayOutputStream stonePng = new ByteArrayOutputStream();
        ImageIO.write(stoneImg, "png", stonePng);

        Map<String, byte[]> entries = new HashMap<>();
        entries.put("assets/minecraft/textures/block/stone.png", stonePng.toByteArray());
        String cubeAll = "{\"textures\":{\"all\":\"minecraft:block/stone\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        for (String name : List.of("stone", "bedrock", "oak_planks", "gold_block")) {
            entries.put("assets/minecraft/blockstates/" + name + ".json",
                    ("{\"variants\":{\"\":{\"model\":\"minecraft:block/" + name + "\"}}}").getBytes(StandardCharsets.UTF_8));
            entries.put("assets/minecraft/models/block/" + name + ".json",
                    cubeAll.getBytes(StandardCharsets.UTF_8));
        }
        return inMemorySource(entries);
    }

    private static BlockResourceSource fluidAndStoneSource() throws Exception {
        BufferedImage stoneImg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        stoneImg.setRGB(0, 0, 0xFF808080);
        ByteArrayOutputStream stonePng = new ByteArrayOutputStream();
        ImageIO.write(stoneImg, "png", stonePng);

        BufferedImage waterImg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        waterImg.setRGB(0, 0, 0xC03F76E4);
        ByteArrayOutputStream waterPng = new ByteArrayOutputStream();
        ImageIO.write(waterImg, "png", waterPng);

        Map<String, byte[]> entries = new HashMap<>();
        entries.put("assets/minecraft/textures/block/stone.png", stonePng.toByteArray());
        entries.put("assets/minecraft/textures/block/water_still.png", waterPng.toByteArray());
        entries.put("assets/minecraft/textures/block/water_flow.png", waterPng.toByteArray());
        String cubeAll = "{\"textures\":{\"all\":\"minecraft:block/stone\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        entries.put("assets/minecraft/blockstates/stone.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/stone\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/stone.json", cubeAll.getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/blockstates/water.json",
                "{\"variants\":{\"\":{\"model\":\"minecraft:block/water\"}}}".getBytes(StandardCharsets.UTF_8));
        entries.put("assets/minecraft/models/block/water.json",
                "{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}".getBytes(StandardCharsets.UTF_8));
        return inMemorySource(entries);
    }

    private static VoxelChunk chunk(int chunkX, int chunkZ, Map<Integer, BlockState> blocks) throws Exception {
        return new VoxelChunk(chunkX, chunkZ, List.of(section(0, blocks)));
    }

    private static ChunkSection section(int sectionY, Map<Integer, BlockState> blocks) throws Exception {
        List<BlockState> palette = new ArrayList<>();
        palette.add(BlockState.AIR);
        for (BlockState state : blocks.values()) {
            if (!palette.contains(state)) {
                palette.add(state);
            }
        }
        long[] data = palette.size() == 1 ? new long[0] : new long[256];
        for (Map.Entry<Integer, BlockState> entry : blocks.entrySet()) {
            int paletteIndex = palette.indexOf(entry.getValue());
            setPadded(data, 4, entry.getKey(), paletteIndex);
        }
        return new ChunkSection(sectionY, palette, data);
    }

    private static BlockState state(String name) {
        return new BlockState(name, Map.of());
    }

    private static int index(int x, int y, int z) {
        return y * 256 + z * 16 + x;
    }

    private static void setPadded(long[] data, int bits, int index, int value) {
        int valuesPerLong = Long.SIZE / bits;
        int longIndex = index / valuesPerLong;
        int bitOffset = index % valuesPerLong * bits;
        data[longIndex] |= (long) value << bitOffset;
    }
}
