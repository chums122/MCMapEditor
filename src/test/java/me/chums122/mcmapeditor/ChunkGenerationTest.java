package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ChunkGenerationTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(ints = {4325, 5023})
    void layersCrossSectionsAndOnlyMissingChunksAreWritten(int version) throws Exception {
        var dimension = new World.Dimension("minecraft:overworld", root);
        Files.createDirectory(root.resolve("region"));
        var area = new BlockBounds(-1, 0, 0, 16, 0, 0);
        var flat = new WorldGeneration.Flat("minecraft:plains", false, false,
                WorldGeneration.parseLayers("1 bedrock\n16 stone\n2 air\n3 water"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            assertEquals(1, FlatChunks.generate(dimension, new BlockBounds(0, 0, 0, 0, 0, 0),
                    WorldGeneration.CLASSIC, version, pool));
            assertEquals(2, FlatChunks.generate(dimension, area, flat, version, pool));
            assertEquals(0, FlatChunks.generate(dimension, area, flat, version, pool));
            assertEquals("minecraft:grass_block", BlockTools.inspect(dimension, 0, -61, 0).state().id());
            for (int x : new int[]{-1, 16}) {
                assertEquals("minecraft:bedrock", BlockTools.inspect(dimension, x, -64, 0).state().id());
                assertEquals("minecraft:stone", BlockTools.inspect(dimension, x, -48, 0).state().id());
                assertEquals(BlockState.AIR, BlockTools.inspect(dimension, x, -47, 0).state());
                assertEquals("minecraft:water", BlockTools.inspect(dimension, x, -43, 0).state().id());
                assertEquals(BlockState.AIR, BlockTools.inspect(dimension, x, -42, 0).state());
            }
        }
    }

    @Test
    void dragCanSelectEmptyChunksAcrossOriginWithoutChangingMainMap() {
        try (var pool = Executors.newSingleThreadExecutor()) {
            var source = new MapCanvas(pool, 1, (count, text) -> {});
            source.show(new World.Dimension("minecraft:overworld", root),
                    new World.Index(Map.of(), List.of()), true, Map.of());
            var result = new AtomicReference<ChunkGeneration.Area>();
            var map = source.generationMap(result::set, text -> {});
            map.setSize(240, 240);
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, 0, 119, 119, 1, false, MouseEvent.BUTTON1));
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, 0, 133, 121, 1, false, MouseEvent.BUTTON1));
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 133, 121, 1, false, MouseEvent.BUTTON1));
            assertEquals(new ChunkGeneration.Area(-1, -1, 1, 0), result.get());
            assertEquals(6, map.missingCount());
            drag(map, 120, 120, 2520, 2520, false);
            assertEquals(40405, map.missingCount());
            drag(map, 120, 120, 2520, 2520, false);
            assertEquals(40405, map.missingCount());
            drag(map, 120, 120, 2520, 2520, true);
            assertEquals(4, map.missingCount());
            drag(map, 200, 200, 200, 200, false);
            assertEquals(5, map.missingCount());
            drag(map, 200, 200, 200, 200, false);
            assertEquals(4, map.missingCount());
            assertNull(source.area());
        }
    }

    private static void drag(MapCanvas map, int x, int z, int endX, int endZ, boolean remove) {
        int modifiers = remove ? MouseEvent.SHIFT_DOWN_MASK : 0;
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, modifiers, x, z, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, modifiers, endX, endZ, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, modifiers, endX, endZ, 1, false, MouseEvent.BUTTON1));
    }

    @Test
    void largeSelectionCountsExistingSlotsWithoutExpandingTheWholeWorld() {
        try (var pool = Executors.newSingleThreadExecutor()) {
            var source = new MapCanvas(pool, 1, (count, text) -> {});
            var existing = new java.util.BitSet();
            existing.set(0);
            existing.set(31);
            source.show(new World.Dimension("minecraft:overworld", root),
                    new World.Index(Map.of(new RegionFile.Position(0, 0), new World.Region(existing)), List.of()),
                    true, Map.of());
            var map = source.generationMap(area -> {}, text -> {});
            map.editGeneration(new ChunkGeneration.Area(-50000, -50000, 49999, 49999), false, false);
            assertEquals(10_000_000_000L, map.generationSelection().count());
            assertEquals(9_999_999_998L, map.missingCount());
            map.editGeneration(new ChunkGeneration.Area(0, 0, 9, 9), true, false);
            assertEquals(9_999_999_899L, map.missingCount());
            map.editGeneration(null, false, false);
            assertEquals(0, map.missingCount());
        }
    }

    @Test
    void generatesMultipleBatchesWithHolesAndOneUndo() throws Exception {
        var dimension = new World.Dimension("minecraft:overworld", root);
        Files.createDirectory(root.resolve("region"));
        var selection = new ChunkGeneration.Selection(List.of(new ChunkGeneration.Area(-512, -1, 511, 1)))
                .edit(new ChunkGeneration.Area(-5, 0, 5, 0), true, false)
                .edit(new ChunkGeneration.Area(702, 40, 702, 40), false, false);
        var progress = new ChunkGeneration.Progress();
        try (var pool = Executors.newFixedThreadPool(4)) {
            var result = FlatChunks.generate(root, dimension, selection, WorldGeneration.CLASSIC, 5023, pool, progress);
            try (var backup = result.backup()) {
                assertEquals(3062, result.count());
                assertEquals(result.count(), progress.completed);
                var origin = dimension.terrain(new RegionFile.Position(0, 0));
                assertFalse(RegionFile.readSlots(origin).get(0));
                assertTrue(RegionFile.readSlots(origin).get(6));
                assertTrue(Files.exists(dimension.terrain(new RegionFile.Position(21, 1))));
                assertEquals(65, backup.files().size());
                backup.restore();
                try (var files = Files.list(root.resolve("region"))) {
                    assertEquals(0, files.count());
                }
            }
        }
    }

    @Test
    void cancellationRestoresPreviouslyCommittedBatches() throws Exception {
        var dimension = new World.Dimension("minecraft:overworld", root);
        Files.createDirectory(root.resolve("region"));
        var selection = new ChunkGeneration.Selection(List.of(new ChunkGeneration.Area(0, 0, 100, 0)));
        var progress = new ChunkGeneration.Progress();
        try (var pool = Executors.newSingleThreadExecutor()) {
            assertThrows(java.io.IOException.class, () -> ChunkGeneration.run(root, dimension, selection, progress, 1,
                    (missing, backup) -> {
                        long count = ChunkGeneration.write(dimension, missing, pool, backup, progress,
                                pos -> new Nbt.Root("", new Nbt.Compound()));
                        progress.cancelled = true;
                        return count;
                    }));
            assertEquals(32, progress.completed);
            assertFalse(Files.exists(dimension.terrain(new RegionFile.Position(0, 0))));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 4})
    void overviewPreservesShorelinesAndEmptyChunks(int detail) {
        var image = new BufferedImage(32 * detail, 32 * detail, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = new int[256];
        Arrays.fill(pixels, 0, 128, 0xff386ab4);
        Arrays.fill(pixels, 128, 256, 0xffdccd97);
        MapCanvas.paintDetailedChunk(image, 33, pixels);
        assertEquals(0xff386ab4, image.getRGB(detail, detail));
        assertEquals(0xffdccd97, image.getRGB(detail, detail * 2 - 1));
        assertEquals(0, image.getRGB(detail - 1, detail));
    }
}
