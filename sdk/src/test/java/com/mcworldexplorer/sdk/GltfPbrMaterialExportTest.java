package com.mcworldexplorer.sdk;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.mesh.BlockMaterialClassifier;
import com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class GltfPbrMaterialExportTest {

    @TempDir
    Path tempDir;

    @Test
    void optionsValidationAndExporterFailFastGuards() throws Exception {
        SceneExportOptions defaults = SceneExportOptions.defaults();
        assertEquals(ExportMaterialProfile.STANDARD, defaults.materialProfile());
        assertEquals(3.0, defaults.emissiveStrength(), 1e-9);

        SceneExportOptions zeroStrength = SceneExportOptions.builder()
                .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                .emissiveStrength(-0.0)
                .build();
        assertEquals(0.0, zeroStrength.emissiveStrength(), 1e-9);
        assertEquals(ExportMaterialProfile.ENHANCED_PBR, zeroStrength.materialProfile());

        SceneExportOptions maxStrength = SceneExportOptions.builder()
                .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                .emissiveStrength(100.0)
                .build();
        assertEquals(100.0, maxStrength.emissiveStrength(), 1e-9);
        assertNotEquals(defaults, maxStrength);
        assertTrue(maxStrength.toString().contains("materialProfile=ENHANCED_PBR"));
        assertTrue(maxStrength.toString().contains("emissiveStrength=100.0"));

        for (double bad : new double[]{-0.1, 100.1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> SceneExportOptions.builder().emissiveStrength(bad),
                    () -> "Expected rejection for emissiveStrength=" + bad);
        }

        Path worldDir = createMixedPbrWorld(tempDir.resolve("guard_world"));
        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        ChunkRectangle area = ChunkRectangle.target(0, 0, 0, 0);
        SceneBuildRequest req = SceneBuildRequest.of(area);

        // WavefrontObjExporter rejects ENHANCED_PBR before any I/O
        Path objDir = tempDir.resolve("obj_pbr_rejected");
        SceneExportOptions pbrOpts = SceneExportOptions.builder()
                .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                .build();
        assertThrows(UnsupportedOperationException.class,
                () -> world.exportScene(req, objDir, "nope", WavefrontObjExporter.instance(), pbrOpts));
        assertFalse(Files.exists(objDir));

        // GltfSceneExporter.exportScene(VoxelSceneSnapshot, ...) rejects ENHANCED_PBR before any I/O
        VoxelSceneSnapshot snapshot = world.buildScene(area);
        for (GltfSceneExporter exporter : List.of(GltfSceneExporter.glb(), GltfSceneExporter.gltf())) {
            Path snapDir = tempDir.resolve("snap_pbr_" + exporter.format().name());
            assertThrows(UnsupportedOperationException.class,
                    () -> exporter.exportScene(snapshot, snapDir, "nope", pbrOpts));
            assertFalse(Files.exists(snapDir));
        }
    }

    @Test
    void classifierCoversVanillaEmissionStatesCustomLightAndPhysicalGroups() {
        // Constant emission levels
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:glowstone"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:sea_lantern"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:lantern"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:fire"), 0).emissionLevel());
        assertEquals(10, BlockMaterialClassifier.classify(state("minecraft:soul_fire"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:end_portal"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:end_gateway"), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:lava_cauldron"), 0).emissionLevel());
        assertEquals(14, BlockMaterialClassifier.classify(state("minecraft:end_rod"), 0).emissionLevel());
        assertEquals(11, BlockMaterialClassifier.classify(state("minecraft:nether_portal"), 0).emissionLevel());
        assertEquals(10, BlockMaterialClassifier.classify(state("minecraft:soul_lantern"), 0).emissionLevel());
        assertEquals(7, BlockMaterialClassifier.classify(state("minecraft:glow_lichen"), 0).emissionLevel());
        assertEquals(6, BlockMaterialClassifier.classify(state("minecraft:sculk_catalyst"), 0).emissionLevel());
        assertEquals(5, BlockMaterialClassifier.classify(state("minecraft:amethyst_cluster"), 0).emissionLevel());
        assertEquals(3, BlockMaterialClassifier.classify(state("minecraft:magma_block"), 0).emissionLevel());
        assertEquals(1, BlockMaterialClassifier.classify(state("minecraft:brown_mushroom"), 0).emissionLevel());

        // Conditional state emission
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:redstone_lamp", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:redstone_lamp", Map.of("lit", "false")), 0).emissionLevel());
        assertEquals(13, BlockMaterialClassifier.classify(state("minecraft:blast_furnace", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:blast_furnace", Map.of("lit", "false")), 0).emissionLevel());
        assertEquals(7, BlockMaterialClassifier.classify(state("minecraft:redstone_torch", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(9, BlockMaterialClassifier.classify(state("minecraft:deepslate_redstone_ore", Map.of("lit", "true")), 0).emissionLevel());

        // Candles & candle cakes
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:candle", Map.of("lit", "false", "candles", "4")), 0).emissionLevel());
        assertEquals(3, BlockMaterialClassifier.classify(state("minecraft:candle", Map.of("lit", "true", "candles", "1")), 0).emissionLevel());
        assertEquals(12, BlockMaterialClassifier.classify(state("minecraft:red_candle", Map.of("lit", "true", "candles", "4")), 0).emissionLevel());
        assertEquals(3, BlockMaterialClassifier.classify(state("minecraft:candle_cake", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(3, BlockMaterialClassifier.classify(state("minecraft:red_candle_cake", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:candle_cake", Map.of("lit", "false")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:red_candle_cake"), 0).emissionLevel());

        // Copper bulbs (with and without waxed_ prefix)
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:copper_bulb", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(12, BlockMaterialClassifier.classify(state("minecraft:waxed_exposed_copper_bulb", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(8, BlockMaterialClassifier.classify(state("minecraft:weathered_copper_bulb", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(4, BlockMaterialClassifier.classify(state("minecraft:oxidized_copper_bulb", Map.of("lit", "true")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:copper_bulb", Map.of("lit", "false")), 0).emissionLevel());

        // Respawn anchor charges 0..4
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:respawn_anchor", Map.of("charges", "0")), 0).emissionLevel());
        assertEquals(3, BlockMaterialClassifier.classify(state("minecraft:respawn_anchor", Map.of("charges", "1")), 0).emissionLevel());
        assertEquals(7, BlockMaterialClassifier.classify(state("minecraft:respawn_anchor", Map.of("charges", "2")), 0).emissionLevel());
        assertEquals(11, BlockMaterialClassifier.classify(state("minecraft:respawn_anchor", Map.of("charges", "3")), 0).emissionLevel());
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:respawn_anchor", Map.of("charges", "4")), 0).emissionLevel());

        // Sea pickle & cave vines
        assertEquals(15, BlockMaterialClassifier.classify(state("minecraft:sea_pickle", Map.of("waterlogged", "true", "pickles", "4")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:sea_pickle", Map.of("waterlogged", "false", "pickles", "4")), 0).emissionLevel());
        assertEquals(14, BlockMaterialClassifier.classify(state("minecraft:cave_vines", Map.of("berries", "true")), 0).emissionLevel());
        assertEquals(0, BlockMaterialClassifier.classify(state("minecraft:cave_vines_plant", Map.of("berries", "false")), 0).emissionLevel());

        // Non-vanilla mod block: zero mod hardcoding, consumes surfaceEmission only
        BlockMaterialClassifier.MaterialProps modProps =
                BlockMaterialClassifier.classify(state("custommod:glow_crystal"), 12);
        assertEquals(12, modProps.emissionLevel());
        assertEquals(0.0f, modProps.metallicFactor(), 1e-6f);
        assertEquals(0.95f, modProps.roughnessFactor(), 1e-6f);

        // Physical metallic / glossy / gem / default groups
        BlockMaterialClassifier.MaterialProps iron = BlockMaterialClassifier.classify(state("minecraft:iron_block"), 0);
        assertTrue(iron.metallicFactor() >= 0.70f && iron.roughnessFactor() <= 0.45f);
        BlockMaterialClassifier.MaterialProps copperFresh = BlockMaterialClassifier.classify(state("minecraft:copper_block"), 0);
        BlockMaterialClassifier.MaterialProps copperOxidized = BlockMaterialClassifier.classify(state("minecraft:oxidized_copper_block"), 0);
        assertTrue(copperFresh.metallicFactor() > copperOxidized.metallicFactor());
        assertTrue(copperFresh.roughnessFactor() < copperOxidized.roughnessFactor());

        BlockMaterialClassifier.MaterialProps glass = BlockMaterialClassifier.classify(state("minecraft:glass"), 0);
        assertEquals(0.0f, glass.metallicFactor(), 1e-6f);
        assertTrue(glass.roughnessFactor() <= 0.35f);
        BlockMaterialClassifier.MaterialProps water = BlockMaterialClassifier.classify(state("minecraft:water"), 0);
        assertEquals(0.0f, water.metallicFactor(), 1e-6f);
        assertTrue(water.roughnessFactor() <= 0.35f);
        BlockMaterialClassifier.MaterialProps bubbleColumn = BlockMaterialClassifier.classify(state("minecraft:bubble_column"), 0);
        assertEquals(0.0f, bubbleColumn.metallicFactor(), 1e-6f);
        assertEquals(0.12f, bubbleColumn.roughnessFactor(), 1e-6f);
        BlockMaterialClassifier.MaterialProps rawCopper = BlockMaterialClassifier.classify(state("minecraft:raw_copper_block"), 0);
        assertEquals(0.70f, rawCopper.metallicFactor(), 1e-6f);
        assertEquals(0.45f, rawCopper.roughnessFactor(), 1e-6f);
        BlockMaterialClassifier.MaterialProps lavaCauldron = BlockMaterialClassifier.classify(state("minecraft:lava_cauldron"), 0);
        assertEquals(15, lavaCauldron.emissionLevel());
        assertEquals(0.70f, lavaCauldron.metallicFactor(), 1e-6f);
        assertEquals(0.45f, lavaCauldron.roughnessFactor(), 1e-6f);

        // Composite fluid surfaces must classify as fluid rather than inheriting host metallic/roughness/emission
        for (BlockState waterloggedHost : List.of(
                state("minecraft:iron_bars", Map.of("waterlogged", "true")),
                state("minecraft:iron_trapdoor", Map.of("waterlogged", "true")),
                state("minecraft:lantern", Map.of("waterlogged", "true")),
                state("minecraft:sea_pickle", Map.of("waterlogged", "true", "pickles", "4")),
                state("minecraft:seagrass"),
                state("custommod:water_coral", Map.of("waterlogged", "true")))) {
            BlockMaterialClassifier.MaterialProps fluidProps =
                    BlockMaterialClassifier.classifySurface(waterloggedHost, true, 0);
            assertEquals(0, fluidProps.emissionLevel(), "Water surface must not inherit host emission: " + waterloggedHost);
            assertEquals(0.0f, fluidProps.metallicFactor(), 1e-6f, "Water surface must not inherit host metallic: " + waterloggedHost);
            assertEquals(0.12f, fluidProps.roughnessFactor(), 1e-6f, "Water surface must use water roughness: " + waterloggedHost);
        }
        BlockMaterialClassifier.MaterialProps hostLanternProps =
                BlockMaterialClassifier.classifySurface(state("minecraft:lantern", Map.of("waterlogged", "true")), false, 0);
        assertEquals(15, hostLanternProps.emissionLevel());
        assertEquals(0.85f, hostLanternProps.metallicFactor(), 1e-6f);
        assertEquals(0.30f, hostLanternProps.roughnessFactor(), 1e-6f);

        BlockMaterialClassifier.MaterialProps lavaSurfaceProps =
                BlockMaterialClassifier.classifySurface(state("minecraft:lava", Map.of("level", "0")), true, 0);
        assertEquals(15, lavaSurfaceProps.emissionLevel());
        assertEquals(0.0f, lavaSurfaceProps.metallicFactor(), 1e-6f);
        assertEquals(0.95f, lavaSurfaceProps.roughnessFactor(), 1e-6f);
        BlockMaterialClassifier.MaterialProps diamond = BlockMaterialClassifier.classify(state("minecraft:diamond_block"), 0);
        assertEquals(0.10f, diamond.metallicFactor(), 1e-6f);
        assertEquals(0.25f, diamond.roughnessFactor(), 1e-6f);
        BlockMaterialClassifier.MaterialProps stone = BlockMaterialClassifier.classify(state("minecraft:stone"), 0);
        assertEquals(0.0f, stone.metallicFactor(), 1e-6f);
        assertTrue(stone.roughnessFactor() >= 0.90f);
    }

    @Test
    void standardProfileRemains100PercentBackwardCompatible() throws Exception {
        Path worldDir = createMixedPbrWorld(tempDir.resolve("std_world"));
        Path instanceDir = tempDir.resolve("std_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createPbrClientJar(instanceDir.resolve("client-1.21.4.jar"));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.21.4")
                .instanceDirectory(instanceDir)
                .build();

        for (ExportGranularity granularity : ExportGranularity.values()) {
            SceneExportOptions opts = SceneExportOptions.builder()
                    .granularity(granularity)
                    .materialProfile(ExportMaterialProfile.STANDARD)
                    .writeMetadataSidecar(true)
                    .build();
            Path outDir = tempDir.resolve("std_" + granularity.name());
            SceneExportResult res = world.exportScene(req, outDir, "std", GltfSceneExporter.glb(), opts);
            JsonObject gltf = parseGlbJson(Files.readAllBytes(res.primaryFile()));

            assertFalse(gltf.has("extensionsRequired"));
            if (gltf.has("extensionsUsed")) {
                for (JsonElement ext : gltf.getAsJsonArray("extensionsUsed")) {
                    assertNotEquals("KHR_materials_emissive_strength", ext.getAsString());
                }
            }
            for (JsonElement matEl : gltf.getAsJsonArray("materials")) {
                JsonObject mat = matEl.getAsJsonObject();
                JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
                assertEquals(0.0, pbr.get("metallicFactor").getAsDouble(), 1e-9);
                assertEquals(1.0, pbr.get("roughnessFactor").getAsDouble(), 1e-9);
                assertFalse(mat.has("emissiveFactor"));
                assertFalse(mat.has("emissiveTexture"));
                if (mat.has("extensions")) {
                    assertFalse(mat.getAsJsonObject("extensions").has("KHR_materials_emissive_strength"));
                }
            }

            JsonObject meta = JsonParser.parseString(
                    Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("STANDARD", meta.getAsJsonObject("options").get("materialProfile").getAsString());
            assertFalse(meta.getAsJsonObject("options").has("emissiveStrength"));
            assertFalse(meta.getAsJsonObject("statistics").has("emissiveMaterialCount"));
        }
    }

    @Test
    void enhancedPbrEmissiveAndPhysicalMaterialsWorkAcrossAllGranularitiesAndTextureModes() throws Exception {
        Path worldDir = createMixedPbrWorld(tempDir.resolve("pbr_world"));
        Path instanceDir = tempDir.resolve("pbr_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createPbrClientJar(instanceDir.resolve("client-1.21.4.jar"));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.21.4")
                .instanceDirectory(instanceDir)
                .build();

        for (ExportGranularity granularity : ExportGranularity.values()) {
            for (ExportTextureMode texMode : ExportTextureMode.values()) {
                SceneExportOptions opts = SceneExportOptions.builder()
                        .granularity(granularity)
                        .textureMode(texMode)
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(4.5)
                        .writeMetadataSidecar(true)
                        .build();
                Path outDir = tempDir.resolve("pbr_" + granularity.name() + "_" + texMode.name());
                GltfSceneExporter exporter = texMode == ExportTextureMode.SEPARATE_TEXTURES
                        ? GltfSceneExporter.gltf()
                        : GltfSceneExporter.glb();
                SceneExportResult res = world.exportScene(req, outDir, "pbr_scene", exporter, opts);
                JsonObject root = texMode == ExportTextureMode.SEPARATE_TEXTURES
                        ? JsonParser.parseString(Files.readString(res.primaryFile(), StandardCharsets.UTF_8)).getAsJsonObject()
                        : parseGlbJson(Files.readAllBytes(res.primaryFile()));

                assertFalse(root.has("extensionsRequired"));
                Set<String> extensionsUsed = readStringArray(root.getAsJsonArray("extensionsUsed"));
                assertTrue(extensionsUsed.contains("KHR_materials_emissive_strength"),
                        "Expected KHR_materials_emissive_strength in extensionsUsed for " + granularity + "/" + texMode);
                assertFalse(extensionsUsed.contains("KHR_materials_unlit"),
                        "ENHANCED_PBR must not emit KHR_materials_unlit for shade=false foliage/water: "
                                + granularity + "/" + texMode);

                int textureCount = root.getAsJsonArray("textures").size();
                Set<String> seenMaterialNames = new HashSet<>();
                int emissiveCount = 0;
                boolean sawFullEmission = false;
                boolean sawModEmission12 = false;
                boolean sawMetallic = false;
                boolean sawGlossy = false;
                boolean sawGem = false;
                boolean sawDefaultStone = false;

                for (JsonElement matEl : root.getAsJsonArray("materials")) {
                    JsonObject mat = matEl.getAsJsonObject();
                    String matName = mat.get("name").getAsString();
                    assertTrue(seenMaterialNames.add(matName),
                            "Duplicate material name in ENHANCED_PBR output: " + matName
                                    + " (" + granularity + "/" + texMode + ")");
                    if (mat.has("extensions")) {
                        assertFalse(mat.getAsJsonObject("extensions").has("KHR_materials_unlit"),
                                "ENHANCED_PBR material must not declare KHR_materials_unlit: " + matName);
                    }
                    JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
                    double metallic = pbr.get("metallicFactor").getAsDouble();
                    double roughness = pbr.get("roughnessFactor").getAsDouble();
                    assertTrue(metallic >= 0.0 && metallic <= 1.0);
                    assertTrue(roughness >= 0.0 && roughness <= 1.0);

                    if (metallic >= 0.70 && roughness <= 0.45) {
                        sawMetallic = true;
                    } else if (metallic == 0.0 && roughness <= 0.35) {
                        sawGlossy = true;
                    } else if (Math.abs(metallic - 0.10) < 1e-6 && Math.abs(roughness - 0.25) < 1e-6) {
                        sawGem = true;
                    } else if (metallic == 0.0 && roughness >= 0.90) {
                        sawDefaultStone = true;
                    }

                    if (mat.has("emissiveFactor")) {
                        emissiveCount++;
                        JsonArray ef = mat.getAsJsonArray("emissiveFactor");
                        assertEquals(3, ef.size());
                        for (JsonElement ch : ef) {
                            double v = ch.getAsDouble();
                            assertTrue(v > 0.0 && v <= 1.0, "emissiveFactor channel out of (0,1]: " + v);
                        }
                        assertTrue(mat.has("emissiveTexture"), "Textured emissive material must bind emissiveTexture");
                        int emTexIdx = mat.getAsJsonObject("emissiveTexture").get("index").getAsInt();
                        assertTrue(emTexIdx >= 0 && emTexIdx < textureCount);

                        JsonObject exts = mat.getAsJsonObject("extensions");
                        assertNotNull(exts);
                        assertFalse(exts.has("KHR_materials_unlit"),
                                "Emissive material must not also declare KHR_materials_unlit");
                        assertEquals(4.5,
                                exts.getAsJsonObject("KHR_materials_emissive_strength").get("emissiveStrength").getAsDouble(),
                                1e-9);

                        double r0 = ef.get(0).getAsDouble();
                        if (Math.abs(r0 - 1.0) < 1e-6) {
                            sawFullEmission = true;
                        } else if (Math.abs(r0 - 12.0 / 15.0) < 1e-6) {
                            sawModEmission12 = true;
                        }
                    }
                }

                assertTrue(emissiveCount >= 2, "Expected >= 2 emissive materials, got " + emissiveCount);
                assertTrue(sawFullEmission, "Expected 15/15 full emission material");
                assertTrue(sawModEmission12, "Expected 12/15 custommod light_emission material");
                assertTrue(sawMetallic && sawGlossy && sawGem && sawDefaultStone,
                        "Expected all 4 physical material groups in " + granularity + "/" + texMode);

                JsonObject meta = JsonParser.parseString(
                        Files.readString(res.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
                assertEquals("ENHANCED_PBR", meta.getAsJsonObject("options").get("materialProfile").getAsString());
                assertEquals(4.5, meta.getAsJsonObject("options").get("emissiveStrength").getAsDouble(), 1e-9);
                assertEquals(emissiveCount, meta.getAsJsonObject("statistics").get("emissiveMaterialCount").getAsInt());
            }
        }
    }

    @Test
    void unlitDarkStatesAndStrengthEdgeCasesBehaveCorrectlyInTexturedAndSolidModes() throws Exception {
        // 1. World containing ONLY unlit states (lit=false / charges=0) + stone
        Path darkWorldDir = createDarkStatesWorld(tempDir.resolve("dark_world"));
        Path instanceDir = tempDir.resolve("dark_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createPbrClientJar(instanceDir.resolve("client-1.21.4.jar"));
        McWorld darkWorld = WorldExplorerSdk.openWorld(darkWorldDir);
        SceneBuildRequest darkReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.21.4")
                .instanceDirectory(instanceDir)
                .build();

        SceneExportResult darkRes = darkWorld.exportScene(
                darkReq,
                tempDir.resolve("dark_out"),
                "dark",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(5.0)
                        .writeMetadataSidecar(true)
                        .build());
        JsonObject darkGltf = parseGlbJson(Files.readAllBytes(darkRes.primaryFile()));
        assertFalse(darkGltf.has("extensionsUsed"));
        for (JsonElement matEl : darkGltf.getAsJsonArray("materials")) {
            JsonObject mat = matEl.getAsJsonObject();
            assertFalse(mat.has("emissiveFactor"), "Unlit redstone_lamp / respawn_anchor(0) / candle must not glow");
            assertFalse(mat.has("emissiveTexture"));
        }
        JsonObject darkMeta = JsonParser.parseString(
                Files.readString(darkRes.metadataFile().orElseThrow(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(0, darkMeta.getAsJsonObject("statistics").get("emissiveMaterialCount").getAsInt());

        // 2. Mixed world with emissiveStrength == 1.0 omits KHR_materials_emissive_strength extension
        Path mixedWorldDir = createMixedPbrWorld(tempDir.resolve("edge_world"));
        McWorld mixedWorld = WorldExplorerSdk.openWorld(mixedWorldDir);
        SceneBuildRequest texReq = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.21.4")
                .instanceDirectory(instanceDir)
                .build();
        SceneExportResult unitRes = mixedWorld.exportScene(
                texReq,
                tempDir.resolve("unit_strength"),
                "unit",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(1.0)
                        .writeMetadataSidecar(true)
                        .build());
        JsonObject unitGltf = parseGlbJson(Files.readAllBytes(unitRes.primaryFile()));
        Set<String> unitExts = readStringArray(unitGltf.getAsJsonArray("extensionsUsed"));
        assertFalse(unitExts.contains("KHR_materials_emissive_strength"),
                "emissiveStrength=1.0 must omit KHR_materials_emissive_strength");
        boolean sawUnitEmissive = false;
        for (JsonElement matEl : unitGltf.getAsJsonArray("materials")) {
            JsonObject mat = matEl.getAsJsonObject();
            if (mat.has("emissiveFactor")) {
                sawUnitEmissive = true;
                assertTrue(mat.has("emissiveTexture"));
                assertFalse(mat.has("extensions"));
            }
        }
        assertTrue(sawUnitEmissive);

        // Emissive-only world (no water) with light_emission=12 must NOT emit KHR_materials_unlit when emissiveStrength != 1.0
        Path emissiveOnlyDir = tempDir.resolve("emissive_only_world");
        Files.createDirectories(emissiveOnlyDir.resolve("region"));
        writeLevelDat(emissiveOnlyDir, "Emissive Only World");
        writeSingleSectionChunk(emissiveOnlyDir.resolve("region/r.0.0.mca"), 4, Map.of(
                blockIndex(2, 0, 2), Map.entry("minecraft:stone", Map.of()),
                blockIndex(4, 0, 2), Map.entry("custommod:glow_crystal", Map.of())));
        McWorld emissiveOnlyWorld = WorldExplorerSdk.openWorld(emissiveOnlyDir);
        SceneExportResult emissiveOnlyRes = emissiveOnlyWorld.exportScene(
                texReq,
                tempDir.resolve("emissive_only_out"),
                "em_only",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(3.0)
                        .build());
        JsonObject emissiveOnlyGltf = parseGlbJson(Files.readAllBytes(emissiveOnlyRes.primaryFile()));
        Set<String> emissiveOnlyExts = readStringArray(emissiveOnlyGltf.getAsJsonArray("extensionsUsed"));
        assertEquals(Set.of("KHR_materials_emissive_strength"), emissiveOnlyExts);
        boolean sawE12Name = false;
        for (JsonElement matEl : emissiveOnlyGltf.getAsJsonArray("materials")) {
            JsonObject mat = matEl.getAsJsonObject();
            String matName = mat.get("name").getAsString();
            if (mat.has("emissiveFactor")) {
                assertFalse(matName.contains("_unlit"), "Emissive material name must not contain _unlit: " + matName);
                assertTrue(matName.contains("_e12"), "Expected _e12 tag in material name: " + matName);
                sawE12Name = true;
            }
        }
        assertTrue(sawE12Name);

        // 3. emissiveStrength == 0.0 disables emission while retaining metallic/roughness PBR factors
        SceneExportResult zeroRes = mixedWorld.exportScene(
                texReq,
                tempDir.resolve("zero_strength"),
                "zero",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(0.0)
                        .writeMetadataSidecar(true)
                        .build());
        JsonObject zeroGltf = parseGlbJson(Files.readAllBytes(zeroRes.primaryFile()));
        Set<String> zeroExts = readStringArray(zeroGltf.getAsJsonArray("extensionsUsed"));
        assertFalse(zeroExts.contains("KHR_materials_emissive_strength"));
        boolean sawZeroIron = false;
        for (JsonElement matEl : zeroGltf.getAsJsonArray("materials")) {
            JsonObject mat = matEl.getAsJsonObject();
            String matName = mat.get("name").getAsString();
            assertFalse(matName.matches(".*_e\\d+.*"), "emissiveStrength=0.0 must not emit _e* suffix: " + matName);
            assertFalse(mat.has("emissiveFactor"));
            assertFalse(mat.has("emissiveTexture"));
            JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
            if (pbr.get("metallicFactor").getAsDouble() >= 0.70) {
                sawZeroIron = true;
            }
        }
        assertTrue(sawZeroIron, "Physical metallic factor must remain active even when emissiveStrength=0.0");

        // Zero emissiveStrength merges stone + glowstone (same physical factors) into 1 material without splitting by emissionLevel
        Path zeroMergeDir = tempDir.resolve("zero_merge_world");
        Files.createDirectories(zeroMergeDir.resolve("region"));
        writeLevelDat(zeroMergeDir, "Zero Merge World");
        writeSingleSectionChunk(zeroMergeDir.resolve("region/r.0.0.mca"), 4, Map.of(
                blockIndex(2, 0, 2), Map.entry("minecraft:stone", Map.of()),
                blockIndex(4, 0, 2), Map.entry("minecraft:glowstone", Map.of())));
        McWorld zeroMergeWorld = WorldExplorerSdk.openWorld(zeroMergeDir);
        SceneExportResult zeroMergeRes = zeroMergeWorld.exportScene(
                texReq,
                tempDir.resolve("zero_merge_out"),
                "zero_merge",
                GltfSceneExporter.glb(),
                SceneExportOptions.builder()
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(0.0)
                        .build());
        JsonObject zeroMergeGltf = parseGlbJson(Files.readAllBytes(zeroMergeRes.primaryFile()));
        assertEquals(1, zeroMergeGltf.getAsJsonArray("materials").size(),
                "stone and glowstone must share one material when emissiveStrength=0.0");
        assertFalse(zeroMergeGltf.getAsJsonArray("materials").get(0).getAsJsonObject().get("name").getAsString().contains("_e"));

        // 4. Solid-color (no client JAR) export across all 4 granularities
        SceneBuildRequest solidReq = SceneBuildRequest.of(ChunkRectangle.target(0, 0, 0, 0));
        for (ExportGranularity g : ExportGranularity.values()) {
            SceneExportResult solidRes = mixedWorld.exportScene(
                    solidReq,
                    tempDir.resolve("solid_pbr_" + g.name()),
                    "solid_pbr",
                    GltfSceneExporter.glb(),
                    SceneExportOptions.builder()
                            .granularity(g)
                            .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                            .emissiveStrength(2.5)
                            .writeMetadataSidecar(true)
                            .build());
            JsonObject solidGltf = parseGlbJson(Files.readAllBytes(solidRes.primaryFile()));
            assertTrue(readStringArray(solidGltf.getAsJsonArray("extensionsUsed"))
                    .contains("KHR_materials_emissive_strength"));
            boolean sawSolidEmissive = false;
            boolean sawSolidMetal = false;
            for (JsonElement matEl : solidGltf.getAsJsonArray("materials")) {
                JsonObject mat = matEl.getAsJsonObject();
                JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
                if (pbr.get("metallicFactor").getAsDouble() >= 0.70) {
                    sawSolidMetal = true;
                }
                if (mat.has("emissiveFactor")) {
                    sawSolidEmissive = true;
                    assertFalse(mat.has("emissiveTexture"), "Solid material must not reference emissiveTexture");
                    for (JsonElement ch : mat.getAsJsonArray("emissiveFactor")) {
                        double v = ch.getAsDouble();
                        assertTrue(v >= 0.0 && v <= 1.0);
                    }
                    assertEquals(2.5, mat.getAsJsonObject("extensions")
                            .getAsJsonObject("KHR_materials_emissive_strength")
                            .get("emissiveStrength").getAsDouble(), 1e-9);
                }
            }
            assertTrue(sawSolidEmissive && sawSolidMetal, "Expected solid emissive + metal for " + g);
        }
    }

    @Test
    void waterloggedFluidSurfacesDoNotInheritHostMetallicRoughnessOrEmissionAcrossAllGranularities() throws Exception {
        Path worldDir = tempDir.resolve("waterlogged_world");
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Waterlogged Fluid PBR World");
        Map<Integer, Map.Entry<String, Map<String, String>>> blocks = new LinkedHashMap<>();
        blocks.put(blockIndex(1, 0, 1), Map.entry("minecraft:water", Map.of("level", "0")));
        blocks.put(blockIndex(3, 0, 1), Map.entry("minecraft:iron_trapdoor", Map.of("waterlogged", "true")));
        blocks.put(blockIndex(5, 0, 1), Map.entry("minecraft:lantern", Map.of("waterlogged", "true")));
        blocks.put(blockIndex(7, 0, 1), Map.entry("minecraft:sea_pickle", Map.of("waterlogged", "true", "pickles", "4")));
        blocks.put(blockIndex(9, 0, 1), Map.entry("minecraft:seagrass", Map.of()));
        blocks.put(blockIndex(11, 0, 1), Map.entry("custommod:water_coral", Map.of("waterlogged", "true")));
        writeSingleSectionChunk(worldDir.resolve("region/r.0.0.mca"), 4, blocks);

        Path instanceDir = tempDir.resolve("waterlogged_instance");
        Files.createDirectories(instanceDir);
        Path clientJar = createPbrClientJar(instanceDir.resolve("client-1.21.4.jar"));

        McWorld world = WorldExplorerSdk.openWorld(worldDir);
        SceneBuildRequest req = SceneBuildRequest.builder(ChunkRectangle.target(0, 0, 0, 0))
                .clientJar(clientJar, "1.21.4")
                .instanceDirectory(instanceDir)
                .build();

        for (ExportGranularity granularity : ExportGranularity.values()) {
            for (ExportTextureMode texMode : ExportTextureMode.values()) {
                SceneExportOptions opts = SceneExportOptions.builder()
                        .granularity(granularity)
                        .textureMode(texMode)
                        .materialProfile(ExportMaterialProfile.ENHANCED_PBR)
                        .emissiveStrength(3.5)
                        .build();
                GltfSceneExporter exporter = texMode == ExportTextureMode.SEPARATE_TEXTURES
                        ? GltfSceneExporter.gltf()
                        : GltfSceneExporter.glb();
                Path outDir = tempDir.resolve("wl_" + granularity.name() + "_" + texMode.name());
                SceneExportResult res = world.exportScene(req, outDir, "wl_scene", exporter, opts);
                JsonObject root = texMode == ExportTextureMode.SEPARATE_TEXTURES
                        ? JsonParser.parseString(Files.readString(res.primaryFile(), StandardCharsets.UTF_8)).getAsJsonObject()
                        : parseGlbJson(Files.readAllBytes(res.primaryFile()));

                int fluidMaterialCount = 0;
                boolean sawHostIronMetal = false;
                boolean sawHostLanternEmissiveMetal = false;
                boolean sawHostSeaPickleEmissive = false;
                for (JsonElement matEl : root.getAsJsonArray("materials")) {
                    JsonObject mat = matEl.getAsJsonObject();
                    String matName = mat.get("name").getAsString();
                    JsonObject pbr = mat.getAsJsonObject("pbrMetallicRoughness");
                    double metallic = pbr.get("metallicFactor").getAsDouble();
                    double roughness = pbr.get("roughnessFactor").getAsDouble();

                    if (matName.contains("_fluid")) {
                        fluidMaterialCount++;
                        assertEquals("BLEND", mat.get("alphaMode").getAsString());
                        assertTrue(mat.get("doubleSided").getAsBoolean());
                        assertEquals(0.0, metallic, 1e-9,
                                "Fluid surface must not inherit host metallicFactor (" + matName + " in " + granularity + "/" + texMode + ")");
                        assertEquals(0.12, roughness, 1e-9,
                                "Fluid surface must use water roughnessFactor=0.12 (" + matName + " in " + granularity + "/" + texMode + ")");
                        assertFalse(mat.has("emissiveFactor"),
                                "Water surface must not inherit host emission (" + matName + " in " + granularity + "/" + texMode + ")");
                        assertFalse(mat.has("emissiveTexture"),
                                "Water surface must not bind emissiveTexture (" + matName + " in " + granularity + "/" + texMode + ")");
                    } else if (Math.abs(metallic - 0.85) < 1e-6 && Math.abs(roughness - 0.30) < 1e-6) {
                        if (mat.has("emissiveFactor")) {
                            sawHostLanternEmissiveMetal = true;
                        } else {
                            sawHostIronMetal = true;
                        }
                    } else if (mat.has("emissiveFactor") && Math.abs(metallic) < 1e-6 && Math.abs(roughness - 0.95) < 1e-6) {
                        sawHostSeaPickleEmissive = true;
                    }
                }

                assertTrue(fluidMaterialCount >= 1, "Expected fluid materials in " + granularity + "/" + texMode);
                if (texMode == ExportTextureMode.BAKED_ATLAS) {
                    assertEquals(1, fluidMaterialCount,
                            "All waterlogged blocks and water must share exactly 1 fluid material in BAKED_ATLAS: " + granularity);
                }
                assertTrue(sawHostIronMetal, "Host iron_trapdoor metallic material must remain intact: " + granularity + "/" + texMode);
                assertTrue(sawHostLanternEmissiveMetal, "Host lantern emissive+metallic material must remain intact: " + granularity + "/" + texMode);
                assertTrue(sawHostSeaPickleEmissive, "Host sea_pickle emissive material must remain intact: " + granularity + "/" + texMode);
            }
        }
    }

    private static Path createMixedPbrWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Mixed PBR World");
        Map<Integer, Map.Entry<String, Map<String, String>>> blocks = new LinkedHashMap<>();
        blocks.put(blockIndex(1, 0, 1), Map.entry("minecraft:stone", Map.of()));
        blocks.put(blockIndex(3, 0, 1), Map.entry("minecraft:iron_block", Map.of()));
        blocks.put(blockIndex(5, 0, 1), Map.entry("minecraft:gold_block", Map.of()));
        blocks.put(blockIndex(7, 0, 1), Map.entry("minecraft:glass", Map.of()));
        blocks.put(blockIndex(9, 0, 1), Map.entry("minecraft:ice", Map.of()));
        blocks.put(blockIndex(11, 0, 1), Map.entry("minecraft:water", Map.of("level", "0")));
        blocks.put(blockIndex(13, 0, 1), Map.entry("minecraft:diamond_block", Map.of()));
        blocks.put(blockIndex(1, 0, 5), Map.entry("minecraft:glowstone", Map.of()));
        blocks.put(blockIndex(3, 0, 5), Map.entry("minecraft:redstone_lamp", Map.of("lit", "true")));
        blocks.put(blockIndex(5, 0, 5), Map.entry("minecraft:redstone_lamp", Map.of("lit", "false")));
        blocks.put(blockIndex(7, 0, 5), Map.entry("minecraft:respawn_anchor", Map.of("charges", "4")));
        blocks.put(blockIndex(9, 0, 5), Map.entry("minecraft:respawn_anchor", Map.of("charges", "0")));
        blocks.put(blockIndex(11, 0, 5), Map.entry("minecraft:lantern", Map.of()));
        blocks.put(blockIndex(13, 0, 5), Map.entry("minecraft:candle", Map.of("lit", "true", "candles", "4")));
        blocks.put(blockIndex(1, 0, 9), Map.entry("custommod:glow_crystal", Map.of()));
        blocks.put(blockIndex(3, 0, 9), Map.entry("minecraft:short_grass", Map.of()));

        writeSingleSectionChunk(worldDir.resolve("region/r.0.0.mca"), 4, blocks);
        return worldDir;
    }

    private static Path createDarkStatesWorld(Path worldDir) throws IOException {
        Files.createDirectories(worldDir.resolve("region"));
        writeLevelDat(worldDir, "Dark States World");
        Map<Integer, Map.Entry<String, Map<String, String>>> blocks = new LinkedHashMap<>();
        blocks.put(blockIndex(2, 0, 2), Map.entry("minecraft:stone", Map.of()));
        blocks.put(blockIndex(4, 0, 2), Map.entry("minecraft:redstone_lamp", Map.of("lit", "false")));
        blocks.put(blockIndex(6, 0, 2), Map.entry("minecraft:respawn_anchor", Map.of("charges", "0")));
        blocks.put(blockIndex(8, 0, 2), Map.entry("minecraft:candle", Map.of("lit", "false", "candles", "4")));
        writeSingleSectionChunk(worldDir.resolve("region/r.0.0.mca"), 4, blocks);
        return worldDir;
    }

    private static Path createPbrClientJar(Path jarPath) throws IOException {
        String cubeAll = "{\"textures\":{\"all\":\"%s\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
                + "\"down\":{\"texture\":\"#all\",\"cullface\":\"down\"},"
                + "\"up\":{\"texture\":\"#all\",\"cullface\":\"up\"},"
                + "\"north\":{\"texture\":\"#all\",\"cullface\":\"north\"},"
                + "\"south\":{\"texture\":\"#all\",\"cullface\":\"south\"},"
                + "\"west\":{\"texture\":\"#all\",\"cullface\":\"west\"},"
                + "\"east\":{\"texture\":\"#all\",\"cullface\":\"east\"}}}]}";
        String glowCrystalModel = "{\"textures\":{\"all\":\"custommod:block/glow_crystal\"},"
                + "\"elements\":[{\"from\":[2,0,2],\"to\":[14,14,14],\"light_emission\":12,\"faces\":{"
                + "\"down\":{\"texture\":\"#all\"},\"up\":{\"texture\":\"#all\"},"
                + "\"north\":{\"texture\":\"#all\"},\"south\":{\"texture\":\"#all\"},"
                + "\"west\":{\"texture\":\"#all\"},\"east\":{\"texture\":\"#all\"}}}]}";
        String shortGrassModel = "{\"textures\":{\"cross\":\"minecraft:block/short_grass\"},"
                + "\"elements\":[{\"from\":[0,0,8],\"to\":[16,16,8],\"shade\":false,\"faces\":{"
                + "\"north\":{\"texture\":\"#cross\"},\"south\":{\"texture\":\"#cross\"}}}]}";
        // Mixed shade=true and shade=false elements inside one emissive block (matching vanilla lantern).
        String lanternModel = "{\"textures\":{\"lantern\":\"minecraft:block/lantern\"},"
                + "\"elements\":["
                + "{\"from\":[5,0,5],\"to\":[11,7,11],\"shade\":true,\"faces\":{"
                + "\"down\":{\"texture\":\"#lantern\"},\"up\":{\"texture\":\"#lantern\"},"
                + "\"north\":{\"texture\":\"#lantern\"},\"south\":{\"texture\":\"#lantern\"},"
                + "\"west\":{\"texture\":\"#lantern\"},\"east\":{\"texture\":\"#lantern\"}}},"
                + "{\"from\":[6,7,8],\"to\":[10,12,8],\"shade\":false,\"faces\":{"
                + "\"north\":{\"texture\":\"#lantern\"},\"south\":{\"texture\":\"#lantern\"}}}]}";

        Map<String, byte[]> entries = new LinkedHashMap<>();
        // resource pack_version 46 >= ELEMENT_EMISSION_FORMAT (35) so light_emission is parsed
        entries.put("version.json", utf8("{\"id\":\"1.21.4\",\"world_version\":4189,\"pack_version\":{\"resource\":46}}"));

        entries.put("assets/minecraft/textures/block/stone.png", solidPng(0xFF808080));
        entries.put("assets/minecraft/textures/block/iron_block.png", solidPng(0xFFD8D8D8));
        entries.put("assets/minecraft/textures/block/gold_block.png", solidPng(0xFFF6D03E));
        entries.put("assets/minecraft/textures/block/glass.png", translucentPng(0x80E0F8FF));
        entries.put("assets/minecraft/textures/block/ice.png", translucentPng(0xB099C8FF));
        entries.put("assets/minecraft/textures/block/water_still.png", translucentPng(0xC03F76E4));
        entries.put("assets/minecraft/textures/block/water_flow.png", translucentPng(0xC03F76E4));
        entries.put("assets/minecraft/textures/block/diamond_block.png", solidPng(0xFF4AE3D9));
        entries.put("assets/minecraft/textures/block/glowstone.png", solidPng(0xFFFFD878));
        entries.put("assets/minecraft/textures/block/redstone_lamp_on.png", solidPng(0xFFFFAA55));
        entries.put("assets/minecraft/textures/block/redstone_lamp.png", solidPng(0xFF6B4428));
        entries.put("assets/minecraft/textures/block/respawn_anchor_on.png", solidPng(0xFFAA44FF));
        entries.put("assets/minecraft/textures/block/respawn_anchor_off.png", solidPng(0xFF282034));
        entries.put("assets/minecraft/textures/block/lantern.png", solidPng(0xFFFFCC66));
        entries.put("assets/minecraft/textures/block/candle.png", solidPng(0xFFE8D0A8));
        entries.put("assets/minecraft/textures/block/short_grass.png", translucentPng(0xFF4C9A2A));
        entries.put("assets/minecraft/textures/block/iron_trapdoor.png", solidPng(0xFFD0D4D8));
        entries.put("assets/minecraft/textures/block/sea_pickle.png", solidPng(0xFF6BB56B));
        entries.put("assets/minecraft/textures/block/seagrass.png", translucentPng(0xFF3E8F4B));
        entries.put("assets/custommod/textures/block/glow_crystal.png", solidPng(0xFF60F0E0));
        entries.put("assets/custommod/textures/block/water_coral.png", translucentPng(0xFFE06080));

        for (String simple : List.of("stone", "iron_block", "gold_block", "glass", "ice", "diamond_block", "glowstone")) {
            entries.put("assets/minecraft/blockstates/" + simple + ".json",
                    utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/" + simple + "\"}}}"));
            entries.put("assets/minecraft/models/block/" + simple + ".json",
                    utf8(cubeAll.formatted("minecraft:block/" + simple)));
        }
        entries.put("assets/minecraft/blockstates/lantern.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/lantern\"}}}"));
        entries.put("assets/minecraft/models/block/lantern.json", utf8(lanternModel));
        entries.put("assets/minecraft/blockstates/short_grass.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/short_grass\"}}}"));
        entries.put("assets/minecraft/models/block/short_grass.json", utf8(shortGrassModel));
        entries.put("assets/minecraft/blockstates/iron_trapdoor.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/iron_trapdoor\"}}}"));
        entries.put("assets/minecraft/models/block/iron_trapdoor.json",
                utf8("{\"textures\":{\"t\":\"minecraft:block/iron_trapdoor\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,3,16],\"faces\":{"
                        + "\"down\":{\"texture\":\"#t\"},\"up\":{\"texture\":\"#t\"},"
                        + "\"north\":{\"texture\":\"#t\"},\"south\":{\"texture\":\"#t\"},"
                        + "\"west\":{\"texture\":\"#t\"},\"east\":{\"texture\":\"#t\"}}}]}"));
        entries.put("assets/minecraft/blockstates/sea_pickle.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/sea_pickle\"}}}"));
        entries.put("assets/minecraft/models/block/sea_pickle.json",
                utf8("{\"textures\":{\"p\":\"minecraft:block/sea_pickle\"},\"elements\":[{\"from\":[6,0,6],\"to\":[10,6,10],\"faces\":{"
                        + "\"down\":{\"texture\":\"#p\"},\"up\":{\"texture\":\"#p\"},"
                        + "\"north\":{\"texture\":\"#p\"},\"south\":{\"texture\":\"#p\"},"
                        + "\"west\":{\"texture\":\"#p\"},\"east\":{\"texture\":\"#p\"}}}]}"));
        entries.put("assets/minecraft/blockstates/seagrass.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/seagrass\"}}}"));
        entries.put("assets/minecraft/models/block/seagrass.json",
                utf8("{\"textures\":{\"cross\":\"minecraft:block/seagrass\"},\"elements\":[{\"from\":[0,0,8],\"to\":[16,12,8],\"shade\":false,\"faces\":{"
                        + "\"north\":{\"texture\":\"#cross\"},\"south\":{\"texture\":\"#cross\"}}}]}"));
        entries.put("assets/custommod/blockstates/water_coral.json",
                utf8("{\"variants\":{\"\":{\"model\":\"custommod:block/water_coral\"}}}"));
        entries.put("assets/custommod/models/block/water_coral.json",
                utf8("{\"textures\":{\"cross\":\"custommod:block/water_coral\"},\"elements\":[{\"from\":[2,0,8],\"to\":[14,10,8],\"shade\":false,\"faces\":{"
                        + "\"north\":{\"texture\":\"#cross\"},\"south\":{\"texture\":\"#cross\"}}}]}"));
        entries.put("assets/minecraft/blockstates/water.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/water\"}}}"));
        entries.put("assets/minecraft/models/block/water.json",
                utf8("{\"textures\":{\"particle\":\"minecraft:block/water_still\"}}"));

        entries.put("assets/minecraft/blockstates/redstone_lamp.json",
                utf8("{\"variants\":{\"lit=false\":{\"model\":\"minecraft:block/redstone_lamp\"},"
                        + "\"lit=true\":{\"model\":\"minecraft:block/redstone_lamp_on\"}}}"));
        entries.put("assets/minecraft/models/block/redstone_lamp.json",
                utf8(cubeAll.formatted("minecraft:block/redstone_lamp")));
        entries.put("assets/minecraft/models/block/redstone_lamp_on.json",
                utf8(cubeAll.formatted("minecraft:block/redstone_lamp_on")));

        entries.put("assets/minecraft/blockstates/respawn_anchor.json",
                utf8("{\"variants\":{\"charges=0\":{\"model\":\"minecraft:block/respawn_anchor_off\"},"
                        + "\"charges=4\":{\"model\":\"minecraft:block/respawn_anchor_on\"}}}"));
        entries.put("assets/minecraft/models/block/respawn_anchor_off.json",
                utf8(cubeAll.formatted("minecraft:block/respawn_anchor_off")));
        entries.put("assets/minecraft/models/block/respawn_anchor_on.json",
                utf8(cubeAll.formatted("minecraft:block/respawn_anchor_on")));

        entries.put("assets/minecraft/blockstates/candle.json",
                utf8("{\"variants\":{\"\":{\"model\":\"minecraft:block/candle\"}}}"));
        entries.put("assets/minecraft/models/block/candle.json",
                utf8(cubeAll.formatted("minecraft:block/candle")));

        entries.put("assets/custommod/blockstates/glow_crystal.json",
                utf8("{\"variants\":{\"\":{\"model\":\"custommod:block/glow_crystal\"}}}"));
        entries.put("assets/custommod/models/block/glow_crystal.json", utf8(glowCrystalModel));

        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return jarPath;
    }

    private static void writeLevelDat(Path worldDir, String levelName) throws IOException {
        CompoundBinaryTag version = CompoundBinaryTag.builder()
                .putString("Name", "1.21.4")
                .putInt("Id", 4189)
                .build();
        CompoundBinaryTag data = CompoundBinaryTag.builder()
                .putString("LevelName", levelName)
                .putInt("GameType", 1)
                .putInt("SpawnX", 8)
                .putInt("SpawnY", 80)
                .putInt("SpawnZ", 8)
                .putLong("LastPlayed", 1_700_000_000_000L)
                .put("Version", version)
                .build();
        CompoundBinaryTag root = CompoundBinaryTag.builder().put("Data", data).build();
        BinaryTagIO.writer().write(root, worldDir.resolve("level.dat"), BinaryTagIO.Compression.GZIP);
    }

    private static void writeSingleSectionChunk(
            Path regionPath,
            int sectionY,
            Map<Integer, Map.Entry<String, Map<String, String>>> blocks) throws IOException {
        List<Map.Entry<String, Map<String, String>>> palette = new ArrayList<>();
        palette.add(Map.entry("minecraft:air", Map.of()));
        for (Map.Entry<String, Map<String, String>> entry : blocks.values()) {
            if (!palette.contains(entry)) {
                palette.add(entry);
            }
        }
        ListBinaryTag.Builder<CompoundBinaryTag> paletteTag = ListBinaryTag.builder(BinaryTagTypes.COMPOUND);
        for (Map.Entry<String, Map<String, String>> entry : palette) {
            CompoundBinaryTag.Builder b = CompoundBinaryTag.builder().putString("Name", entry.getKey());
            if (!entry.getValue().isEmpty()) {
                CompoundBinaryTag.Builder props = CompoundBinaryTag.builder();
                entry.getValue().forEach(props::putString);
                b.put("Properties", props.build());
            }
            paletteTag.add(b.build());
        }
        int bits = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
        int valuesPerLong = Long.SIZE / bits;
        long[] packed = new long[(4096 + valuesPerLong - 1) / valuesPerLong];
        for (Map.Entry<Integer, Map.Entry<String, Map<String, String>>> entry : blocks.entrySet()) {
            int idx = entry.getKey();
            int paletteIdx = palette.indexOf(entry.getValue());
            packed[idx / valuesPerLong] |= (long) paletteIdx << ((idx % valuesPerLong) * bits);
        }

        CompoundBinaryTag section = CompoundBinaryTag.builder()
                .putInt("Y", sectionY)
                .put("block_states", CompoundBinaryTag.builder()
                        .put("palette", paletteTag.build())
                        .putLongArray("data", packed)
                        .build())
                .build();
        CompoundBinaryTag chunkRoot = CompoundBinaryTag.builder()
                .putInt("DataVersion", 4189)
                .putInt("xPos", 0)
                .putInt("zPos", 0)
                .put("sections", ListBinaryTag.builder(BinaryTagTypes.COMPOUND).add(section).build())
                .build();

        ByteArrayOutputStream nbtOut = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(chunkRoot, nbtOut, BinaryTagIO.Compression.NONE);
        byte[] payload = nbtOut.toByteArray();
        int sectors = ((payload.length + 5) + 4095) / 4096;
        ByteBuffer regionBytes = ByteBuffer.allocate((2 + sectors) * 4096);
        regionBytes.putInt(0, (2 << 8) | sectors);
        regionBytes.putInt(4096, 1);
        regionBytes.position(2 * 4096);
        regionBytes.putInt(payload.length + 1).put((byte) 3).put(payload);
        Files.write(regionPath, regionBytes.array());
    }

    private static BlockState state(String name) {
        return new BlockState(name, Map.of());
    }

    private static BlockState state(String name, Map<String, String> properties) {
        return new BlockState(name, properties);
    }

    private static int blockIndex(int x, int y, int z) {
        return y * 256 + z * 16 + x;
    }

    private static Set<String> readStringArray(JsonArray arr) {
        Set<String> out = new HashSet<>();
        if (arr != null) {
            for (JsonElement el : arr) {
                out.add(el.getAsString());
            }
        }
        return out;
    }

    private static JsonObject parseGlbJson(byte[] glbBytes) {
        ByteBuffer buf = ByteBuffer.wrap(glbBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(12);
        int jsonLen = buf.getInt();
        assertEquals(0x4E4F534A, buf.getInt());
        byte[] jsonBytes = new byte[jsonLen];
        buf.get(jsonBytes);
        return JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] solidPng(int argb) throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, argb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static byte[] translucentPng(int argb) throws IOException {
        return solidPng(argb);
    }
}
