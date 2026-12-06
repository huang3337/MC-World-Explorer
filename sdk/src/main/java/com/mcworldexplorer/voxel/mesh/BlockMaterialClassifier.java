package com.mcworldexplorer.voxel.mesh;

import com.mcworldexplorer.voxel.data.BlockState;
import com.mcworldexplorer.voxel.data.SavedFluid;

import java.util.Map;
import java.util.Objects;

/**
 * 纯静态数据驱动的方块 PBR 物理属性与自发光亮度分类器（零专有 Mod 硬编码）。
 *
 * <p>对于声明了元素或面级光照（{@code light_emission} / {@code forge_data} / {@code neoforge_data}）的
 * 原版或任意 Mod 方块模型，优先取面级光照与原版静态表中的较高亮度；未在表中登记的非原版方块保持默认
 * 非金属哑光参数并消费其模型声明的面级发光亮度。</p>
 */
public final class BlockMaterialClassifier {
    private static final float DEFAULT_METALLIC = 0.0f;
    private static final float DEFAULT_ROUGHNESS = 0.95f;
    private static final BlockState WATER_FLUID_STATE = new BlockState("minecraft:water", Map.of());
    private static final BlockState LAVA_FLUID_STATE = new BlockState("minecraft:lava", Map.of());

    private static final Map<String, Integer> CONSTANT_EMISSION = Map.ofEntries(
            Map.entry("glowstone", 15),
            Map.entry("sea_lantern", 15),
            Map.entry("shroomlight", 15),
            Map.entry("ochre_froglight", 15),
            Map.entry("verdant_froglight", 15),
            Map.entry("pearlescent_froglight", 15),
            Map.entry("jack_o_lantern", 15),
            Map.entry("lava", 15),
            Map.entry("flowing_lava", 15),
            Map.entry("lava_cauldron", 15),
            Map.entry("fire", 15),
            Map.entry("soul_fire", 10),
            Map.entry("end_portal", 15),
            Map.entry("end_gateway", 15),
            Map.entry("beacon", 15),
            Map.entry("lantern", 15),
            Map.entry("conduit", 15),
            Map.entry("end_rod", 14),
            Map.entry("torch", 14),
            Map.entry("wall_torch", 14),
            Map.entry("soul_lantern", 10),
            Map.entry("soul_torch", 10),
            Map.entry("soul_wall_torch", 10),
            Map.entry("crying_obsidian", 10),
            Map.entry("nether_portal", 11),
            Map.entry("glow_lichen", 7),
            Map.entry("enchanting_table", 7),
            Map.entry("ender_chest", 7),
            Map.entry("sculk_catalyst", 6),
            Map.entry("amethyst_cluster", 5),
            Map.entry("large_amethyst_bud", 4),
            Map.entry("magma_block", 3),
            Map.entry("medium_amethyst_bud", 2),
            Map.entry("small_amethyst_bud", 1),
            Map.entry("brown_mushroom", 1),
            Map.entry("end_portal_frame", 1)
    );

    private static final Map<String, Integer> LIT_EMISSION = Map.of(
            "redstone_lamp", 15,
            "campfire", 15,
            "soul_campfire", 10,
            "furnace", 13,
            "blast_furnace", 13,
            "smoker", 13,
            "redstone_torch", 7,
            "redstone_wall_torch", 7,
            "redstone_ore", 9,
            "deepslate_redstone_ore", 9
    );

    /**
     * 归一化的方块 PBR 材质参数。
     *
     * @param emissionLevel   自发光亮度级（0..15）
     * @param metallicFactor  金属度（0.0..1.0）
     * @param roughnessFactor 粗糙度（0.0..1.0）
     */
    public record MaterialProps(int emissionLevel, float metallicFactor, float roughnessFactor) {
        /** 与 0.9.0–0.9.1 默认导出完全一致的标准参数。 */
        public static final MaterialProps STANDARD = new MaterialProps(0, 0.0f, 1.0f);

        public MaterialProps {
            if (emissionLevel < 0 || emissionLevel > 15) {
                throw new IllegalArgumentException("emissionLevel must be within 0..15: " + emissionLevel);
            }
            if (!Float.isFinite(metallicFactor) || metallicFactor < 0.0f || metallicFactor > 1.0f) {
                throw new IllegalArgumentException("metallicFactor must be within [0, 1]: " + metallicFactor);
            }
            if (!Float.isFinite(roughnessFactor) || roughnessFactor < 0.0f || roughnessFactor > 1.0f) {
                throw new IllegalArgumentException("roughnessFactor must be within [0, 1]: " + roughnessFactor);
            }
        }

