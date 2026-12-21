package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

final class ChunkGeneration {
    record Chunk(int x, int z) {
        String coordinates() { return x + " " + z; }
    }

    interface Source {
        Nbt.Root read(Chunk chunk) throws IOException;
    }

    static int count(BlockBounds area) {
        return ((area.maxX() >> 4) - (area.minX() >> 4) + 1) * ((area.maxZ() >> 4) - (area.minZ() >> 4) + 1);
    }

    static Map<Position, BitSet> missing(World.Dimension dimension, BlockBounds area) throws IOException {
        if (count(area) > 1024) {
            throw new IOException("Generate up to 1024 chunks in one edit.");
        }
        var requested = area.chunks();
        removeExisting(dimension, requested);
        return requested;
    }

    private static void removeExisting(World.Dimension dimension, Map<Position, BitSet> requested) throws IOException {
        for (var entry : requested.entrySet()) {
            var path = dimension.terrain(entry.getKey());
            if (!Files.notExists(path)) {
                entry.getValue().andNot(RegionFile.readSlots(path));
            }
        }
        requested.values().removeIf(BitSet::isEmpty);
    }

    static EditBackup.Applied importGenerated(Path world, World.Dimension dimension, Map<Position, BitSet> generated,
                                             ExecutorService pool, Source source) throws Exception {
        // Generation may take minutes. Snapshot only the still-missing destinations, at import time.
        removeExisting(dimension, generated);
        return EditBackup.apply(world, World.paths(dimension, generated, List.of("region"), true),
                () -> write(dimension, generated, pool, source));
    }

    static Chunk chunk(Position position, int slot) {
        return new Chunk(position.x() * 32 + slot % 32, position.z() * 32 + slot / 32);
    }

    static long write(World.Dimension dimension, Map<Position, BitSet> missing, ExecutorService pool, Source source)
            throws IOException, InterruptedException {
        var jobs = new ArrayList<Callable<Long>>();
        missing.forEach((position, slots) -> jobs.add(() -> {
            var path = dimension.terrain(position);
            if (!Files.notExists(path) && RegionFile.readSlots(path).intersects(slots)) {
                throw new IOException("The destination changed during generation.");
            }
            try (var writer = new RegionFile.Rewrite(path, position)) {
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    writer.write(slot, source.read(chunk(position, slot)));
                }
                writer.commit();
            }
            return (long) slots.cardinality();
        }));
        return World.run(pool, jobs).stream().mapToLong(Long::longValue).sum();
    }
}
