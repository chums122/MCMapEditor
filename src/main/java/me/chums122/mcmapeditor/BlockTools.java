package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

final class BlockTools {
    static final List<String> STORES = List.of("poi", "region");
    static final List<String> TRANSFER_STORES = List.of("poi", "entities", "region");

    record Clipboard(int width, int height, int depth, int dataVersion, BlockState[] states,
                     Map<Integer, Nbt.Compound> blockEntities, List<Nbt.Compound> entities) {
        Clipboard(int width, int height, int depth, int dataVersion, BlockState[] states,
                  Map<Integer, Nbt.Compound> blockEntities) {
            this(width, height, depth, dataVersion, states, blockEntities, List.of());
        }

        BlockBounds at(int x, int y, int z) {
            return new BlockBounds(x, y, z, Math.addExact(x, width - 1),
                    Math.addExact(y, height - 1), Math.addExact(z, depth - 1));
        }
    }

    record Analysis(Map<String, Long> blocks, Map<String, Long> entities) {}
    record Inspection(BlockState state, Nbt.Compound blockEntity) {}

    @FunctionalInterface
    interface CellReader {
        void visit(int x, int y, int z, ChunkBlocks chunk) throws IOException;
    }

    @FunctionalInterface
    interface Operation {
        void apply(int x, int y, int z, ChunkBlocks chunk) throws IOException;
    }

    static Clipboard copy(World.Dimension dimension, BlockBounds bounds, ExecutorService pool)
            throws IOException, InterruptedException {
        BlockState[] states = new BlockState[bounds.volume()];
        var blockEntities = new ConcurrentHashMap<Integer, Nbt.Compound>();
        var version = new AtomicInteger();
        read(dimension, bounds, pool, (x, y, z, chunk) -> {
            int i = bounds.index(x, y, z);
            states[i] = chunk.get(x, y, z);
            Nbt.Compound entity = chunk.blockEntity(x, y, z);
            if (entity != null) {
                blockEntities.put(i, entity);
            }
        }, version);
        List<Callable<List<Nbt.Compound>>> entities = new ArrayList<>();
        bounds.chunks().forEach((position, slots) -> entities.add(() -> EntityFiles.copy(dimension, position, slots, bounds, version.get())));
        List<Nbt.Compound> copiedEntities = World.run(pool, entities).stream().flatMap(List::stream).toList();
        return new Clipboard(bounds.width(), bounds.height(), bounds.depth(), version.get(),
                states, Map.copyOf(blockEntities), copiedEntities);
    }

    static long fill(World.Dimension dimension, BlockBounds bounds, BlockState replacement,
                     BlockState match, ExecutorService pool) throws IOException, InterruptedException {
        return edit(dimension, bounds, pool, (x, y, z, chunk) -> {
            if (match == null || matches(chunk.get(x, y, z), match)) {
                chunk.set(x, y, z, replacement, null, false);
            }
        });
    }

    private static boolean matches(BlockState existing, BlockState match) {
        return existing.id().equals(match.id()) && (match.properties().isEmpty()
                || existing.properties().entrySet().containsAll(match.properties().entrySet()));
    }

    static long paste(World.Dimension dimension, Clipboard clipboard, BlockBounds destination, boolean includeAir,
                      ExecutorService pool) throws IOException, InterruptedException {
        return paste(dimension, clipboard, destination, includeAir, true, pool);
    }

    static long paste(World.Dimension dimension, Clipboard clipboard, BlockBounds destination, boolean includeAir,
                      boolean renewEntities, ExecutorService pool) throws IOException, InterruptedException {
        if (!clipboard.entities.isEmpty() && clipboard.dataVersion <= 0) {
            throw new IOException("The clipboard does not have a Minecraft data version for its entities.");
        }
        long blocks = edit(dimension, destination, pool, (x, y, z, chunk) -> {
            if (!clipboard.entities.isEmpty() && clipboard.dataVersion != chunk.version()) {
                throw new IOException("Pasting entities requires matching source and destination data versions.");
            }
            int index = destination.index(x, y, z);
            BlockState state = clipboard.states[index];
            if (state != null && (includeAir || !state.isAir())) {
                if (clipboard.dataVersion > chunk.version()) {
                    throw new IOException("The clipboard is from a newer Minecraft version than a target chunk. "
                            + "Open and upgrade the destination world in Minecraft first.");
                }
                Nbt.Compound entity = clipboard.blockEntities.get(index);
                if (entity != null && clipboard.dataVersion != chunk.version()) {
                    throw new IOException("Pasting block entity data requires matching source and destination data versions.");
                }
                chunk.set(x, y, z, state, entity, true);
            }
        });
        return blocks + EntityFiles.place(dimension, destination, clipboard.dataVersion, clipboard.entities, renewEntities, pool);
    }

