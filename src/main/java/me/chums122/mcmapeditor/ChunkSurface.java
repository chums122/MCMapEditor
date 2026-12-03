package me.chums122.mcmapeditor;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class ChunkSurface {
    private static final int MAX_COLLECTION = 1 << 24;
    private static final int TRANSPARENT = 0;
    private static final MinecraftTextures.Swatch AIR = new MinecraftTextures.Swatch(0, null);
    private static final int SIZE = 16;

    private record Section(int y, MinecraftTextures.Swatch[] colors, long[] data) {}

    // Only retain the section palettes and their packed block-state arrays.
    static int[] read(DataInputStream in, boolean nether) throws IOException {
        return read(in, MinecraftTextures.NONE, nether ? 120 : Integer.MAX_VALUE, 1);
    }

    static int[] read(DataInputStream in, MinecraftTextures textures, int ceiling, int detail) throws IOException {
        require(in.readUnsignedByte(), 10);
        in.readUTF();
        List<Section> sections = List.of();
        for (int type; (type = in.readUnsignedByte()) != 0;) {
            String name = in.readUTF();
            if (type == 9 && name.equals("sections")) {
                sections = readSections(in, textures, ceiling);
            } else {
                skip(in, type, 0);
            }
        }
        return render(sections, ceiling, detail);
    }

    private static List<Section> readSections(DataInputStream in, MinecraftTextures textures, int ceiling) throws IOException {
        int type = in.readUnsignedByte();
        int size = count(in);
        if (size == 0) {
            return List.of();
        }
        require(type, 10);
        if (size > 256) {
            throw new IOException("Too many chunk sections");
        }
        List<Section> sections = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            int y = 0;
            MinecraftTextures.Swatch[] colors = null;
            long[] data = null;
            for (int tag; (tag = in.readUnsignedByte()) != 0;) {
                String name = in.readUTF();
                if (tag == 1 && name.equals("Y")) {
                    y = in.readByte();
                } else if (tag == 10 && name.equals("block_states")) {
                    for (int state; (state = in.readUnsignedByte()) != 0;) {
                        String key = in.readUTF();
                        if (state == 9 && key.equals("palette")) {
                            colors = readPalette(in, textures);
                        } else if (state == 12 && key.equals("data")) {
                            data = readStates(in);
                        } else {
                            skip(in, state, 0);
                        }
                    }
                } else {
                    skip(in, tag, 0);
                }
            }
            if (colors != null && colors.length != 0 && y * SIZE <= ceiling) {
                sections.add(new Section(y, colors, data));
            }
        }
        sections.sort(Comparator.comparingInt(Section::y).reversed());
        return sections;
    }

    private static MinecraftTextures.Swatch[] readPalette(DataInputStream in, MinecraftTextures textures) throws IOException {
        int type = in.readUnsignedByte();
        int size = count(in);
        if (size == 0 || size > 4096) {
            throw new IOException("Invalid block palette size");
        }
        if (type != 8 && type != 10) {
            throw new IOException("Unexpected block palette tag type " + type);
        }
        var colors = new MinecraftTextures.Swatch[size];
        for (int i = 0; i < size; i++) {
            String block = type == 8 ? in.readUTF() : readPaletteCompound(in);
            var swatch = textures.get(block);
            if (swatch == null) {
                int color = BlockColors.of(block);
                swatch = color == 0 ? AIR : new MinecraftTextures.Swatch(color, null);
            }
            colors[i] = swatch;
        }
        return colors;
    }

    private static String readPaletteCompound(DataInputStream in) throws IOException {
        String block = null;
        for (int tag; (tag = in.readUnsignedByte()) != 0;) {
            String key = in.readUTF();
            // Modern mixed lists wrap a bare block ID inside a compound with an empty key.
            if (tag == 8 && (key.equals("Name") || key.equals("id") || key.isEmpty())) {
                block = in.readUTF();
            } else {
                skip(in, tag, 0);
            }
        }
        if (block == null) {
            throw new IOException("Block palette entry has no ID");
        }
        return block;
    }

    private static long[] readStates(DataInputStream in) throws IOException {
        int size = count(in);
        if (size > 1024) {
            throw new IOException("Invalid packed block-state length");
        }
        long[] data = new long[size];
        for (int i = 0; i < data.length; i++) {
            data[i] = in.readLong();
        }
        return data;
    }

    private static int[] render(List<Section> sections, int ceiling, int detail) throws IOException {
        var surface = new MinecraftTextures.Swatch[SIZE * SIZE];
        int[] heights = new int[surface.length];
        int unresolved = surface.length;
        for (Section section : sections) {
            int top = (int) Math.min(15, (long) ceiling - section.y * SIZE);
            if (top < 0 || (section.colors.length == 1 && section.colors[0].color() == TRANSPARENT)) {
                continue;
            }
            int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(section.colors.length - 1));
            int perLong = Long.SIZE / bits;
            int mask = (1 << bits) - 1;
            if (section.colors.length > 1 && (section.data == null
                    || section.data.length != (4096 + perLong - 1) / perLong)) {
                throw new IOException("Missing or malformed block-state data");
            }
            for (int column = 0; column < surface.length; column++) {
                if (surface[column] != null) {
                    continue;
                }
                for (int y = top; y >= 0; y--) {
                    int index = y * SIZE * SIZE + column;
                    int paletteIndex = section.colors.length == 1 ? 0
                            : (int) (section.data[index / perLong] >>> ((index % perLong) * bits)) & mask;
                    if (paletteIndex >= section.colors.length) {
                        throw new IOException("Block-state index outside its palette");
                    }
                    var color = section.colors[paletteIndex];
                    if (color.color() != TRANSPARENT) {
                        surface[column] = color;
                        heights[column] = section.y * SIZE + y;
                        unresolved--;
                        break;
                    }
                }
            }
            if (unresolved == 0) {
                break;
            }
        }
        int width = SIZE * detail;
        int[] pixels = new int[width * width];
        for (int i = 0; i < surface.length; i++) {
            var swatch = surface[i];
            if (swatch == null) {
                continue;
            }
            int delta = i >= SIZE && surface[i - SIZE] != null ? heights[i] - heights[i - SIZE] : 0;
            int shade = 100 + Math.clamp(delta, -3, 3) * 6;
            int start = (i / SIZE * width + i % SIZE) * detail;
            int[] texture = detail > 1 ? swatch.pixels() : null;
            int solid = BlockColors.shade(swatch.color(), shade);
            for (int z = 0; z < detail; z++) {
                for (int x = 0; x < detail; x++) {
                    pixels[start + z * width + x] = texture == null ? solid
                            : BlockColors.shade(texture[z * detail + x], shade);
                }
            }
        }
        return pixels;
    }

    private static int count(DataInputStream in) throws IOException {
        int value = in.readInt();
        if (value < 0 || value > MAX_COLLECTION) {
            throw new IOException("Invalid NBT collection length");
        }
        return value;
    }

    private static void require(int actual, int expected) throws IOException {
        if (actual != expected) {
            throw new IOException("Unexpected NBT tag type " + actual);
        }
    }

    private static void skip(DataInputStream in, int type, int depth) throws IOException {
        if (depth > 128) {
            throw new IOException("NBT nesting exceeds 128 levels");
        }
        switch (type) {
            case 1 -> in.skipNBytes(1);
            case 2 -> in.skipNBytes(2);
            case 3, 5 -> in.skipNBytes(4);
            case 4, 6 -> in.skipNBytes(8);
            case 7 -> in.skipNBytes(count(in));
            case 8 -> in.skipNBytes(in.readUnsignedShort());
            case 9 -> {
                int elementType = in.readUnsignedByte();
                int size = count(in);
                for (int i = 0; i < size; i++) {
                    skip(in, elementType, depth + 1);
                }
            }
            case 10 -> {
                for (int child; (child = in.readUnsignedByte()) != 0;) {
                    in.skipNBytes(in.readUnsignedShort());
                    skip(in, child, depth + 1);
                }
            }
            case 11 -> in.skipNBytes((long) count(in) * Integer.BYTES);
            case 12 -> in.skipNBytes((long) count(in) * Long.BYTES);
            default -> throw new IOException("Unknown NBT tag type " + type);
        }
    }
}
