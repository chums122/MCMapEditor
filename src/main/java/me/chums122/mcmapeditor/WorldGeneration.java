package me.chums122.mcmapeditor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

final class WorldGeneration {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String SETTINGS_FILE = "data/minecraft/world_gen_settings.dat";
    private static final int OVERWORLD_HEIGHT = 384;
    private static final String BLOCK_STATES = "assets/minecraft/blockstates/";
    private static final String BIOMES = "data/minecraft/worldgen/biome/";
    private static final Catalog FALLBACK = new Catalog(Set.of(
            "minecraft:air", "minecraft:bedrock", "minecraft:clay", "minecraft:cobblestone", "minecraft:deepslate",
            "minecraft:dirt", "minecraft:grass_block", "minecraft:gravel", "minecraft:red_sand", "minecraft:sand",
            "minecraft:sandstone", "minecraft:snow_block", "minecraft:stone", "minecraft:water"),
            Set.of("minecraft:badlands", "minecraft:desert", "minecraft:forest", "minecraft:plains",
                    "minecraft:savanna", "minecraft:snowy_plains", "minecraft:swamp", "minecraft:taiga"), false);

    enum NoisePreset {
        NORMAL(OVERWORLD, "Normal"),
        LARGE_BIOMES("minecraft:large_biomes", "Large Biomes"),
        AMPLIFIED("minecraft:amplified", "Amplified");

        private final String id;
        private final String label;

        NoisePreset(String id, String label) {
            this.id = id;
            this.label = label;
        }

        static NoisePreset fromId(String id) {
            for (NoisePreset preset : values()) {
                if (preset.id.equals(id)) {
                    return preset;
                }
            }
            return null;
        }

        @Override public String toString() { return label; }
    }

    sealed interface Terrain permits Noise, Flat, Custom {}
    record Noise(NoisePreset preset) implements Terrain {}
    record Flat(String biome, boolean features, boolean lakes, List<Layer> layers) implements Terrain {
        Flat {
            layers = List.copyOf(layers);
        }
    }
    record Layer(int height, String block) {}
    static final Flat CLASSIC = new Flat("minecraft:plains", false, false, List.of(
            new Layer(1, "minecraft:bedrock"), new Layer(2, "minecraft:dirt"), new Layer(1, "minecraft:grass_block")));
    record Custom(String generator) implements Terrain {}
    record Settings(long seed, boolean structures, boolean bonusChest, Terrain terrain) {}
    record Catalog(Set<String> blocks, Set<String> biomes, boolean hasClient) {}
    record Opened(Path world, Path source, Settings settings, Catalog catalog) {}
    private record Document(Path source, Nbt.Root root, Nbt.Compound options, String structureKey, Path client) {
        Nbt.Compound generator() {
            Nbt.Compound dimensions = options.compound("dimensions");
            Nbt.Compound overworld = dimensions == null ? null : dimensions.compound(OVERWORLD);
            return overworld != null && OVERWORLD.equals(overworld.string("type", null))
                    ? overworld.compound("generator") : null;
        }
    }

    static Opened open(Path world) throws IOException {
        Document document = read(world);
        Settings settings = options(document);
        Catalog catalog = catalog(document.client);
        return new Opened(world, document.source, settings, catalog);
    }

    static long save(Opened opened, Settings edited) throws IOException {
        Document document = read(opened.world);
        Settings previous = options(document);
        if (!document.source.equals(opened.source) || !previous.equals(opened.settings)) {
            throw new IOException("World generation settings changed. Reopen the dialog before editing them.");
        }
        if (previous.equals(edited)) {
            return 0;
        }
        validateTerrain(previous.terrain, edited.terrain, opened.catalog);
        if (edited.seed != previous.seed) {
            document.options.put("seed", edited.seed);
        }
        if (edited.structures != previous.structures) {
            writeFlag(document.options, document.structureKey, edited.structures);
        }
        if (edited.bonusChest != previous.bonusChest) {
            writeFlag(document.options, "bonus_chest", edited.bonusChest);
        }
        if (!previous.terrain.equals(edited.terrain)) {
            var generator = document.generator();
            if (edited.terrain instanceof Noise noise) {
                if (previous.terrain instanceof Flat) {
                    generator.put("type", "minecraft:noise");
                    generator.put("biome_source", Nbt.compound(java.util.Map.of(
                            "type", "minecraft:multi_noise", "preset", OVERWORLD)));
                }
                generator.put("settings", noise.preset.id);
            } else if (edited.terrain instanceof Flat flat) {
                if (previous.terrain instanceof Flat old) {
                    saveFlat(generator.compound("settings"), old, flat);
                } else {
                    generator.put("type", "minecraft:flat");
                    generator.remove("biome_source");
                    var settings = new Nbt.Compound();
                    settings.put("structure_overrides", new Nbt.TagList(8, List.of("minecraft:strongholds", "minecraft:villages")));
                    saveFlat(settings, null, flat);
                    generator.put("settings", settings);
                }
            }
        }
        Nbt.writeGzipAtomically(document.source, document.root);
        return 1;
    }

