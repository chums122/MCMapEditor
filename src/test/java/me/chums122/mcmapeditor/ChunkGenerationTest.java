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
            var result = new AtomicReference<MapCanvas.Box>();
            var map = source.generationMap(result::set, text -> {});
            map.setSize(240, 240);
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, 0, 119, 119, 1, false, MouseEvent.BUTTON1));
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, 0, 133, 121, 1, false, MouseEvent.BUTTON1));
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 133, 121, 1, false, MouseEvent.BUTTON1));
            assertEquals(new MapCanvas.Box(-1, -1, 1, 0), result.get());
            assertEquals(6, map.missingCount(new BlockBounds(-16, 0, -16, 31, 0, 15)));
            // Oversized drags must reach the dialog so it can invalidate the previous selection.
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, 0, 120, 120, 1, false, MouseEvent.BUTTON1));
            map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 2520, 2520, 1, false, MouseEvent.BUTTON1));
            assertEquals(new MapCanvas.Box(0, 0, 200, 200), result.get());
            assertNull(source.area());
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
