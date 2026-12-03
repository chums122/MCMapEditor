package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class EntityTransferTest {
    @TempDir Path root;

    @Test
    void copiesAndMovesEntitiesAcrossChunkBoundariesAndExportsThem() throws Exception {
        Path world = root.toRealPath();
        var dimension = new World.Dimension("minecraft:overworld", world);
        Files.createDirectory(world.resolve("region"));
        BlockBounds first = new BlockBounds(-1, 64, 0, -1, 64, 0);
        BlockBounds second = new BlockBounds(16, 64, 0, 16, 64, 0);
        BlockBounds generated = new BlockBounds(-1, 63, 0, 16, 63, 0);
        var mob = Nbt.compound(Map.of("id", "minecraft:sheep", "Pos", new EntityFiles.Point(0.5, 0, 0.5).vector(),
                "UUID", new int[]{1, 2, 3, 4}));
        try (var pool = Executors.newFixedThreadPool(2)) {
            FlatChunks.generate(dimension, generated, BlockState.parse("stone"), 5023, pool);
            assertEquals(1, EntityFiles.place(dimension, first, 5023, List.of(mob), false, pool));

            var selection = BlockTools.copy(dimension, first, pool);
            assertEquals(1, selection.entities().size());
            for (String extension : List.of("schem", "nbt")) {
                Path exported = root.resolve("selection." + extension);
                StructureFiles.write(exported, selection);
                var loaded = StructureFiles.read(exported);
                assertEquals(new EntityFiles.Point(0.5, 0, 0.5), EntityFiles.position(loaded.entities().getFirst()));
                assertEquals("minecraft:sheep", loaded.entities().getFirst().string("id", ""));
            }
            try (var backup = EditBackup.capture(world, World.paths(dimension, second.chunks(), BlockTools.TRANSFER_STORES, true))) {
                assertEquals(1, BlockTools.paste(dimension, selection, second, false, pool));
                var duplicate = BlockTools.copy(dimension, second, pool).entities().getFirst();
                assertFalse(Arrays.equals((int[]) mob.get("UUID"), (int[]) duplicate.get("UUID")));
                assertEquals(Map.of("minecraft:sheep", 1L), BlockTools.analyze(dimension, second, pool).entities());
                backup.restore();
                assertEquals(List.of(), BlockTools.copy(dimension, second, pool).entities());
            }
            assertEquals(1, EntityFiles.erase(dimension, first, pool));
            assertEquals(List.of(), BlockTools.copy(dimension, first, pool).entities());
            assertEquals(1, BlockTools.paste(dimension, selection, second, false, false, pool));
            var moved = BlockTools.copy(dimension, second, pool).entities().getFirst();
            org.junit.jupiter.api.Assertions.assertArrayEquals((int[]) mob.get("UUID"), (int[]) moved.get("UUID"));
        }
    }
}
