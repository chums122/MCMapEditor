package me.chums122.mcmapeditor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class WorldLocations {
    record Location(String dimension, int x, int y, int z) {}
    record Player(String label, Path path, boolean embedded) {
        @Override public String toString() { return label; }
    }

    static int dataVersion(Path world) throws IOException {
        return data(readLevel(world)).integer("DataVersion", 0);
    }

    static Location spawn(Path world) throws IOException {
        Nbt.Compound data = data(readLevel(world));
        Nbt.Compound spawn = data.compound("spawn");
        if (spawn != null && spawn.get("pos") instanceof int[] coordinates && coordinates.length == 3) {
            return new Location(spawn.string("dimension", "minecraft:overworld"),
                    coordinates[0], coordinates[1], coordinates[2]);
        }
        return new Location("minecraft:overworld", data.integer("SpawnX", 0),
                data.integer("SpawnY", 64), data.integer("SpawnZ", 0));
    }

    static void setSpawn(Path world, Location position) throws IOException {
        Nbt.Root root = readLevel(world);
        Nbt.Compound data = data(root);
        Nbt.Compound spawn = data.compound("spawn");
        if (spawn != null) {
            spawn.put("pos", new int[]{position.x, position.y, position.z});
            spawn.put("dimension", position.dimension);
        } else {
            if (!position.dimension.equals("minecraft:overworld")) {
                throw new IOException("This save format supports world spawn in the Overworld.");
            }
            data.put("SpawnX", position.x);
            data.put("SpawnY", position.y);
            data.put("SpawnZ", position.z);
        }
        write(world.resolve("level.dat"), root);
    }

    static List<Player> players(Path world) throws IOException {
        List<Player> players = new ArrayList<>();
        Nbt.Compound local = data(readLevel(world)).compound("Player");
        if (local != null) {
            players.add(new Player("Single-player (level.dat)", world.resolve("level.dat"), true));
        }
        for (String directory : List.of("players/data", "playerdata")) {
            Path path = world.resolve(directory);
            if (!Files.isDirectory(path)) {
                continue;
            }
            try (var entries = Files.list(path)) {
                for (Path file : entries.filter(Files::isRegularFile).sorted().toList()) {
                    String name = file.getFileName().toString();
                    if (name.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\.dat")) {
                        players.add(new Player(name.substring(0, name.length() - 4), file, false));
                    }
                }
            }
        }
        return List.copyOf(players);
    }

    static void move(Player player, Location position) throws IOException {
        Nbt.Root root = Nbt.readGzip(player.path);
        Nbt.Compound payload = player.embedded ? data(root).compound("Player") : root.data();
        if (payload == null) {
            throw new IOException("The selected player has no saved data");
        }
        payload.put("Pos", new Nbt.TagList(6, List.of(position.x + 0.5, (double) position.y, position.z + 0.5)));
        payload.put("Dimension", position.dimension);
        payload.put("Motion", new Nbt.TagList(6, List.of(0.0, 0.0, 0.0)));
        payload.remove("RootVehicle");
        payload.remove("FallDistance");
        payload.remove("fall_distance");
        write(player.path, root);
    }

    static String describe(Nbt.Compound value) {
        if (value == null) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        describe(value, result, 0);
        return result.toString();
    }

    private static void describe(Nbt.Compound value, StringBuilder result, int depth) {
        for (Map.Entry<String, Object> entry : value.entrySet()) {
            if (result.length() > 20_000 || depth >= 16) {
                result.append("…\n");
                break;
            }
            result.append("  ".repeat(depth)).append(entry.getKey()).append(" = ");
            switch (entry.getValue()) {
                case Nbt.Compound nested -> {
                    result.append("\n");
                    describe(nested, result, depth + 1);
                }
                case Nbt.TagList list -> result.append('[').append(list.values().size()).append(" items]\n");
                case byte[] array -> result.append("byte[").append(array.length).append("]\n");
                case int[] array -> result.append("int[").append(array.length).append("]\n");
                case long[] array -> result.append("long[").append(array.length).append("]\n");
                default -> result.append(entry.getValue()).append('\n');
            }
        }
    }

    private static Nbt.Root readLevel(Path world) throws IOException {
        return Nbt.readGzip(world.resolve("level.dat"));
    }

    private static Nbt.Compound data(Nbt.Root root) throws IOException {
        Nbt.Compound data = root.data().compound("Data");
        if (data == null) {
            throw new IOException("level.dat has no world metadata");
        }
        return data;
    }

    private static void write(Path path, Nbt.Root root) throws IOException {
        Path staged = Files.createTempFile(path.getParent(), ".mcmapeditor-metadata-", ".tmp");
        try {
            Nbt.writeGzip(staged, root);
            RegionFile.replace(staged, path);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
