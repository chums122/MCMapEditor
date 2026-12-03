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
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

final class EntityFiles {
    record Point(double x, double y, double z) {
        static Point read(Nbt.TagList values) throws IOException {
            if (values == null || values.values().size() != 3
                    || !(values.values().get(0) instanceof Number x)
                    || !(values.values().get(1) instanceof Number y)
                    || !(values.values().get(2) instanceof Number z)
                    || !Double.isFinite(x.doubleValue()) || !Double.isFinite(y.doubleValue()) || !Double.isFinite(z.doubleValue())) {
                throw new IOException("Invalid entity position");
            }
            return new Point(x.doubleValue(), y.doubleValue(), z.doubleValue());
        }

        boolean inside(BlockBounds bounds) {
            return x >= bounds.minX() && x < bounds.maxX() + 1.0 && y >= bounds.minY() && y < bounds.maxY() + 1.0
                    && z >= bounds.minZ() && z < bounds.maxZ() + 1.0;
        }

        Nbt.TagList vector() {
            return new Nbt.TagList(6, List.of(x, y, z));
        }
    }

    @FunctionalInterface
    private interface EntityEdit {
        int apply(List<Nbt.Compound> group, int slot) throws IOException;
    }

    static List<Nbt.Compound> copy(World.Dimension dimension, Position position, BitSet slots, BlockBounds bounds, int dataVersion)
            throws IOException {
        Path path = region(dimension, position);
        List<Nbt.Compound> selection = new ArrayList<>();
        if (Files.notExists(path)) {
            return selection;
        }
        try (var file = new RegionFile(path, position)) {
            for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                if (file.hasChunk(slot)) {
                    Nbt.Compound stored = read(file, slot).data();
                    for (var entity : entities(stored)) {
                        if (movable(entity) && position(entity).inside(bounds)) {
                            if (stored.integer("DataVersion", 0) != dataVersion) {
                                throw new IOException("Upgrade the source's entity data in Minecraft before copying entities.");
                            }
                            selection.add(translate(entity, -bounds.minX(), -bounds.minY(), -bounds.minZ(), false));
                        }
                    }
                }
            }
        }
        return selection;
    }

    static long erase(World.Dimension dimension, BlockBounds bounds, ExecutorService pool)
            throws IOException, InterruptedException {
        List<Callable<Long>> jobs = new ArrayList<>();
        bounds.chunks().forEach((position, slots) -> jobs.add(() -> rewrite(dimension, position, slots, 0, (entities, slot) -> {
            int before = entities.size();
            for (var it = entities.iterator(); it.hasNext();) {
                Nbt.Compound entity = it.next();
                if (movable(entity) && position(entity).inside(bounds)) {
                    it.remove();
                }
            }
            return before - entities.size();
        })));
        return tally(World.run(pool, jobs));
    }

    static long place(World.Dimension dimension, BlockBounds destination, int dataVersion, List<Nbt.Compound> copied,
                      boolean renewUuid, ExecutorService pool) throws IOException, InterruptedException {
        Map<Position, Map<Integer, List<Nbt.Compound>>> grouped = new LinkedHashMap<>();
        for (var raw : copied) {
            if (!movable(raw)) {
                continue;
            }
            Nbt.Compound entity = translate(raw, destination.minX(), destination.minY(), destination.minZ(), renewUuid);
            Point pos = position(entity);
            if (!pos.inside(destination)) {
                throw new IOException("Entity position lies outside the destination selection");
            }
            int chunkX = (int) Math.floor(pos.x) >> 4;
            int chunkZ = (int) Math.floor(pos.z) >> 4;
            Position position = new Position(chunkX >> 5, chunkZ >> 5);
            int slot = (chunkZ & 31) * 32 + (chunkX & 31);
            grouped.computeIfAbsent(position, key -> new LinkedHashMap<>())
                    .computeIfAbsent(slot, key -> new ArrayList<>()).add(entity);
        }
        if (grouped.isEmpty()) {
            return 0;
        }
        Files.createDirectories(dimension.path().resolve("entities"));
        List<Callable<Long>> jobs = new ArrayList<>();
        grouped.forEach((position, slots) -> jobs.add(() -> {
            BitSet selected = new BitSet();
            slots.keySet().forEach(selected::set);
            return rewrite(dimension, position, selected, dataVersion, (entities, slot) -> {
                List<Nbt.Compound> placed = slots.get(slot);
                entities.addAll(placed);
                return placed.size();
            });
        }));
        return tally(World.run(pool, jobs));
    }

    private static Path region(World.Dimension dimension, Position position) {
        return dimension.path().resolve("entities").resolve(position.fileName());
    }

    private static boolean movable(Nbt.Compound entity) {
        return entity.get("id") instanceof String id && !id.equals("minecraft:player");
    }

    static Point position(Nbt.Compound entity) throws IOException {
        return Point.read(entity.list("Pos"));
    }

    private static Nbt.Compound translate(Nbt.Compound entity, int dx, int dy, int dz, boolean renewUuid) throws IOException {
        Nbt.Compound translated = Nbt.compound(entity);
        Point pos = position(entity);
        translated.put("Pos", new Point(pos.x + dx, pos.y + dy, pos.z + dz).vector());
        if (entity.get("block_pos") instanceof int[] anchor && anchor.length == 3) {
            translated.put("block_pos", new int[]{anchor[0] + dx, anchor[1] + dy, anchor[2] + dz});
        }
        if (entity.containsKey("TileX") && entity.containsKey("TileY") && entity.containsKey("TileZ")) {
            translated.put("TileX", entity.integer("TileX", 0) + dx);
            translated.put("TileY", entity.integer("TileY", 0) + dy);
            translated.put("TileZ", entity.integer("TileZ", 0) + dz);
        }
        if (renewUuid) {
            UUID uuid = UUID.randomUUID();
            long first = uuid.getMostSignificantBits();
            long last = uuid.getLeastSignificantBits();
            translated.put("UUID", new int[]{(int) (first >>> 32), (int) first, (int) (last >>> 32), (int) last});
            translated.remove("Leash");
            translated.remove("leash");
        }
        Nbt.TagList passengers = entity.list("Passengers");
        if (passengers != null) {
            List<Nbt.Compound> riders = new ArrayList<>();
            for (Object entry : passengers.values()) {
                if (entry instanceof Nbt.Compound rider && movable(rider)) {
                    riders.add(translate(rider, dx, dy, dz, renewUuid));
                }
            }
            translated.put("Passengers", Nbt.compounds(riders));
        }
        return translated;
    }

    private static Nbt.Root read(RegionFile file, int slot) throws IOException {
        try (var in = file.openChunk(slot)) {
            return Nbt.read(in);
        }
    }

    private static List<Nbt.Compound> entities(Nbt.Compound root) throws IOException {
        Nbt.TagList list = root.list("Entities");
        if (list == null) {
            throw new IOException("Entity chunk is missing its entity list");
        }
        List<Nbt.Compound> values = new ArrayList<>(list.values().size());
        for (Object item : list.values()) {
            if (!(item instanceof Nbt.Compound entity)) {
                throw new IOException("Invalid stored entity");
            }
            values.add(entity);
        }
        return values;
    }

    private static long rewrite(World.Dimension dimension, Position position, BitSet slots, int dataVersion,
                                EntityEdit operation) throws IOException {
        Path path = region(dimension, position);
        boolean present = !Files.notExists(path);
        if (!present && dataVersion == 0) {
            return 0;
        }
        RegionFile.Rewrite writer = null;
        long count = 0;
        try {
            try (var file = present ? new RegionFile(path, position) : null) {
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    boolean stored = file != null && file.hasChunk(slot);
                    if (!stored && dataVersion == 0) {
                        continue;
                    }
                    Nbt.Root root = stored ? read(file, slot) : new Nbt.Root("", Nbt.compound(Map.of(
                            "DataVersion", dataVersion, "Position", new int[]{position.x() * 32 + slot % 32,
                            position.z() * 32 + slot / 32}, "Entities", Nbt.compounds(List.of()))));
                    if (dataVersion != 0 && root.data().integer("DataVersion", 0) != dataVersion) {
                        throw new IOException("Upgrade the destination's entity data in Minecraft before pasting entities.");
                    }
                    List<Nbt.Compound> group = entities(root.data());
                    int edited = operation.apply(group, slot);
                    if (edited != 0) {
                        count += edited;
                        root.data().put("Entities", Nbt.compounds(group));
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
        return count;
    }

    private static long tally(List<Long> results) {
        return results.stream().mapToLong(Long::longValue).sum();
    }
}