        public int metallicMilli() {
            return Math.round(metallicFactor * 1000.0f);
        }

        public int roughnessMilli() {
            return Math.round(roughnessFactor * 1000.0f);
        }
    }

    private BlockMaterialClassifier() {
    }

    /**
     * 结合方块状态、是否为复合流体液面以及模型面声明光照计算增强 PBR 材质参数。
     *
     * <p>当 {@code fluidSurface} 为 {@code true} 时（例如含水铁栅栏、含水灯笼、海草或含水 Mod 方块附加的水体液面），
     * 按 {@link SavedFluid#of(BlockState)} 对应的流体本身分类物理参数与发光属性，避免液面错误继承宿主方块的金属度、
     * 哑光粗糙度或自发光亮度。</p>
     */
    public static MaterialProps classifySurface(BlockState state, boolean fluidSurface, int surfaceEmission) {
        Objects.requireNonNull(state, "state");
        if (fluidSurface) {
            SavedFluid fluid = SavedFluid.of(state);
            if (fluid == SavedFluid.WATER) {
                return classify(WATER_FLUID_STATE, surfaceEmission);
            }
            if (fluid == SavedFluid.LAVA) {
                return classify(LAVA_FLUID_STATE, surfaceEmission);
            }
        }
        return classify(state, surfaceEmission);
    }

    /**
     * 结合方块状态与模型面声明光照计算增强 PBR 材质参数。
     */
    public static MaterialProps classify(BlockState state, int surfaceEmission) {
        Objects.requireNonNull(state, "state");
        int clampedSurface = Math.clamp(surfaceEmission, 0, 15);
        String name = state.name();
        if (!name.startsWith("minecraft:")) {
            return new MaterialProps(clampedSurface, DEFAULT_METALLIC, DEFAULT_ROUGHNESS);
        }
        String path = name.substring("minecraft:".length());
        int emission = Math.clamp(Math.max(clampedSurface, vanillaEmission(path, state)), 0, 15);
        long packedPbr = vanillaSurfacePbr(path);
        float metallic = unpackFirst(packedPbr);
        float roughness = unpackSecond(packedPbr);
        return new MaterialProps(emission, metallic, roughness);
    }

    /**
     * 仅根据方块状态计算原版静态发光亮度（0..15）。
     */
    public static int blockEmission(BlockState state) {
        Objects.requireNonNull(state, "state");
        String name = state.name();
        if (!name.startsWith("minecraft:")) {
            return 0;
        }
        return vanillaEmission(name.substring("minecraft:".length()), state);
    }

    private static int vanillaEmission(String path, BlockState state) {
        Integer constant = CONSTANT_EMISSION.get(path);
        if (constant != null) {
            return constant;
        }
        Integer litLevel = LIT_EMISSION.get(path);
        if (litLevel != null) {
            return isTrue(state, "lit") ? litLevel : 0;
        }
        if ("candle".equals(path) || path.endsWith("_candle")) {
            if (!isTrue(state, "lit")) {
                return 0;
            }
            int count = parseIntProperty(state, "candles", 1, 1, 4);
            return Math.min(12, count * 3);
        }
        if ("candle_cake".equals(path) || path.endsWith("_candle_cake")) {
            return isTrue(state, "lit") ? 3 : 0;
        }
        if (path.endsWith("copper_bulb")) {
            if (!isTrue(state, "lit")) {
                return 0;
            }
            String unwaxed = stripPrefix(path, "waxed_");
            return switch (unwaxed) {
                case "copper_bulb" -> 15;
                case "exposed_copper_bulb" -> 12;
                case "weathered_copper_bulb" -> 8;
                case "oxidized_copper_bulb" -> 4;
                default -> 0;
            };
        }
        if ("respawn_anchor".equals(path)) {
            int charges = parseIntProperty(state, "charges", 0, 0, 4);
            return switch (charges) {
                case 1 -> 3;
                case 2 -> 7;
                case 3 -> 11;
                case 4 -> 15;
                default -> 0;
            };
        }
        if ("sea_pickle".equals(path)) {
            if (!isTrue(state, "waterlogged")) {
                return 0;
            }
            int pickles = parseIntProperty(state, "pickles", 1, 1, 4);
            return 3 + 3 * pickles;
        }
        if ("cave_vines".equals(path) || "cave_vines_plant".equals(path)) {
            return isTrue(state, "berries") ? 14 : 0;
        }
        return 0;
    }