    static long parseSeed(String text) {
        try {
            return Long.parseLong(text.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a whole-number seed between " + Long.MIN_VALUE + " and " + Long.MAX_VALUE + ".");
        }
    }

    static List<Layer> parseLayers(String text) {
        List<Layer> layers = new ArrayList<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split("\\s+");
            if (fields.length != 2 || !fields[1].matches("(?:[a-z0-9_.-]+:)?[a-z0-9/_.-]+")) {
                throw new IllegalArgumentException("Layer line " + (i + 1) + " must contain a height and block ID.");
            }
            int height;
            try {
                height = Integer.parseInt(fields[0]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Layer line " + (i + 1) + " needs a whole-number height.");
            }
            String id = fields[1].contains(":") ? fields[1] : "minecraft:" + fields[1];
            layers.add(new Layer(height, id));
        }
        return List.copyOf(layers);
    }

    static void validateTerrain(Terrain previous, Terrain edited, Catalog catalog) {
        if (previous.equals(edited)) {
            return;
        }
        if (!(previous instanceof Custom) && edited instanceof Noise) {
            return;
        }
        if (previous instanceof Custom || !(edited instanceof Flat next)) {
            throw new IllegalArgumentException("The current Overworld generator cannot be changed with these controls.");
        }
        Flat old = previous instanceof Flat flat ? flat : CLASSIC;
        if (!next.biome.equals(old.biome) && !catalog.biomes.contains(next.biome)) {
            throw new IllegalArgumentException("Unknown flat-world biome " + next.biome + ".");
        }
        if (!next.layers.equals(old.layers)) {
            if (next.layers.isEmpty()) {
                throw new IllegalArgumentException("Enter at least one layer.");
            }
            long total = 0;
            for (Layer layer : next.layers) {
                if (layer.height <= 0 || (total += layer.height) > OVERWORLD_HEIGHT) {
                    throw new IllegalArgumentException("Flat layers must have positive heights totaling at most " + OVERWORLD_HEIGHT + " blocks.");
                }
                if (catalog.hasClient() && !catalog.blocks.contains(layer.block)
                        && old.layers.stream().noneMatch(existing -> existing.block.equals(layer.block))) {
                    throw new IllegalArgumentException("Unknown flat layer block " + layer.block + ". Use a vanilla block from the matching installation or a block already in the layers.");
                }
            }
        }
    }

    private static Document read(Path world) throws IOException {
        Path legacy = world.resolve("level.dat");
        Nbt.Root level = Nbt.readGzip(legacy);
        Nbt.Compound data = level.data().compound("Data");
        if (data == null) {
            throw new IOException("level.dat has no world metadata.");
        }
        Path client = MinecraftTextures.installedClient(data);
        Path modern = world.resolve(SETTINGS_FILE);
        // Some server saves store generation settings alongside the Overworld's data.
        if (Files.notExists(modern, LinkOption.NOFOLLOW_LINKS)) {
            modern = world.resolve("dimensions/minecraft/overworld").resolve(SETTINGS_FILE);
        }
        if (!Files.notExists(modern, LinkOption.NOFOLLOW_LINKS)) {
            if (!modern.toRealPath().startsWith(world.toRealPath()) || !Files.isRegularFile(modern, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("World generation settings must be a regular file inside the save.");
            }
            Nbt.Root root = Nbt.readGzip(modern);
            Nbt.Compound settings = root.data().compound("data");
            if (settings == null) {
                throw new IOException("world_gen_settings.dat has no generation data.");
            }
            return new Document(modern, root, settings, "generate_structures", client);
        }
        Nbt.Compound settings = data.compound("WorldGenSettings");
        Nbt.Compound version = data.compound("Version");
        if (settings == null || version != null && version.string("Name", "").startsWith("26.")) {
            throw new IOException("No world generation settings were found in this save.");
        }
        return new Document(legacy, level, settings, "generate_features", client);
    }

    private static Settings options(Document document) throws IOException {
        Nbt.Compound data = document.options;
        if (!(data.get("seed") instanceof Long seed)) {
            throw new IOException("The save has no valid 64-bit world seed.");
        }
        return new Settings(seed, readFlag(data, document.structureKey, true),
                readFlag(data, "bonus_chest", false), terrain(document));
    }

    private static Terrain terrain(Document document) throws IOException {
        Nbt.Compound generator = document.generator();
        if (generator == null) {
            return new Custom("Custom or unavailable Overworld generator");
        }
        String type = generator.string("type", "unknown");
        if (type.equals("minecraft:noise")) {
            NoisePreset preset = NoisePreset.fromId(generator.string("settings", ""));
            Nbt.Compound source = generator.compound("biome_source");
            if (preset != null && source != null && source.string("type", "").equals("minecraft:multi_noise")
                    && source.string("preset", "").equals(OVERWORLD)) {
                return new Noise(preset);
            }
        }
        if (type.equals("minecraft:flat") && generator.compound("settings") != null) {
            Nbt.Compound data = generator.compound("settings");
            Nbt.TagList layers = data.list("layers");
            if (layers == null) {
                throw new IOException("The flat generator has no layer list.");
            }
            List<Layer> parsed = new ArrayList<>();
            for (Object layer : layers.values()) {
                if (!(layer instanceof Nbt.Compound entry) || !(entry.get("height") instanceof Integer height)
                        || !(entry.get("block") instanceof String block)) {
                    throw new IOException("The flat generator has an invalid layer.");
                }
                parsed.add(new Layer(height, block));
            }
            return new Flat(data.string("biome", "minecraft:plains"), readFlag(data, "features", false),
                    readFlag(data, "lakes", false), parsed);
        }
        return new Custom(type);
    }

    private static void saveFlat(Nbt.Compound data, Flat previous, Flat edited) {
        if (previous == null || !previous.biome.equals(edited.biome)) {
            data.put("biome", edited.biome);
        }
        if (previous == null || previous.features != edited.features) {
            writeFlag(data, "features", edited.features);
        }
        if (previous == null || previous.lakes != edited.lakes) {
            writeFlag(data, "lakes", edited.lakes);
        }
        if (previous == null || !previous.layers.equals(edited.layers)) {
            var layers = edited.layers.stream()
                    .map(layer -> Nbt.compound(java.util.Map.of("height", layer.height, "block", layer.block)))
                    .toList();
            data.put("layers", Nbt.compounds(layers));
        }
    }

    private static boolean readFlag(Nbt.Compound data, String key, boolean fallback) throws IOException {
        if (!data.containsKey(key)) {
            return fallback;
        }
        if (data.get(key) instanceof Byte flag) {
            return flag != 0;
        }
        throw new IOException("Invalid world generation flag " + key + ".");
    }

    private static void writeFlag(Nbt.Compound data, String key, boolean value) {
        data.put(key, (byte) (value ? 1 : 0));
    }

    static Catalog catalog(Path client) {
        if (client == null) {
            return FALLBACK;
        }
        try (var jar = new JarFile(client.toFile(), false)) {
            var blocks = new TreeSet<>(FALLBACK.blocks);
            var biomes = new TreeSet<>(FALLBACK.biomes);
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entry = entries.nextElement().getName();
                if (entry.endsWith(".json")) {
                    if (entry.startsWith(BLOCK_STATES)) {
                        blocks.add("minecraft:" + entry.substring(BLOCK_STATES.length(), entry.length() - 5));
                    } else if (entry.startsWith(BIOMES)) {
                        biomes.add("minecraft:" + entry.substring(BIOMES.length(), entry.length() - 5));
                    }
                }
            }
            return new Catalog(Set.copyOf(blocks), Set.copyOf(biomes), true);
        } catch (IOException e) {
            return FALLBACK;
        }
    }
}
