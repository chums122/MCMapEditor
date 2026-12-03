package me.chums122.mcmapeditor;

import java.util.Map;

final class BlockColors {
    private static final Map<String, Integer> DYES = Map.ofEntries(
            Map.entry("white", 0xe6e6e6), Map.entry("orange", 0xe47c26), Map.entry("magenta", 0xba49ba),
            Map.entry("light_blue", 0x619cd1), Map.entry("yellow", 0xe4ca36), Map.entry("lime", 0x83bb28),
            Map.entry("pink", 0xd78caa), Map.entry("gray", 0x55595c), Map.entry("light_gray", 0x9c9d94),
            Map.entry("cyan", 0x33888d), Map.entry("purple", 0x753ca5), Map.entry("blue", 0x474ea3),
            Map.entry("brown", 0x744f31), Map.entry("green", 0x58763b), Map.entry("red", 0xa63b34),
            Map.entry("black", 0x28262b));
    private static final Map<String, Integer> WOOD = Map.ofEntries(
            Map.entry("oak", 0xa78a56), Map.entry("spruce", 0x765738), Map.entry("birch", 0xc6b47b),
            Map.entry("jungle", 0xa77853), Map.entry("acacia", 0xb16b41), Map.entry("dark_oak", 0x523c22),
            Map.entry("mangrove", 0x843f36), Map.entry("cherry", 0xe4acaa), Map.entry("pale_oak", 0xc1b6af),
            Map.entry("bamboo", 0xc8b854), Map.entry("crimson", 0x803654), Map.entry("warped", 0x388480));

    static int of(String id) {
        String name = id.startsWith("minecraft:") ? id.substring(10) : id;
        int color = switch (name) {
            case "air", "cave_air", "void_air", "light", "barrier", "structure_void" -> -1;
            case "water", "bubble_column", "kelp", "kelp_plant", "seagrass", "tall_seagrass" -> 0x386ab4;
            case "lava" -> 0xec6820;
            case "grass_block", "short_grass", "tall_grass", "fern", "large_fern" -> 0x77984b;
            case "moss_block", "moss_carpet" -> 0x677e35;
            case "pale_moss_block", "pale_moss_carpet" -> 0x77816f;
            case "dirt", "coarse_dirt", "rooted_dirt", "farmland", "dirt_path", "muddy_mangrove_roots" -> 0x896342;
            case "podzol", "mud", "mud_bricks" -> 0x675641;
            case "mycelium" -> 0x806971;
            case "sand", "suspicious_sand" -> 0xdccd97;
            case "red_sand" -> 0xb76832;
            case "gravel", "suspicious_gravel", "clay" -> 0x8a8991;
            case "snow", "snow_block", "powder_snow" -> 0xf1f6f7;
            case "ice", "packed_ice", "blue_ice", "frosted_ice" -> 0x8eafe7;
            case "netherrack", "crimson_nylium", "nether_wart_block" -> 0x813834;
            case "warped_nylium", "warped_wart_block" -> 0x2f8c83;
            case "soul_sand", "soul_soil" -> 0x655044;
            case "basalt", "smooth_basalt", "polished_basalt", "blackstone", "bedrock", "obsidian" -> 0x434047;
            case "end_stone", "end_stone_bricks" -> 0xd9dc9d;
            case "pale_oak_leaves" -> 0x808e80;
            case "cherry_leaves", "pink_petals" -> 0xdf9bb8;
            case "spruce_leaves" -> 0x426e53;
            case "birch_leaves" -> 0x75984a;
            case "lily_pad", "cactus", "vine" -> 0x507d3f;
            case "tuff", "stone", "cobblestone", "andesite" -> 0x82827f;
            case "granite" -> 0x9b7160;
            case "diorite", "calcite" -> 0xc0bfb8;
            case "bricks" -> 0x98574c;
            case "deepslate" -> 0x535359;
            case "poppy", "rose_bush" -> 0xbe3c39;
            case "dandelion", "sunflower" -> 0xe2c641;
            default -> material(name);
        };
        return color < 0 ? 0 : 0xff000000 | color;
    }

    private static int material(String name) {
        if (name.endsWith("_leaves") || name.endsWith("_sapling")) {
            return 0x527e3c;
        }
        if (name.contains("sandstone")) {
            return name.contains("red_") ? 0xb76832 : 0xdccd97;
        }
        if (name.contains("deepslate") || name.contains("blackstone")) {
            return 0x535359;
        }
        if (name.contains("prismarine")) {
            return 0x60968a;
        }
        if (name.contains("copper")) {
            return name.contains("oxidized") || name.contains("weathered") ? 0x559283 : 0xad6b50;
        }
        if (name.contains("quartz")) {
            return 0xe4ddd2;
        }
        if (name.contains("terracotta") || name.contains("concrete") || name.contains("wool")
                || name.contains("carpet") || name.contains("stained_glass")) {
            for (var dye : DYES.entrySet()) {
                if (name.startsWith(dye.getKey() + "_")) {
                    return name.contains("terracotta") ? shade(dye.getValue(), 75) & 0xffffff : dye.getValue();
                }
            }
            return 0x9c654c;
        }
        String woodName = name.startsWith("stripped_") ? name.substring(9) : name;
        if (woodName.startsWith("dark_oak_") || woodName.startsWith("pale_oak_")) {
            return WOOD.get(woodName.substring(0, 8));
        }
        int separator = woodName.indexOf('_');
        if (separator >= 0) {
            Integer color = WOOD.get(woodName.substring(0, separator));
            if (color != null) {
                return color;
            }
        }
        if (name.contains("glass")) {
            return 0xb5c9ce;
        }
        return 0x88847d;
    }

    static int shade(int color, int percent) {
        int red = Math.min(255, (color >>> 16 & 0xff) * percent / 100);
        int green = Math.min(255, (color >>> 8 & 0xff) * percent / 100);
        int blue = Math.min(255, (color & 0xff) * percent / 100);
        return 0xff000000 | red << 16 | green << 8 | blue;
    }
}
