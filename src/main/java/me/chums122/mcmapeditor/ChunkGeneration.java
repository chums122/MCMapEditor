package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

final class ChunkGeneration {
    // Generation coordinates are inclusive chunks, independent of the block clipboard volume limit.
    record Area(int minX, int minZ, int maxX, int maxZ) {
        Area {
            if (minX < -1_875_000 || minZ < -1_875_000 || maxX >= 1_875_000 || maxZ >= 1_875_000
                    || minX > maxX || minZ > maxZ) {
                throw new IllegalArgumentException("Enter a valid Minecraft chunk rectangle.");
            }
        }

        Area(BlockBounds blocks) {
            this(blocks.minX() >> 4, blocks.minZ() >> 4, blocks.maxX() >> 4, blocks.maxZ() >> 4);
        }

        long count() {
            return (maxX - minX + 1L) * (maxZ - minZ + 1L);
        }

        // Cut the overlap out as at most four non-overlapping strips. This keeps even
        // very large selections compact, without allocating a bit per selected chunk.
        void subtract(Area other, List<Area> output) {
            int left = Math.max(minX, other.minX), right = Math.min(maxX, other.maxX);
            int top = Math.max(minZ, other.minZ), bottom = Math.min(maxZ, other.maxZ);
            if (left > right || top > bottom) {
                output.add(this);
                return;
            }
            if (minZ < top) output.add(new Area(minX, minZ, maxX, top - 1));
            if (bottom < maxZ) output.add(new Area(minX, bottom + 1, maxX, maxZ));
            if (minX < left) output.add(new Area(minX, top, left - 1, bottom));
            if (right < maxX) output.add(new Area(right + 1, top, maxX, bottom));
        }

        BitSet slots(Position position) {
            int baseX = position.x() * 32, baseZ = position.z() * 32;
            int left = Math.max(0, minX - baseX), right = Math.min(31, maxX - baseX);
            var result = new BitSet(RegionFile.SLOTS);
            if (left <= right) {
                for (int z = Math.max(0, minZ - baseZ); z <= Math.min(31, maxZ - baseZ); z++) {
                    result.set(z * 32 + left, z * 32 + right + 1);
                }
            }
            return result;
        }
    }

    record Selection(List<Area> areas) {
        Selection {
            areas = List.copyOf(areas);
        }

        long count() {
            return areas.stream().mapToLong(Area::count).sum();
        }

        Selection edit(Area rectangle, boolean remove, boolean toggle) {
            var result = new ArrayList<Area>();
            for (var area : areas) area.subtract(rectangle, result);
            if (!remove && (!toggle || result.equals(areas))) result.add(rectangle);
            return new Selection(result);
        }
    }

    record Chunk(int x, int z) {
        String coordinates() { return x + " " + z; }
    }

    static final class Progress {
        volatile long completed;
        volatile String stage = "Checking existing chunks…";
        volatile boolean cancelled;

        void check() throws IOException {
            if (cancelled) throw new IOException("Generation cancelled. Changes from this job were rolled back.");
        }
    }

    interface Source {
        Nbt.Root read(Chunk chunk) throws IOException;
    }

    interface Batch {
        long generate(Map<Position, BitSet> missing, EditBackup backup) throws Exception;
    }

    static EditBackup.Applied run(Path world, World.Dimension dimension, Selection selection, Progress progress,
                                  int regionsPerBatch, Batch batch) throws Exception {
        if (!dimension.path().resolve("region").toRealPath().startsWith(world.toRealPath())) {
            throw new IOException("Region directory is outside the world.");
        }
        return EditBackup.apply(world, List.of(), backup -> {
            var pending = new LinkedHashMap<Position, BitSet>();
            long generated = 0;
            long pendingCount = 0;
            for (Area area : selection.areas) {
                for (int z = area.minZ >> 5; z <= area.maxZ >> 5; z++) {
                    for (int x = area.minX >> 5; x <= area.maxX >> 5; x++) {
                        progress.check();
                        var position = new Position(x, z);
                        var slots = area.slots(position);
                        int selected = slots.cardinality();
                        removeExisting(dimension, position, slots);
                        progress.completed += selected - slots.cardinality();
                        if (slots.isEmpty()) continue;
                        pending.computeIfAbsent(position, key -> new BitSet()).or(slots);
                        pendingCount += slots.cardinality();
                        if (pending.size() >= regionsPerBatch) {
                            generated += batch.generate(pending, backup);
                            progress.completed += pendingCount;
                            pending.clear();
                            pendingCount = 0;
                        }
                    }
                }
            }
            if (!pending.isEmpty()) {
                generated += batch.generate(pending, backup);
                progress.completed += pendingCount;
            }
            progress.check();
            return generated;
        });
    }

    private static void removeExisting(World.Dimension dimension, Position position, BitSet slots) throws IOException {
        var path = dimension.terrain(position);
        if (!Files.notExists(path)) slots.andNot(RegionFile.readSlots(path));
    }

    static Chunk chunk(Position position, int slot) {
        return new Chunk(position.x() * 32 + slot % 32, position.z() * 32 + slot / 32);
    }

    static long write(World.Dimension dimension, Map<Position, BitSet> missing, ExecutorService pool,
                      EditBackup backup, Progress progress, Source source) throws IOException, InterruptedException {
        progress.stage = "Writing regions…";
        var jobs = new ArrayList<Callable<Long>>();
        missing.forEach((position, slots) -> jobs.add(() -> {
            progress.check();
            // Minecraft may take minutes to finish a batch. Leave newly occupied slots alone.
            removeExisting(dimension, position, slots);
            if (slots.isEmpty()) return 0L;
            try (var writer = new RegionFile.Rewrite(dimension.terrain(position), position)) {
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    progress.check();
                    writer.write(slot, source.read(chunk(position, slot)));
                }
                progress.check();
                writer.commit(backup);
            }
            return (long) slots.cardinality();
        }));
        return World.run(pool, jobs).stream().mapToLong(Long::longValue).sum();
    }
}
