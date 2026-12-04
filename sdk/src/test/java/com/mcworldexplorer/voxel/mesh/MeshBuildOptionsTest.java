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

    private static VoxelChunk chunk(int chunkX, int chunkZ, Map<Integer, BlockState> blocks) throws Exception {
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
        return new VoxelChunk(chunkX, chunkZ, List.of(new ChunkSection(0, palette, data)));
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
