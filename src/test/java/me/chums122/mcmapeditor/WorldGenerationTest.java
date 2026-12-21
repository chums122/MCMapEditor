package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldGenerationTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editsOnlyTheStoreAndGeneratorFieldsUsedByTheSave(boolean modern) throws Exception {
        Path world = root.toRealPath();
        Path level = world.resolve("level.dat");
        String structureKey = modern ? "generate_structures" : "generate_features";
        var layers = Nbt.compounds(List.of(Nbt.compound(Map.of("height", 1, "block", "minecraft:bedrock"))));
        var overrides = new Nbt.TagList(8, List.of("minecraft:villages"));
        var flat = Nbt.compound(Map.of("biome", "minecraft:plains", "layers", layers, "structure_overrides", overrides,
                "features", (byte) 0, "lakes", (byte) 0));
        var generation = options(Nbt.compound(Map.of("type", "minecraft:flat", "settings", flat)));
        generation.put(structureKey, (byte) 1);
        Path store = prepare(world, generation, modern);
        var opened = WorldGeneration.open(world);
        assertEquals(store, opened.source());
        byte[] before = Files.readAllBytes(store);
        byte[] levelBefore = Files.readAllBytes(level);

        try (var backup = EditBackup.capture(world, List.of(store))) {
            var edited = new WorldGeneration.Settings(Long.MIN_VALUE, false, true,
                    new WorldGeneration.Flat("minecraft:desert", true, true,
                            WorldGeneration.parseLayers("1 bedrock\n  12 minecraft:sand")));
            assertEquals(1, WorldGeneration.save(opened, edited));
            var reloaded = WorldGeneration.open(world);
            assertEquals(edited, reloaded.settings());
            var saved = stored(store, modern);
            assertEquals((byte) 0, saved.get(structureKey));
            assertFalse(saved.containsKey(modern ? "generate_features" : "generate_structures"));
            assertEquals("kept", saved.get("unrelated"));
            assertEquals(generation.compound("dimensions").compound("minecraft:the_nether"),
                    saved.compound("dimensions").compound("minecraft:the_nether"));
            var flatSaved = saved.compound("dimensions").compound("minecraft:overworld")
                    .compound("generator").compound("settings");
            assertEquals(overrides, flatSaved.list("structure_overrides"));
            if (modern) {
                assertArrayEquals(levelBefore, Files.readAllBytes(level));
                assertEquals(5023, Nbt.readGzip(store).data().integer("DataVersion", 0));
            }
            assertThrows(java.io.IOException.class, () -> WorldGeneration.save(opened, edited));
            byte[] editedBytes = Files.readAllBytes(store);
            assertEquals(0, WorldGeneration.save(reloaded, edited));
            assertArrayEquals(editedBytes, Files.readAllBytes(store));

            backup.restore();
            assertArrayEquals(before, Files.readAllBytes(store));
        }
    }

    @Test
    void usesOverworldSettingsOnlyWhenWorldLevelFileIsAbsent() throws Exception {
        var source = Nbt.compound(Map.of("type", "minecraft:multi_noise", "preset", "minecraft:overworld"));
        var noise = Nbt.compound(Map.of("type", "minecraft:noise", "settings", "minecraft:overworld", "biome_source", source));
        Path global = prepare(root, options(noise), true);
        Path local = root.resolve("dimensions/minecraft/overworld/data/minecraft/world_gen_settings.dat");
        Files.createDirectories(local.getParent());
        Files.move(global, local);

        var opened = WorldGeneration.open(root);
        assertEquals(local, opened.source());
        assertEquals(new WorldGeneration.Noise(WorldGeneration.NoisePreset.NORMAL), opened.settings().terrain());
        var edited = new WorldGeneration.Settings(42, false, false, opened.settings().terrain());
        assertEquals(1, WorldGeneration.save(opened, edited));
        assertEquals(edited, WorldGeneration.open(root).settings());
        assertFalse(Files.exists(global));

        prepare(root, options(noise), true);
        assertEquals(global, WorldGeneration.open(root).source());
        assertEquals(7L, WorldGeneration.open(root).settings().seed());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void switchesBetweenNoiseAndCustomLayers(boolean modern) throws Exception {
        var source = Nbt.compound(Map.of("type", "minecraft:multi_noise", "preset", "minecraft:overworld"));
        var noise = Nbt.compound(Map.of("type", "minecraft:noise", "settings", "minecraft:overworld", "biome_source", source));
        var store = prepare(root, options(noise), modern);
        var original = WorldGeneration.open(root);
        var flat = new WorldGeneration.Flat("minecraft:desert", true, false,
                WorldGeneration.parseLayers("1 bedrock\n62 sandstone\n3 sand"));
        var edited = new WorldGeneration.Settings(7, true, false, flat);
        WorldGeneration.save(original, edited);
        var reopened = WorldGeneration.open(root);
        assertEquals(edited, reopened.settings());
        var generator = stored(store, modern).compound("dimensions").compound("minecraft:overworld").compound("generator");
        assertFalse(generator.containsKey("biome_source"));
        assertEquals("minecraft:flat", generator.get("type"));
        WorldGeneration.save(reopened, original.settings());
        assertEquals(noise, stored(store, modern).compound("dimensions").compound("minecraft:overworld").compound("generator"));
    }

    @Test
    void switchesVanillaNoiseSettingsWithoutMaterializingAbsentOptions() throws Exception {
        var source = Nbt.compound(Map.of("type", "minecraft:multi_noise", "preset", "minecraft:overworld"));
        var noise = Nbt.compound(Map.of("type", "minecraft:noise", "settings", "minecraft:overworld", "biome_source", source));
        Path store = prepare(root, options(noise), false);
        var opened = WorldGeneration.open(root);
        assertTrue(opened.settings().structures());
        var edited = new WorldGeneration.Settings(7, true, false, new WorldGeneration.Noise(WorldGeneration.NoisePreset.AMPLIFIED));

        assertEquals(1, WorldGeneration.save(opened, edited));
        var saved = stored(store, false);
        assertFalse(saved.containsKey("bonus_chest"));
        assertFalse(saved.containsKey("generate_features"));
        var generator = saved.compound("dimensions").compound("minecraft:overworld").compound("generator");
        assertEquals("minecraft:amplified", generator.string("settings", ""));
        assertEquals(source, generator.compound("biome_source"));
    }

    @Test
    void fallbackAllowsManualLayersWhenNoClientIsInstalled() {
        var fallback = WorldGeneration.catalog(null);
        assertFalse(fallback.hasClient());
        var manual = new WorldGeneration.Flat("minecraft:plains", false, false,
                WorldGeneration.parseLayers("1 glass\n3 oak_planks"));
        WorldGeneration.validateTerrain(WorldGeneration.CLASSIC, manual, fallback);
        var limited = new WorldGeneration.Catalog(fallback.blocks(), fallback.biomes(), true);
        assertThrows(IllegalArgumentException.class, () ->
                WorldGeneration.validateTerrain(WorldGeneration.CLASSIC, manual, limited));
    }

    @Test
    void rejectsLinkedSettingsAndBackupPathsOutsideWorld() throws Exception {
        Path world = Files.createDirectory(root.resolve("world"));
        Path store = prepare(world, options(new Nbt.Compound()), true);
        Path outside = Files.move(world.resolve("data"), root.resolve("elsewhere"));
        try {
            Files.createSymbolicLink(world.resolve("data"), outside);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException e) {
            org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable");
        }
        assertThrows(java.io.IOException.class, () -> WorldGeneration.open(world));
        assertThrows(java.io.IOException.class, () -> EditBackup.capture(world, List.of(store)));
        assertThrows(java.io.IOException.class, () -> EditBackup.capture(world,
                List.of(world.resolve("data/new/r.0.0.mca"))));
    }

    @Test
    void rejectsInvalidLayersWithoutWritingAndPreservesCustomGenerator() throws Exception {
        var flat = Nbt.compound(Map.of("layers", Nbt.compounds(List.of(Nbt.compound(Map.of("height", 1, "block", "minecraft:bedrock"))))));
        Path store = prepare(root, options(Nbt.compound(Map.of("type", "minecraft:flat", "settings", flat))), false);
        var opened = WorldGeneration.open(root);
        byte[] before = Files.readAllBytes(store);
        var invalid = new WorldGeneration.Settings(9, true, false,
                new WorldGeneration.Flat("minecraft:plains", false, false, WorldGeneration.parseLayers("385 stone")));
        assertThrows(IllegalArgumentException.class, () -> WorldGeneration.save(opened, invalid));
        assertArrayEquals(before, Files.readAllBytes(store));
        assertThrows(IllegalArgumentException.class, () -> WorldGeneration.parseSeed("9223372036854775808"));

        var custom = Nbt.compound(Map.of("type", "example:terrain", "settings", Nbt.compound(Map.of("depth", 8))));
        prepare(root, options(custom), false);
        var customWorld = WorldGeneration.open(root);
        assertEquals(new WorldGeneration.Custom("example:terrain"), customWorld.settings().terrain());
        assertEquals(1, WorldGeneration.save(customWorld, new WorldGeneration.Settings(9, true, false,
                customWorld.settings().terrain())));
        assertEquals(custom, stored(store, false).compound("dimensions").compound("minecraft:overworld").compound("generator"));
    }

    private static Nbt.Compound options(Nbt.Compound generator) {
        var overworld = Nbt.compound(Map.of("type", "minecraft:overworld", "generator", generator));
        return Nbt.compound(Map.of("seed", 7L, "unrelated", "kept",
                "dimensions", Nbt.compound(Map.of("minecraft:overworld", overworld,
                        "minecraft:the_nether", Nbt.compound(Map.of("type", "minecraft:the_nether"))))));
    }

    private static Path prepare(Path world, Nbt.Compound options, boolean modern) throws Exception {
        Path level = world.resolve("level.dat");
        var metadata = Nbt.compound(Map.of("Version", Nbt.compound(Map.of("Name", modern ? "26.3" : "1.21.5")),
                "WorldGenSettings", modern ? Nbt.compound(Map.of("seed", 10L)) : options));
        Nbt.writeGzip(level, new Nbt.Root("", Nbt.compound(Map.of("Data", metadata))));
        if (!modern) {
            return level;
        }
        Path path = world.resolve("data/minecraft/world_gen_settings.dat");
        Files.createDirectories(path.getParent());
        Nbt.writeGzip(path, new Nbt.Root("", Nbt.compound(Map.of("DataVersion", 5023, "data", options))));
        return path;
    }

    private static Nbt.Compound stored(Path path, boolean modern) throws Exception {
        var data = Nbt.readGzip(path).data();
        return modern ? data.compound("data") : data.compound("Data").compound("WorldGenSettings");
    }
}
