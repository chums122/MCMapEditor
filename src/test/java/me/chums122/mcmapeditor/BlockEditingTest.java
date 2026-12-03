package me.chums122.mcmapeditor;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class BlockEditingTest {
    private static final BlockState STONE = BlockState.parse("minecraft:stone");
    private static final BlockState GLASS = BlockState.parse("minecraft:glass");
    private static final BlockState GOLD = BlockState.parse("minecraft:gold_block");

    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(ints = {4325, 5023})
    void editsAcrossNegativeRegionBoundaryAndRestoresOriginalFiles(int dataVersion) throws Exception {
        Path world = root.toRealPath();
        World.Dimension overworld = new World.Dimension("minecraft:overworld", world);
        Files.createDirectory(world.resolve("region"));
        BlockBounds floor = new BlockBounds(-2, 64, 0, 2, 64, 0);
        try (var pool = Executors.newFixedThreadPool(4)) {
            assertEquals(2, FlatChunks.generate(overworld, floor, STONE, dataVersion, pool));
            assertEquals(0, FlatChunks.generate(overworld, floor, GLASS, dataVersion, pool));
            assertEquals(STONE, BlockTools.inspect(overworld, -1, 64, 0).state());
            assertEquals(BlockState.AIR, BlockTools.inspect(overworld, -1, 65, 0).state());

            Path western = overworld.terrain(new RegionFile.Position(-1, 0));
            Path eastern = overworld.terrain(new RegionFile.Position(0, 0));
            byte[] originalWest = Files.readAllBytes(western);
            byte[] originalEast = Files.readAllBytes(eastern);
            try (var backup = EditBackup.capture(world, World.paths(overworld, floor.chunks(), BlockTools.STORES, true))) {
                BlockBounds split = new BlockBounds(0, 64, 0, 0, 64, 0);
                assertEquals(1, BlockTools.fill(overworld, split, GLASS, STONE, pool));
                assertEquals(2, BlockTools.flood(overworld, floor, -1, 64, 0, GOLD, pool));
                assertEquals(Map.of("minecraft:gold_block", 2L, "minecraft:stone", 2L, "minecraft:glass", 1L),
                        BlockTools.analyze(overworld, floor, pool).blocks());

                var clipboard = BlockTools.copy(overworld, floor, pool);
                for (String extension : List.of("schem", "nbt")) {
                    Path file = root.resolve("test." + extension);
                    StructureFiles.write(file, clipboard);
                    var loaded = StructureFiles.read(file);
                    assertArrayEquals(clipboard.states(), loaded.states());
                    assertEquals(5, StructureTransform.rotate(loaded).depth());
                    assertEquals(STONE, StructureTransform.mirror(loaded).states()[0]);
                }

                backup.restore();
                assertArrayEquals(originalWest, Files.readAllBytes(western));
                assertArrayEquals(originalEast, Files.readAllBytes(eastern));
            }

            var empty = new BlockBounds(512, 64, 0, 512, 64, 0);
            Path added = overworld.terrain(new RegionFile.Position(1, 0));
            try (var backup = EditBackup.capture(world, World.paths(overworld, empty.chunks(), List.of("region"), true))) {
                assertEquals(1, FlatChunks.generate(overworld, empty, GLASS, dataVersion, pool));
                assertEquals(GLASS, BlockTools.inspect(overworld, 512, 64, 0).state());
                backup.restore();
            }
            assertFalse(Files.exists(added));
        }
    }
}