    static long brush(World.Dimension dimension, Brush.Stroke stroke, BlockState replacement,
                      BlockState match, ExecutorService pool) throws IOException, InterruptedException {
        return edit(dimension, stroke.bounds(), pool, (x, y, z, chunk) -> {
            if (stroke.cells().contains(new Brush.Point(x, z))
                    && (match == null || matches(chunk.get(x, y, z), match))) {
                chunk.set(x, y, z, replacement, null, false);
            }
        });
    }

    static long flood(World.Dimension dimension, BlockBounds bounds, int seedX, int seedY, int seedZ,
                      BlockState replacement, ExecutorService pool) throws IOException, InterruptedException {
        if (!bounds.contains(seedX, seedY, seedZ)) {
            throw new IOException("The flood-fill starting block must be inside the selection.");
        }
        Clipboard terrain = copy(dimension, bounds, pool);
        int seed = bounds.index(seedX, seedY, seedZ);
        BlockState target = terrain.states[seed];
        if (target.equals(replacement)) {
            return 0;
        }
        BitSet connected = new BitSet(bounds.volume());
        int[] frontier = new int[bounds.volume()];
        connected.set(seed);
        frontier[0] = seed;
        int end = 1;
        int layer = bounds.width() * bounds.depth();
        for (int i = 0; i < end; i++) {
            int current = frontier[i];
            int x = current % bounds.width();
            int z = current / bounds.width() % bounds.depth();
            int y = current / layer;
            if (x > 0) end = enqueue(terrain, target, connected, frontier, end, current - 1);
            if (x + 1 < bounds.width()) end = enqueue(terrain, target, connected, frontier, end, current + 1);
            if (z > 0) end = enqueue(terrain, target, connected, frontier, end, current - bounds.width());
            if (z + 1 < bounds.depth()) end = enqueue(terrain, target, connected, frontier, end, current + bounds.width());
            if (y > 0) end = enqueue(terrain, target, connected, frontier, end, current - layer);
            if (y + 1 < bounds.height()) end = enqueue(terrain, target, connected, frontier, end, current + layer);
        }
        return edit(dimension, bounds, pool, (x, y, z, chunk) -> {
            if (connected.get(bounds.index(x, y, z))) {
                chunk.set(x, y, z, replacement, null, false);
            }
        });
    }

    private static int enqueue(Clipboard source, BlockState target, BitSet visited, int[] frontier,
                               int end, int nearby) {
        if (!visited.get(nearby) && target.equals(source.states[nearby])) {
            visited.set(nearby);
            frontier[end++] = nearby;
        }
        return end;
    }

