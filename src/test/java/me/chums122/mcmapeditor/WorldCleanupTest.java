package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.WorldCleanup.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorldCleanupTest {
    @TempDir Path root;
    private static final String ID = "12345678-1234-1234-1234-123456789abc";

    @BeforeEach void init() throws IOException {
        root = root.toRealPath();
        Files.createDirectories(root.resolve("region"));
        Nbt.writeGzip(root.resolve("level.dat"), new Nbt.Root("", Nbt.compound(Map.of("Data",
                Nbt.compound(Map.of("SpawnX", 0, "SpawnZ", 0))))));
    }

    private Path file(String name, int length) throws IOException {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        byte[] bytes = new byte[length];
        if (length == 12288) { bytes[2] = 2; bytes[3] = 1; }
        return Files.write(path, bytes);
    }

    @Test void selectiveCleanupAndUndo() throws Exception {
        var junk = file("level123.dat", 0);
        file("players/.DS_Store", 5);
        var empty = file("entities/r.0.0.mca", 8192);
        file("region/r.0.0.mca", 0);
        var player = file("players/data/" + ID + ".dat", 12);
        file("players/data/" + ID + ".dat_old", 2);
        file("players/stats/" + ID + ".json", 2);
        file("advancements/" + ID + ".json", 2);
        var scoreboard = file("data/minecraft/scoreboard.dat", 2);
        var keep = List.of(file("level.dat_old", 0), file("level321.dat", 10), file("players/data/custom.dat", 2),
                file("data/minecraft/maps/12.dat", 10), file("region/r.1.1.mca", 15),
                file(".mcmapeditor-undo-existing/.DS_Store", 0));
        try (var world = World.open(root)) {
            var items = WorldCleanup.scan(root, world.dimensions).items();
            assertEquals(4, items.size());
            var selected = items.stream().filter(i -> i.kind() != Kind.SCOREBOARD).toList();
            var applied = WorldCleanup.apply(world, selected);
            assertEquals(8, applied.count());
            assertFalse(Files.exists(junk) || Files.exists(player) || Files.exists(empty));
            assertTrue(Files.exists(scoreboard));
            assertTrue(keep.stream().allMatch(Files::exists));
            try (var backup = applied.backup()) { backup.restore(); }
            assertTrue(selected.stream().flatMap(i -> i.files().stream()).allMatch(f -> Files.exists(f.path())));
        }
    }

    @Test void groupsDistantTerrainAndProtectsTicketNeighbors() throws Exception {
        file("region/r.63.0.mca", 12288);
        file("region/r.64.1.mca", 12288);
        file("region/r.-100.0.mca", 12288);
        file("region/r.-101.1.mca", 12288);
        var distant = file("region/r.100.0.mca", 12288);
        file("region/r.101.1.mca", 12288);
        file("entities/r.101.1.mca", 12288);
        file("poi/r.101.1.mca", 12288);
        var ticket = Nbt.compound(Map.of("type", "minecraft:forced", "chunk_pos", new int[]{-3200, 0}));
        var data = Nbt.compound(Map.of("tickets", new Nbt.TagList(10, List.of(ticket))));
        Nbt.writeGzip(file("data/minecraft/chunk_tickets.dat", 0), new Nbt.Root("", Nbt.compound(Map.of("data", data))));
        try (var world = World.open(root)) {
            var scan = WorldCleanup.scan(root, world.dimensions);
            assertTrue(scan.warnings().isEmpty());
            assertEquals(2, scan.items().size());
            var group = scan.items().stream().filter(i -> i.kind() == Kind.DISTANT).findFirst().orElseThrow();
            assertEquals(4, group.files().size());
            assertThrows(IOException.class, () -> WorldCleanup.apply(world, scan.items()));
            assertTrue(Files.exists(distant));
            var applied = WorldCleanup.apply(world, List.of(group));
            assertEquals(4, applied.count());
            assertFalse(Files.exists(distant));
            try (var backup = applied.backup()) { backup.restore(); }
            assertTrue(Files.exists(distant));
            file("region/c.3200.0.mcc", 5);
            assertTrue(WorldCleanup.scan(root, world.dimensions).items().stream().noneMatch(i -> i.kind() == Kind.DISTANT));
        }
    }

    @Test void changedCandidateAbortsEntireBatch() throws Exception {
        var board = file("data/scoreboard.dat", 5);
        var temp = file("level42.dat", 0);
        try (var world = World.open(root)) {
            var items = WorldCleanup.scan(root, world.dimensions).items();
            Files.writeString(temp, "now contains data");
            assertThrows(IOException.class, () -> WorldCleanup.apply(world, items));
            assertTrue(Files.exists(board));
            assertEquals("now contains data", Files.readString(temp));
        }
    }
}
