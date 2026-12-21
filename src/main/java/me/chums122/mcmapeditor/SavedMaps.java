package me.chums122.mcmapeditor;

import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

final class SavedMaps {
    private static final int SIZE = 128;
    private static final IndexColorModel PALETTE = palette();
    private static final BufferedImage BLANK = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_BYTE_INDEXED, PALETTE);
    private static final Pattern LEGACY = Pattern.compile("map_([0-9]+)\\.dat");
    private static final Pattern MODERN = Pattern.compile("([0-9]+)\\.dat");
    private static final List<String> DIRECTORIES = List.of("data", "data/minecraft/maps",
            "dimensions/minecraft/overworld/data/minecraft/maps");

    record Stamp(long bytes, FileTime modified, Object key) {}

    record Entry(int id, Path relative, Stamp stamp, String dimension, int x, int z, int scale,
                 boolean locked, BufferedImage image, boolean blank, String error) {
        String label() {
            return "Map #" + id + (error != null ? " · Unreadable" : blank ? " · Blank" : locked ? " · Locked" : "");
        }
    }

    private static int mapId(Path relative) {
        if (relative.isAbsolute() || relative.getParent() == null) return -1;
        String directory = relative.getParent().toString().replace('\\', '/');
        if (!DIRECTORIES.contains(directory)) return -1;
        var pattern = directory.equals("data") ? LEGACY : MODERN;
        var match = pattern.matcher(relative.getFileName().toString());
        if (!match.matches()) return -1;
        try {
            return Integer.parseInt(match.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static List<Entry> list(Path world) throws IOException {
        Path root = world.toRealPath();
        var result = new ArrayList<Entry>();
        for (String directory : DIRECTORIES) {
            Path folder = root.resolve(directory);
            if (!Files.isDirectory(folder) || !folder.toRealPath().equals(folder)) continue;
            try (var files = Files.list(folder)) {
                for (Path file : files.toList()) {
                    Path relative = root.relativize(file);
                    int id = mapId(relative);
                    if (id < 0 || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    var stamp = stamp(file);
                    try {
                        result.add(read(file, relative, id, stamp));
                    } catch (IOException e) {
                        result.add(new Entry(id, relative, stamp, "", 0, 0, 0, false, null, false,
                                e.getMessage() == null ? "Invalid map data" : e.getMessage()));
                    }
                }
            }
        }
        result.sort(Comparator.comparingInt(Entry::id).thenComparing(Entry::relative));
        return List.copyOf(result);
    }

    private static Stamp stamp(Path file) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new IOException("Expected a regular map file: " + file);
        return new Stamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey());
    }

    private static Entry read(Path file, Path relative, int id, Stamp stamp) throws IOException {
        var data = Nbt.readGzip(file).data().compound("data");
        if (data == null || !(data.get("colors") instanceof byte[] colors) || colors.length != SIZE * SIZE) {
            throw new IOException("Missing or invalid 128 × 128 map colors");
        }
        boolean blank = true;
        for (byte color : colors) {
            if (Byte.toUnsignedInt(color) >= 4) {
                blank = false;
                break;
            }
        }
        var image = BLANK;
        if (!blank) {
            image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_BYTE_INDEXED, PALETTE);
            image.getRaster().setDataElements(0, 0, SIZE, SIZE, colors);
        }
        return new Entry(id, relative, stamp, data.string("dimension", "Unknown dimension"),
                data.integer("xCenter", 0), data.integer("zCenter", 0), data.integer("scale", 0),
                data.integer("locked", 0) != 0, image, blank, null);
    }

    static EditBackup.Applied delete(Path world, List<Entry> selected) throws Exception {
        Path root = world.toRealPath();
        var files = new ArrayList<Path>();
        for (var entry : selected) {
            Path file = root.resolve(entry.relative);
            if (entry.id < 0 || mapId(entry.relative) != entry.id
                    || !file.toRealPath().equals(file) || !stamp(file).equals(entry.stamp)) {
                throw new IOException("Map #" + entry.id + " changed. Reopen Saved Maps before deleting.");
            }
            files.add(file);
        }
        return EditBackup.apply(root, files, () -> {
            for (Path file : files) Files.delete(file);
            return (long) files.size();
        });
    }

    // Map bytes encode a six-bit material index and two bits of brightness.
    private static IndexColorModel palette() {
        int[] materials = {
            0x000000, 0x7fb238, 0xf7e9a3, 0xc7c7c7, 0xff0000, 0xa0a0ff, 0xa7a7a7, 0x007c00,
            0xffffff, 0xa4a8b8, 0x976d4d, 0x707070, 0x4040ff, 0x8f7748, 0xfffcf5, 0xd87f33,
            0xb24cd8, 0x6699d8, 0xe5e533, 0x7fcc19, 0xf27fa5, 0x4c4c4c, 0x999999, 0x4c7f99,
            0x7f3fb2, 0x334cb2, 0x664c33, 0x667f33, 0x993333, 0x191919, 0xfaee4d, 0x5cdbd5,
            0x4a80ff, 0x00d93a, 0x815631, 0x700200, 0xd1b1a1, 0x9f5224, 0x95576c, 0x706c8a,
            0xba8524, 0x677535, 0xa04d4e, 0x392923, 0x876b62, 0x575c5c, 0x7a4958, 0x4c3e5c,
            0x4c3223, 0x4c522a, 0x8e3c2e, 0x251610, 0xbd3031, 0x943f61, 0x5c191d, 0x167e86,
            0x3a8e8c, 0x562c3e, 0x14b485, 0x646464, 0xd8af93, 0x7fa796
        };
        int[] brightness = {180, 220, 255, 135};
        int[] colors = new int[256];
        for (int i = 4; i < materials.length * 4; i++) {
            int rgb = materials[i >> 2], shade = brightness[i & 3];
            int red = (rgb >> 16) * shade / 255;
            int green = (rgb >> 8 & 255) * shade / 255;
            int blue = (rgb & 255) * shade / 255;
            colors[i] = 0xff000000 | red << 16 | green << 8 | blue;
        }
        return new IndexColorModel(8, colors.length, colors, 0, true, 0, DataBuffer.TYPE_BYTE);
    }
}