    static Analysis analyze(World.Dimension dimension, BlockBounds bounds, ExecutorService pool)
            throws IOException, InterruptedException {
        List<Callable<Analysis>> jobs = new ArrayList<>();
        bounds.chunks().forEach((position, slots) -> jobs.add(() -> {
            Map<String, Long> blocks = new HashMap<>();
            Map<String, Long> entities = new HashMap<>();
            readRegion(dimension, position, slots, bounds, (x, y, z, chunk) -> {
                blocks.merge(chunk.get(x, y, z).id(), 1L, Long::sum);
            }, null);
            var entityPath = dimension.path().resolve("entities").resolve(position.fileName());
            if (Files.isRegularFile(entityPath)) {
                try (var file = new RegionFile(entityPath, position)) {
                    for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                        if (file.hasChunk(slot)) {
                            try (var in = file.openChunk(slot)) {
                                countEntities(Nbt.read(in).data().list("Entities"), bounds, entities);
                            }
                        }
                    }
                }
            }
            return new Analysis(blocks, entities);
        }));
        Map<String, Long> blocks = new HashMap<>();
        Map<String, Long> entities = new HashMap<>();
        for (Analysis region : World.run(pool, jobs)) {
            region.blocks.forEach((id, count) -> blocks.merge(id, count, Long::sum));
            region.entities.forEach((id, count) -> entities.merge(id, count, Long::sum));
        }
        return new Analysis(Map.copyOf(blocks), Map.copyOf(entities));
    }

    private static void countEntities(Nbt.TagList list, BlockBounds bounds, Map<String, Long> counts) {
        if (list == null) {
            return;
        }
        for (Object entry : list.values()) {
            if (entry instanceof Nbt.Compound entity) {
                Nbt.TagList pos = entity.list("Pos");
                if (pos != null && pos.values().size() == 3
                        && pos.values().get(0) instanceof Number x && pos.values().get(1) instanceof Number y
                        && pos.values().get(2) instanceof Number z
                        && bounds.contains((int) Math.floor(x.doubleValue()), (int) Math.floor(y.doubleValue()),
                        (int) Math.floor(z.doubleValue()))) {
                    counts.merge(entity.string("id", "(unknown)"), 1L, Long::sum);
                }
                countEntities(entity.list("Passengers"), bounds, counts);
            }
        }
    }

    static Inspection inspect(World.Dimension dimension, int x, int y, int z) throws IOException {
        var position = new Position(x >> 9, z >> 9);
        int slot = ((z >> 4) & 31) * 32 + ((x >> 4) & 31);
        try (var file = new RegionFile(dimension.terrain(position), position)) {
            ChunkBlocks chunk = readChunk(file, slot, dimension, x >> 4, z >> 4);
            return new Inspection(chunk.get(x, y, z), chunk.blockEntity(x, y, z));
        }
    }

    private static void read(World.Dimension dimension, BlockBounds bounds, ExecutorService pool,
                             CellReader reader, AtomicInteger version) throws IOException, InterruptedException {
        List<Callable<Void>> jobs = new ArrayList<>();
        bounds.chunks().forEach((position, slots) -> jobs.add(() -> {
            readRegion(dimension, position, slots, bounds, reader, version);
            return null;
        }));
        World.run(pool, jobs);
    }

    private static void readRegion(World.Dimension dimension, Position position, BitSet slots, BlockBounds bounds,
                                   CellReader reader, AtomicInteger version) throws IOException {
        if (!Files.isRegularFile(dimension.terrain(position))) {
            throw new IOException("Selection includes a missing region " + position.fileName());
        }
        try (var file = new RegionFile(dimension.terrain(position), position)) {
            for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                int chunkX = position.x() * 32 + slot % 32;
                int chunkZ = position.z() * 32 + slot / 32;
                ChunkBlocks chunk = readChunk(file, slot, dimension, chunkX, chunkZ);
                if (version != null) {
                    version.accumulateAndGet(chunk.version(), Math::max);
                }
                visit(bounds, chunkX, chunkZ, (x, y, z) -> reader.visit(x, y, z, chunk));
            }
        }
    }

    static long edit(World.Dimension dimension, BlockBounds bounds, ExecutorService pool, Operation operation)
            throws IOException, InterruptedException {
        List<Callable<Long>> jobs = new ArrayList<>();
        bounds.chunks().forEach((position, slots) -> jobs.add(() ->
                editRegion(dimension, position, slots, bounds, operation)));
        long changes = 0;
        for (long result : World.run(pool, jobs)) {
            changes += result;
        }
        return changes;
    }

    private static long editRegion(World.Dimension dimension, Position position, BitSet slots, BlockBounds bounds,
                                   Operation operation) throws IOException {
        long changed = 0;
        var changedSlots = new HashMap<Integer, Map<Integer, BitSet>>();
        var path = dimension.terrain(position);
        if (!Files.isRegularFile(path)) {
            throw new IOException("Selection includes a missing region " + position.fileName());
        }
        RegionFile.Rewrite writer = null;
        try {
            try (var file = new RegionFile(path, position)) {
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    int chunkX = position.x() * 32 + slot % 32;
                    int chunkZ = position.z() * 32 + slot / 32;
                    var root = readRoot(file, slot, chunkX, chunkZ);
                    ChunkBlocks chunk = new ChunkBlocks(root.data(), dimension);
                    chunk.validateWriteRange(bounds);
                    visit(bounds, chunkX, chunkZ, (x, y, z) -> operation.apply(x, y, z, chunk));
                    if (chunk.changes() != 0) {
                        if (!chunk.changedBlocks().isEmpty()) {
                            changedSlots.put(slot, chunk.changedBlocks());
                        }
                        changed += chunk.changes();
                        if (writer == null) {
                            writer = new RegionFile.Rewrite(path, position);
                        }
                        chunk.finish();
                        writer.write(slot, root);
                    }
                }
            }
            if (writer != null) {
                writer.commit();
            }
            if (!changedSlots.isEmpty()) {
                refreshPoi(dimension, position, changedSlots);
            }
            return changed;
        } finally {
            if (writer != null) {
                writer.close();
            }
        }
    }

    private static void refreshPoi(World.Dimension dimension, Position position,
                                   Map<Integer, Map<Integer, BitSet>> changedSlots) throws IOException {
        var directory = dimension.path().resolve("poi");
        var path = directory.resolve(position.fileName());
        if (Files.notExists(path)) {
            return;
        }
        RegionFile.Rewrite writer = null;
        try {
            try (var file = new RegionFile(path, position)) {
                for (var entry : changedSlots.entrySet()) {
                    int slot = entry.getKey();
                    if (!file.hasChunk(slot)) {
                        continue;
                    }
                    Nbt.Root root;
                    try (var in = file.openChunk(slot)) {
                        root = Nbt.read(in);
                    }
                    var sections = root.data().compound("Sections");
                    if (sections == null) {
                        throw new IOException("Unrecognized points-of-interest data in " + position.fileName());
                    }
                    boolean changed = false;
                    for (var hits : entry.getValue().entrySet()) {
                        Nbt.Compound section = sections.compound(Integer.toString(hits.getKey()));
                        if (section == null) {
                            continue;
                        }
                        Nbt.TagList records = section.list("Records");
                        if (records == null) {
                            throw new IOException("Invalid points-of-interest record list");
                        }
                        records.values().removeIf(record -> changedPoi(record, hits.getValue()));
                        section.put("Valid", (byte) 0);
                        changed = true;
                    }
                    if (changed) {
                        if (writer == null) {
                            writer = new RegionFile.Rewrite(path, position);
                        }
                        writer.write(slot, root);
                    }
                }
            }
            if (writer != null) {
                writer.commit();
            }
        } finally {
            if (writer != null) {
                writer.close();
            }
        }
    }

    private static boolean changedPoi(Object record, BitSet changed) {
        if (record instanceof Nbt.Compound tag) {
            if (tag.get("pos") instanceof int[] xyz && xyz.length == 3) {
                return changed.get(ChunkBlocks.index(xyz[0], xyz[1], xyz[2]));
            }
            if (tag.get("pos") instanceof Nbt.TagList xyz && xyz.type() == 3 && xyz.values().size() == 3) {
                return changed.get(ChunkBlocks.index((int) xyz.values().get(0), (int) xyz.values().get(1),
                        (int) xyz.values().get(2)));
            }
        }
        return false;
    }

    private static ChunkBlocks readChunk(RegionFile file, int slot, World.Dimension dimension, int chunkX, int chunkZ)
            throws IOException {
        return new ChunkBlocks(readRoot(file, slot, chunkX, chunkZ).data(), dimension);
    }

    private static Nbt.Root readRoot(RegionFile file, int slot, int chunkX, int chunkZ) throws IOException {
        if (!file.hasChunk(slot)) {
            throw new IOException("No saved terrain at chunk " + chunkX + ", " + chunkZ);
        }
        try (var input = file.openChunk(slot)) {
            var chunk = Nbt.read(input);
            if (chunk.data().integer("xPos", Integer.MIN_VALUE) != chunkX
                    || chunk.data().integer("zPos", Integer.MIN_VALUE) != chunkZ) {
                throw new IOException("Chunk coordinates disagree with its region index");
            }
            return chunk;
        }
    }

    @FunctionalInterface
    private interface CellVisitor {
        void visit(int x, int y, int z) throws IOException;
    }

    private static void visit(BlockBounds bounds, int chunkX, int chunkZ, CellVisitor visitor) throws IOException {
        int minX = Math.max(bounds.minX(), chunkX * 16);
        int minZ = Math.max(bounds.minZ(), chunkZ * 16);
        int maxX = Math.min(bounds.maxX(), chunkX * 16 + 15);
        int maxZ = Math.min(bounds.maxZ(), chunkZ * 16 + 15);
        for (int y = bounds.minY(); y <= bounds.maxY(); y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    visitor.visit(x, y, z);
                }
            }
        }
    }
}
