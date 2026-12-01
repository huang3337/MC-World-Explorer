package com.mcworldexplorer.voxel.io;

import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.resource.BlockModelResolver;
import com.mcworldexplorer.voxel.resource.BlockResourceSource;
import com.mcworldexplorer.voxel.resource.ClientResourceArchive;
import com.mcworldexplorer.voxel.resource.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class VanillaBlockDefaultsTest {
    private static final List<Integer> HISTORICAL_1_13_TO_1_19_4_VERSIONS = List.of(
            1519, 1628, 1631,
            1952, 1957, 1963, 1968, 1976,
            2225, 2227, 2230,
            2566, 2567, 2578, 2580, 2584, 2586,
            2724, 2730,
            2860, 2865, 2975,
            3105, 3117, 3120, 3218, 3337
    );

    @Test
    void coversAllOfficial113Through1194Releases() {
        for (int dataVersion : HISTORICAL_1_13_TO_1_19_4_VERSIONS) {
            BlockState stairs = VanillaBlockDefaults.resolve("minecraft:oak_stairs", Map.of(), dataVersion);
            assertNotNull(stairs.savedForm(), "Expected SavedForm for DataVersion " + dataVersion);
            assertTrue(stairs.savedForm().defaultsKnown(), "Missing defaults for DataVersion " + dataVersion);
            assertEquals("north", stairs.properties().get("facing"));
            assertEquals("bottom", stairs.properties().get("half"));
            assertEquals("straight", stairs.properties().get("shape"));
            assertEquals("false", stairs.properties().get("waterlogged"));

            BlockState log = VanillaBlockDefaults.resolve("minecraft:oak_log", Map.of(), dataVersion);
            assertNotNull(log.savedForm());
            assertTrue(log.savedForm().defaultsKnown(), "Missing oak_log defaults for DataVersion " + dataVersion);
            assertEquals("y", log.properties().get("axis"));

            BlockState grassBlock = VanillaBlockDefaults.resolve("minecraft:grass_block", Map.of(), dataVersion);
            assertNotNull(grassBlock.savedForm());
            assertTrue(grassBlock.savedForm().defaultsKnown(), "Missing grass_block defaults for DataVersion " + dataVersion);
            assertEquals("false", grassBlock.properties().get("snowy"));
        }
    }

    @Test
    void capturesCrossVersionPropertyTransitionsAndUnknownVersionBoundary() {
        BlockState wall1152 = VanillaBlockDefaults.resolve("minecraft:cobblestone_wall", Map.of(), 2230);
        assertEquals("false", wall1152.properties().get("north"));
        assertEquals("true", wall1152.properties().get("up"));
        assertEquals("false", wall1152.properties().get("waterlogged"));

        BlockState wall1165 = VanillaBlockDefaults.resolve("minecraft:cobblestone_wall", Map.of(), 2586);
        assertEquals("none", wall1165.properties().get("north"));
        assertEquals("true", wall1165.properties().get("up"));

        BlockState rail1165 = VanillaBlockDefaults.resolve("minecraft:rail", Map.of(), 2586);
        assertFalse(rail1165.properties().containsKey("waterlogged"));
        assertEquals("north_south", rail1165.properties().get("shape"));

        BlockState rail1171 = VanillaBlockDefaults.resolve("minecraft:rail", Map.of(), 2730);
        assertEquals("false", rail1171.properties().get("waterlogged"));
        assertEquals("north_south", rail1171.properties().get("shape"));

        for (int unknownVersion : List.of(-1, 999999)) {
            BlockState unknown = VanillaBlockDefaults.resolve("minecraft:oak_stairs", Map.of("facing", "west"), unknownVersion);
            assertNotNull(unknown.savedForm());
            assertFalse(unknown.savedForm().defaultsKnown());
            assertEquals(Map.of("facing", "west"), unknown.properties());
        }
    }

    @Test
    void resolvedHistoricalDefaultsAvoidUnknownDefaultStateFailure() throws Exception {
        BlockResourceSource source = new BlockResourceSource() {
            @Override
            public Optional<byte[]> read(ResourceLocation.Kind kind, ResourceLocation id) {
                return Optional.empty();
            }

            @Override
            public Optional<String> readJson(ResourceLocation.Kind kind, ResourceLocation id) {
                if (kind == ResourceLocation.Kind.BLOCKSTATE && "minecraft:oak_stairs".equals(id.toString())) {
                    return Optional.of("""
                            {
                              "variants": {
                                "facing=north,half=bottom,shape=straight": { "model": "minecraft:block/oak_stairs" }
                              }
                            }
                            """);
                }
                if (kind == ResourceLocation.Kind.MODEL && "minecraft:block/oak_stairs".equals(id.toString())) {
                    return Optional.of("""
                            {
                              "elements": [
                                {
                                  "from": [0, 0, 0],
                                  "to": [16, 16, 16],
                                  "faces": {
                                    "up": { "texture": "#all" }
                                  }
                                }
                              ],
                              "textures": {
                                "all": "minecraft:block/oak_planks"
                              }
                            }
                            """);
                }
                return Optional.empty();
            }

            @Override
            public ClientResourceArchive.Fingerprint fingerprint() {
                return new ClientResourceArchive.Fingerprint(Path.of("synthetic-defaults-test"), 0, 0, "synthetic");
            }
        };

        BlockModelResolver resolver = new BlockModelResolver(source);
        for (int version : List.of(1631, 2586, 3337)) {
            BlockState stairs = VanillaBlockDefaults.resolve("minecraft:oak_stairs", Map.of(), version);
            BlockModelResolver.Result result = resolver.resolve(stairs);
            assertNotEquals(BlockModelResolver.Reason.UNKNOWN_DEFAULT_STATE, result.reason(),
                    "DataVersion " + version + " must not fail with UNKNOWN_DEFAULT_STATE");
            assertTrue(result.resolved(), result.detail());
        }
    }
}
