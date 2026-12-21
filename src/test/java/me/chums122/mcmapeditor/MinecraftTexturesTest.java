package me.chums122.mcmapeditor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class MinecraftTexturesTest {
    @TempDir Path root;

    @Test
    void tintsGrayscaleWaterInBothMapAndTextureViews() throws Exception {
        Path client = root.resolve("water.jar");
        var image = new BufferedImage(16, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.WHITE);
        graphics.fillRect(0, 0, 16, 16);
        graphics.dispose();
        try (var jar = new JarOutputStream(Files.newOutputStream(client))) {
            put(jar, "blockstates/water.json", "{}".getBytes(StandardCharsets.UTF_8));
            var png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            put(jar, "textures/block/water_still.png", png.toByteArray());
        }
        var water = MinecraftTextures.load(client).get("minecraft:water");
        assertEquals(0xff488bea, water.color());
        assertEquals(water.color(), water.pixels()[0]);
    }

    @Test
    void resolvesTheTopFaceThroughItsParentAndSamplesTheClientPng() throws Exception {
        Path client = root.resolve("client.jar");
        var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, x < 8 ? 0xff112233 : 0xffbbccdd);
            }
        }
        try (var jar = new JarOutputStream(Files.newOutputStream(client))) {
            put(jar, "blockstates/stone.json", """
                    {"variants":{"":{"model":"minecraft:block/stone"}}}
                    """.getBytes(StandardCharsets.UTF_8));
            put(jar, "models/block/stone.json", """
                    {"parent":"minecraft:block/base","textures":{"top":"minecraft:block/from_jar"}}
                    """.getBytes(StandardCharsets.UTF_8));
            put(jar, "models/block/base.json", """
                    {"elements":[{"faces":{"up":{"texture":"#top"}}}]}
                    """.getBytes(StandardCharsets.UTF_8));
            var png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            put(jar, "textures/block/from_jar.png", png.toByteArray());
        }

        var swatch = MinecraftTextures.load(client).get("minecraft:stone");
        assertNotNull(swatch);
        assertEquals(0xff667788, swatch.color());
        assertEquals(0xff112233, swatch.pixels()[0]);
        assertEquals(0xffbbccdd, swatch.pixels()[3]);
    }

    private static void put(JarOutputStream jar, String filename, byte[] bytes) throws Exception {
        jar.putNextEntry(new JarEntry("assets/minecraft/" + filename));
        jar.write(bytes);
        jar.closeEntry();
    }
}
