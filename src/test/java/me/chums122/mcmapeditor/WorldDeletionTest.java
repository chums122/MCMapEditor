package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldDeletionTest {
    private static final RegionFile.Position REGION = new RegionFile.Position(-1, -2);
    private static final int SELECTED = 1023;
    private static final int NEIGHBOR = 1022;
    private static final int SECTOR = 4096;
    private static final List<String> STORES = List.of("region", "entities", "poi");

    @TempDir Path root;

    @Test
    void deletesSelectedEntriesFromAllStoresAndPreservesNeighbor() throws Exception {
        for (String store : STORES) {
            makeRegion(store);
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            World.Edit edit = World.delete(dimension(), selection(), pool);
            assertTrue(edit.errors().isEmpty(), edit.errors().toString());
            assertEquals(1, edit.deleted());
        }
        for (String store : STORES) {
            Path directory = root.resolve(store);
            byte[] actual = Files.readAllBytes(directory.resolve(REGION.fileName()));
            byte[] expected = regionBytes();
            ByteBuffer.wrap(expected).putInt(SELECTED * 4, 0).putInt(SECTOR + SELECTED * 4, 0);
            assertArrayEquals(expected, actual);
            assertFalse(Files.exists(REGION.sidecar(directory, SELECTED)));
            assertTrue(Files.isRegularFile(REGION.sidecar(directory, NEIGHBOR)));
        }
    }

    @Test
    void keepsEveryStoreIntactIfAnotherStoreCannotBeStaged() throws Exception {
        Path terrain = makeRegion("region");
        Path entities = makeRegion("entities");
        Path poi = makeRegion("poi");
        byte[] truncated = Arrays.copyOf(regionBytes(), SECTOR);
        Files.write(terrain, truncated);
        try (var pool = Executors.newFixedThreadPool(2)) {
            World.Edit edit = World.delete(dimension(), selection(), pool);
            assertEquals(0, edit.deleted());
            assertEquals(selection(), edit.failed());
        }
        assertArrayEquals(truncated, Files.readAllBytes(terrain));
        assertArrayEquals(regionBytes(), Files.readAllBytes(poi));
        assertArrayEquals(regionBytes(), Files.readAllBytes(entities));
    }

    private World.Dimension dimension() {
        return new World.Dimension("minecraft:overworld", root);
    }

    private static Map<RegionFile.Position, BitSet> selection() {
        BitSet slots = new BitSet();
        slots.set(SELECTED);
        return Map.of(REGION, slots);
    }

    private Path makeRegion(String store) throws IOException {
        Path directory = Files.createDirectories(root.resolve(store));
        Path region = Files.write(directory.resolve(REGION.fileName()), regionBytes());
        Files.write(REGION.sidecar(directory, SELECTED), new byte[]{1, 2, 3});
        Files.write(REGION.sidecar(directory, NEIGHBOR), new byte[]{4, 5, 6});
        return region;
    }

    private static byte[] regionBytes() {
        var bytes = ByteBuffer.allocate(4 * SECTOR);
        bytes.putInt(SELECTED * 4, 2 << 8 | 1);
        bytes.putInt(NEIGHBOR * 4, 3 << 8 | 1);
        bytes.putInt(SECTOR + SELECTED * 4, 1234);
        bytes.putInt(SECTOR + NEIGHBOR * 4, 5678);
        bytes.putInt(2 * SECTOR, 1).put(2 * SECTOR + 4, (byte) 0x82);
        bytes.putInt(3 * SECTOR, 1).put(3 * SECTOR + 4, (byte) 0x82);
        return bytes.array();
    }
}
