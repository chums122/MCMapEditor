package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChunkSurfaceTest {
    @Test
    void readsLegacyCompoundPalette() throws IOException {
        assertSurface(10, out -> {
            stringTag(out, "Name", "minecraft:grass_block");
            out.writeByte(0);
            stringTag(out, "Name", "minecraft:water");
            out.writeByte(0);
        });
    }

    @Test
    void readsModernStringPalette() throws IOException {
        assertSurface(8, out -> {
            out.writeUTF("minecraft:grass_block");
            out.writeUTF("minecraft:water");
        });
    }

    @Test
    void readsModernMixedPalette() throws IOException {
        assertSurface(10, out -> {
            stringTag(out, "", "minecraft:grass_block");
            out.writeByte(0);
            tag(out, 10, "properties");
            stringTag(out, "level", "1");
            out.writeByte(0);
            stringTag(out, "id", "minecraft:water");
            out.writeByte(0);
        });
    }

    private static void assertSurface(int paletteType, PaletteWriter palette) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            tag(out, 10, "");
            tag(out, 9, "sections");
            out.writeByte(10);
            out.writeInt(1);
            tag(out, 1, "Y");
            out.writeByte(-4);
            tag(out, 10, "block_states");
            tag(out, 9, "palette");
            out.writeByte(paletteType);
            out.writeInt(2);
            palette.write(out);
            tag(out, 12, "data");
            out.writeInt(256);
            for (int i = 0; i < 256; i++) {
                // The first column's topmost block uses palette index 1.
                out.writeLong(i == 240 ? 1 : 0);
            }
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            int[] pixels = ChunkSurface.read(in, false);
            assertEquals(BlockColors.of("minecraft:water"), pixels[0]);
            assertEquals(BlockColors.of("minecraft:grass_block"), pixels[1]);
        }
    }

    private static void stringTag(DataOutputStream out, String name, String value) throws IOException {
        tag(out, 8, name);
        out.writeUTF(value);
    }

    private static void tag(DataOutputStream out, int type, String name) throws IOException {
        out.writeByte(type);
        out.writeUTF(name);
    }

    private interface PaletteWriter {
        void write(DataOutputStream out) throws IOException;
    }
}