    private static long vanillaSurfacePbr(String path) {
        // 1. 常见金属方块及铁/金/下界合金制品
        switch (path) {
            case "iron_block", "gold_block", "netherite_block",
                    "iron_bars", "iron_door", "iron_trapdoor",
                    "chain", "heavy_weighted_pressure_plate", "light_weighted_pressure_plate",
                    "lightning_rod", "lantern", "soul_lantern" -> {
                return pack(0.85f, 0.30f);
            }
            case "raw_iron_block", "raw_gold_block", "raw_copper_block", "anvil", "chipped_anvil", "damaged_anvil",
                    "hopper", "cauldron", "water_cauldron", "lava_cauldron", "powder_snow_cauldron" -> {
                return pack(0.70f, 0.45f);
            }
            // 3. 宝石与晶体矿块
            case "diamond_block", "emerald_block", "lapis_block",
                    "amethyst_block", "budding_amethyst", "quartz_block",
                    "amethyst_cluster", "large_amethyst_bud", "medium_amethyst_bud", "small_amethyst_bud" -> {
                return pack(0.10f, 0.25f);
            }
            // 2. 光滑透明与反光材质
            case "water", "flowing_water", "bubble_column", "ice", "packed_ice", "blue_ice", "frosted_ice" -> {
                return pack(0.0f, 0.12f);
            }
            case "glass", "tinted_glass", "glass_pane", "nether_portal" -> {
                return pack(0.0f, 0.15f);
            }
            case "smooth_quartz", "smooth_quartz_slab", "smooth_quartz_stairs" -> {
                return pack(0.0f, 0.30f);
            }
            default -> {
            }
        }

        // 铜系列按氧化度分层（支持 waxed_ 前缀）
        String copperPath = stripPrefix(path, "waxed_");
        if (isCopperMetalFamily(copperPath)) {
            if (copperPath.startsWith("oxidized_")) {
                return pack(0.25f, 0.70f);
            }
            if (copperPath.startsWith("weathered_")) {
                return pack(0.45f, 0.55f);
            }
            if (copperPath.startsWith("exposed_")) {
                return pack(0.65f, 0.42f);
            }
            return pack(0.85f, 0.32f);
        }

        // 染色玻璃、釉陶与磨制石材
        if (path.endsWith("_stained_glass") || path.endsWith("_stained_glass_pane")) {
            return pack(0.0f, 0.15f);
        }
        if (path.endsWith("_glazed_terracotta")) {
            return pack(0.0f, 0.25f);
        }
        if (path.startsWith("polished_")) {
            return pack(0.0f, 0.35f);
        }

        return pack(DEFAULT_METALLIC, DEFAULT_ROUGHNESS);
    }

    private static boolean isCopperMetalFamily(String unwaxedPath) {
        String base = unwaxedPath;
        if (base.startsWith("exposed_")) {
            base = base.substring("exposed_".length());
        } else if (base.startsWith("weathered_")) {
            base = base.substring("weathered_".length());
        } else if (base.startsWith("oxidized_")) {
            base = base.substring("oxidized_".length());
        }
        return "copper_block".equals(base)
                || "cut_copper".equals(base)
                || "cut_copper_stairs".equals(base)
                || "cut_copper_slab".equals(base)
                || "chiseled_copper".equals(base)
                || "copper_grate".equals(base)
                || "copper_bulb".equals(base)
                || "copper_door".equals(base)
                || "copper_trapdoor".equals(base);
    }

    private static boolean isTrue(BlockState state, String key) {
        return "true".equals(state.properties().get(key));
    }

    private static int parseIntProperty(BlockState state, String key, int defaultValue, int min, int max) {
        String raw = state.properties().get(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Math.clamp(Integer.parseInt(raw.trim()), min, max);
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static String stripPrefix(String text, String prefix) {
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }

    private static long pack(float first, float second) {
        return ((long) Float.floatToRawIntBits(first) << 32)
                | (Float.floatToRawIntBits(second) & 0xFFFFFFFFL);
    }

    private static float unpackFirst(long packed) {
        return Float.intBitsToFloat((int) (packed >>> 32));
    }

    private static float unpackSecond(long packed) {
        return Float.intBitsToFloat((int) packed);
    }
}
