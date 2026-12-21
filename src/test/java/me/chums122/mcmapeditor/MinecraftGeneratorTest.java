package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftGeneratorTest {
    @TempDir Path root;

    @Test
    void validatesWorkerOutputAndInvalidatesScratchLighting() throws Exception {
        var file = root.resolve("chunk.nbt");
        var section = Nbt.compound(Map.of("Y", (byte) 0, "BlockLight", new byte[2048], "SkyLight", new byte[2048]));
        var data = Nbt.compound(Map.of("DataVersion", 5023, "xPos", -1, "zPos", 5, "Status", "minecraft:full",
                "isLightOn", (byte) 1, "sections", Nbt.compounds(List.of(section))));
        Nbt.writeGzip(file, new Nbt.Root("", data));
        var chunk = new ChunkGeneration.Chunk(-1, 5);
        assertThrows(IOException.class, () -> MinecraftGenerator.readGenerated(file, chunk, 4790));
        assertThrows(IOException.class, () -> MinecraftGenerator.readGenerated(file, new ChunkGeneration.Chunk(1, 5), 5023));
        var loaded = MinecraftGenerator.readGenerated(file, chunk, 5023).data();
        assertEquals((byte) 0, loaded.get("isLightOn"));
        assertEquals(Map.of("Y", (byte) 0), loaded.list("sections").values().getFirst());
    }

    @Test
    void importAndUndoPreserveRegionsCreatedWhileWorkerWasRunning() throws Exception {
        var dimension = new World.Dimension("minecraft:overworld", root);
        Files.createDirectory(root.resolve("region"));
        var area = new BlockBounds(-1, 0, 0, 0, 0, 0);
        var pending = area.chunks();
        try (var pool = Executors.newFixedThreadPool(2)) {
            FlatChunks.generate(dimension, new BlockBounds(-1, 0, 0, -1, 0, 0), WorldGeneration.CLASSIC, 5023, pool);
            var existing = dimension.terrain(new RegionFile.Position(-1, 0));
            byte[] before = Files.readAllBytes(existing);
            var imported = EditBackup.apply(root, List.of(), backup ->
                    ChunkGeneration.write(dimension, pending, pool, backup, new ChunkGeneration.Progress(),
                            chunk -> new Nbt.Root("", Nbt.compound(Map.of("xPos", chunk.x(), "zPos", chunk.z())))));
            try (var backup = imported.backup()) {
                assertEquals(1, imported.count());
                assertFalse(backup.files().contains(existing.toRealPath()));
                backup.restore();
                assertArrayEquals(before, Files.readAllBytes(existing));
                assertFalse(Files.exists(dimension.terrain(new RegionFile.Position(0, 0))));
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "testMinecraft", matches = "true")
    void installedClientsGenerateReadableChunksAndSkipExistingTerrain() throws Exception {
        var versions = MinecraftGenerator.installed(5023);
        assertFalse(versions.isEmpty(), "Install a compatible Minecraft client to run this integration test");
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var install : versions) {
                var dimension = new World.Dimension("minecraft:overworld", root.resolve(install.name()));
                Files.createDirectories(dimension.path().resolve("region"));
                var area = new ChunkGeneration.Selection(List.of(new ChunkGeneration.Area(-1, 5, 4, 10)));
                var generated = MinecraftGenerator.generate(root, dimension, area, install, 5023,
                        WorldGeneration.NoisePreset.NORMAL, 7L, true, pool, new ChunkGeneration.Progress());
                try (var backup = generated.backup()) {
                    assertEquals(36, generated.count());
                    assertEquals("minecraft:bedrock", BlockTools.inspect(dimension, -1, -64, 80).state().id());
                    var skipped = MinecraftGenerator.generate(root, dimension, area, install, 5023,
                            WorldGeneration.NoisePreset.AMPLIFIED, 99L, false, pool, new ChunkGeneration.Progress());
                    try (var empty = skipped.backup()) {
                        assertEquals(0, skipped.count());
                        assertTrue(empty.files().isEmpty());
                    }
                    backup.restore();
                    assertFalse(Files.exists(dimension.terrain(new RegionFile.Position(-1, 0))));
                }
            }
        }
    }
}
