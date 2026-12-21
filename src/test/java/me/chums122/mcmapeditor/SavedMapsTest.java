package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SavedMapsTest {
    @TempDir Path world;

    private Path map(String relative, byte[] pixels) throws IOException {
        Path path = world.resolve(relative);
        Files.createDirectories(path.getParent());
        var data = Nbt.compound(Map.of("colors", pixels, "xCenter", -64, "zCenter", 192, "locked", (byte) 1,
                "scale", (byte) 2, "dimension", "minecraft:overworld"));
        Nbt.writeGzip(path, new Nbt.Root("", Nbt.compound(Map.of("data", data))));
        return path;
    }

    @Test
    void listsNumericIdsAndRendersUnsignedColorsInBothFormats() throws Exception {
        assertTrue(SavedMaps.list(world).isEmpty());
        byte[] pixels = new byte[128 * 128];
        pixels[1] = 50;
        pixels[128] = (byte) 130;
        pixels[129] = 16;
        map("data/map_10.dat", pixels);
        map("data/minecraft/maps/2.dat", new byte[128 * 128]);
        map("dimensions/minecraft/overworld/data/minecraft/maps/11.dat", new byte[3]);
        Files.writeString(world.resolve("data/minecraft/maps/12.dat"), "bad gzip");
        Files.writeString(world.resolve("data/minecraft/maps/last_id.dat"), "counter");
        Files.writeString(world.resolve("data/map_4.dat_old"), "backup");
        var maps = SavedMaps.list(world);
        assertEquals(List.of(2, 10, 11, 12), maps.stream().map(SavedMaps.Entry::id).toList());
        assertTrue(maps.getFirst().blank());
        assertNotNull(maps.get(2).error());
        assertNotNull(maps.get(3).error());
        var entry = maps.get(1);
        assertTrue(entry.locked());
        assertEquals(-64, entry.x());
        assertEquals(192, entry.z());
        assertEquals(2, entry.scale());
        assertEquals("minecraft:overworld", entry.dimension());
        assertFalse(entry.blank());
        assertEquals(0, entry.image().getRGB(0, 0));
        assertEquals(0xff4040ff, entry.image().getRGB(1, 0));
        assertEquals(0xff4a80ff, entry.image().getRGB(0, 1));
        assertEquals(0xffb40000, entry.image().getRGB(1, 1));
    }

    @Test
    void deletesOnlySelectedMapsWithOneUndoAndRedo() throws Exception {
        var first = map("data/minecraft/maps/1.dat", new byte[16384]);
        var second = map("data/minecraft/maps/2.dat", new byte[16384]);
        var third = map("data/minecraft/maps/3.dat", new byte[16384]);
        var counter = Files.writeString(first.resolveSibling("last_id.dat"), "keep");
        byte[] before = Files.readAllBytes(first);
        var maps = SavedMaps.list(world);
        var edit = SavedMaps.delete(world, List.of(maps.getFirst(), maps.getLast()));
        try (var undo = edit.backup()) {
            assertEquals(2, edit.count());
            assertFalse(Files.exists(first));
            assertTrue(Files.exists(second));
            assertFalse(Files.exists(third));
            try (var redo = EditBackup.capture(world, undo.files())) {
                undo.restore();
                assertArrayEquals(before, Files.readAllBytes(first));
                assertTrue(Files.exists(third));
                redo.restore();
                assertEquals(List.of(2), SavedMaps.list(world).stream().map(SavedMaps.Entry::id).toList());
            }
        }
        assertEquals("keep", Files.readString(counter));
    }

    @Test
    void rejectsStaleSelectionBeforeAnyDeletion() throws Exception {
        Path first = map("data/map_1.dat", new byte[16384]);
        Path second = map("data/map_2.dat", new byte[16384]);
        var selected = SavedMaps.list(world);
        Files.writeString(second, "replacement");
        assertThrows(IOException.class, () -> SavedMaps.delete(world, selected));
        assertTrue(Files.exists(first));
        assertEquals("replacement", Files.readString(second));
        var single = SavedMaps.delete(world, List.of(selected.getFirst()));
        try (var undo = single.backup()) {
            assertFalse(Files.exists(first));
            undo.restore();
            assertTrue(Files.exists(first));
        }
    }
}
