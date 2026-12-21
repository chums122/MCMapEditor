package me.chums122.mcmapeditor;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

final class MinecraftTextures {
    static final int SCALE = 4;
    static final MinecraftTextures NONE = new MinecraftTextures(null, Map.of());

    record Swatch(int color, int[] pixels) {}

    private final Path source;
    private final Map<String, Swatch> blocks;

    private MinecraftTextures(Path source, Map<String, Swatch> blocks) {
        this.source = source;
        this.blocks = blocks;
    }

    Path source() {
        return source;
    }

    Swatch get(String block) {
        return blocks.get(block);
    }

    boolean knows(String block) {
        return blocks.containsKey(block);
    }

    static Path minecraftDirectory() {
        String platform = System.getProperty("os.name", "");
        Path home = Path.of(System.getProperty("user.home"));
        if (platform.startsWith("Mac")) {
            return home.resolve("Library/Application Support/minecraft");
        }
        String appData = System.getenv("APPDATA");
        if (platform.startsWith("Windows") && appData != null) {
            return Path.of(appData).resolve(".minecraft");
        }
        return home.resolve(".minecraft");
    }

    static MinecraftTextures detect(Path world) {
        try {
            var data = Nbt.readGzip(world.resolve("level.dat")).data().compound("Data");
            Path jar = installedClient(data);
            if (jar != null) {
                return load(jar);
            }
        } catch (IOException ignored) {
            // Opening a world also works without an available client jar.
        }
        return NONE;
    }

    static Path installedClient(Nbt.Compound levelData) {
        var version = levelData == null ? null : levelData.compound("Version");
        String name = version == null ? null : version.string("Name", null);
        if (name == null || !name.matches("[A-Za-z0-9._-]+") || name.equals(".") || name.equals("..")) {
            return null;
        }
        Path jar = minecraftDirectory().resolve("versions").resolve(name).resolve(name + ".jar");
        return Files.isRegularFile(jar) ? jar : null;
    }

    static MinecraftTextures load(Path path) throws IOException {
        var blocks = new HashMap<String, Swatch>();
        try (var jar = new JarFile(path.toFile(), false)) {
            var loader = new Loader(jar);
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entry = entries.nextElement().getName();
                if (entry.startsWith("assets/minecraft/blockstates/") && entry.endsWith(".json")) {
                    String name = entry.substring("assets/minecraft/blockstates/".length(), entry.length() - 5);
                    String id = "minecraft:" + name;
                    int base = BlockColors.of(id);
                    if (name.equals("water") || name.equals("bubble_column") || name.equals("kelp")
                            || name.equals("kelp_plant") || name.equals("seagrass") || name.equals("tall_seagrass")) {
                        // The client supplies grayscale water frames and applies the biome tint at runtime.
                        var water = loader.swatch("minecraft:block/water_still", base, 0x488bea);
                        blocks.put(id, water == null ? new Swatch(base, null) : water);
                        continue;
                    }
                    String model = findModel(loader.json(entry));
                    String texture = loader.topTexture(model);
                    var swatch = loader.swatch(texture, base, tint(name));
                    if (swatch == null) {
                        for (String suffix : List.of("_top", "", "_side")) {
                            swatch = loader.swatch("minecraft:block/" + name + suffix, base, tint(name));
                            if (swatch != null) {
                                break;
                            }
                        }
                    }
                    blocks.put(id, swatch == null ? new Swatch(base, null) : swatch);
                }
            }
        }
        if (blocks.isEmpty()) {
            throw new IOException("The selected JAR has no Minecraft block assets. Choose a client version JAR.");
        }
        return new MinecraftTextures(path.toAbsolutePath(), Map.copyOf(blocks));
    }

    private static int tint(String block) {
        if (block.equals("grass_block") || block.equals("short_grass") || block.equals("fern")
                || block.equals("tall_grass")) {
            return 0x84ad58;
        }
        if (block.endsWith("_leaves") && !block.contains("cherry") && !block.contains("azalea")
                && !block.startsWith("pale_") && !block.contains("poplar")) {
            return 0x72a449;
        }
        return 0;
    }

    private static String findModel(JsonElement node) {
        if (node == null) {
            return null;
        }
        if (node.isJsonArray()) {
            for (JsonElement value : node.getAsJsonArray()) {
                String model = findModel(value);
                if (model != null) {
                    return model;
                }
            }
        } else if (node.isJsonObject()) {
            JsonObject object = node.getAsJsonObject();
            String direct = string(object, "model");
            if (direct != null) {
                return direct;
            }
            for (var property : object.entrySet()) {
                String model = findModel(property.getValue());
                if (model != null) {
                    return model;
                }
            }
        }
        return null;
    }

    private static String string(JsonObject object, String key) {
        return object.get(key) instanceof com.google.gson.JsonPrimitive value && value.isString()
                ? value.getAsString() : null;
    }

    private static String asset(String id, String folder, String extension) {
        int split = id.indexOf(':');
        String namespace = split >= 0 ? id.substring(0, split) : "minecraft";
        return "assets/" + namespace + "/" + folder + "/" + id.substring(split + 1) + extension;
    }

    private static final class Loader {
        private final JarFile jar;
        private final Map<String, JsonObject> models = new HashMap<>();
        private final Map<String, int[]> images = new HashMap<>();

        Loader(JarFile jar) {
            this.jar = jar;
        }

        JsonObject json(String name) throws IOException {
            var entry = jar.getJarEntry(name);
            if (entry == null) {
                return new JsonObject();
            }
            try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
            } catch (com.google.gson.JsonParseException e) {
                throw new IOException("Invalid JSON in " + name, e);
            }
        }

        String topTexture(String model) throws IOException {
            var textures = new HashMap<String, String>();
            String face = null;
            for (int depth = 0; model != null && depth < 24; depth++) {
                String name = asset(model, "models", ".json");
                JsonObject definition = models.get(name);
                if (definition == null) {
                    definition = json(name);
                    models.put(name, definition);
                }
                if (definition.get("textures") instanceof JsonObject inherited) {
                    for (var property : inherited.entrySet()) {
                        String value = string(inherited, property.getKey());
                        if (value != null) {
                            textures.putIfAbsent(property.getKey(), value);
                        }
                    }
                }
                if (face == null && definition.get("elements") instanceof com.google.gson.JsonArray elements) {
                    for (var element : elements) {
                        if (element instanceof JsonObject part && part.get("faces") instanceof JsonObject faces
                                && faces.get("up") instanceof JsonObject up) {
                            face = string(up, "texture");
                            if (face != null) {
                                break;
                            }
                        }
                    }
                }
                model = string(definition, "parent");
            }
            if (face != null) {
                String value = resolve(textures, face);
                if (value != null) {
                    return value;
                }
            }
            for (String key : List.of("top", "all", "end", "texture", "side", "cross", "particle")) {
                String value = resolve(textures, "#" + key);
                if (value != null) {
                    return value;
                }
            }
            return null;
        }

        private static String resolve(Map<String, String> textures, String value) {
            for (int depth = 0; value != null && depth < 24; depth++) {
                if (!value.startsWith("#")) {
                    return value;
                }
                value = textures.get(value.substring(1));
            }
            return null;
        }

        Swatch swatch(String texture, int base, int tint) throws IOException {
            if (texture == null || base == 0) {
                return null;
            }
            String name = asset(texture, "textures", ".png");
            if (!images.containsKey(name)) {
                images.put(name, sample(name));
            }
            int[] image = images.get(name);
            if (image == null) {
                return null;
            }
            int[] pixels = new int[image.length];
            int red = 0;
            int green = 0;
            int blue = 0;
            int count = 0;
            for (int i = 0; i < image.length; i++) {
                int color = image[i];
                if ((color >>> 24) < 64) {
                    pixels[i] = base;
                    continue;
                }
                int r = color >>> 16 & 255;
                int g = color >>> 8 & 255;
                int b = color & 255;
                if (tint != 0 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 18) {
                    r = r * (tint >>> 16 & 255) / 255;
                    g = g * (tint >>> 8 & 255) / 255;
                    b = b * (tint & 255) / 255;
                }
                pixels[i] = 0xff000000 | r << 16 | g << 8 | b;
                red += r;
                green += g;
                blue += b;
                count++;
            }
            return count == 0 ? null : new Swatch(0xff000000 | red / count << 16 | green / count << 8 | blue / count, pixels);
        }

        private int[] sample(String name) throws IOException {
            var entry = jar.getJarEntry(name);
            if (entry == null) {
                return null;
            }
            try (var stream = jar.getInputStream(entry)) {
                var image = ImageIO.read(stream);
                if (image == null) {
                    return null;
                }
                int frameHeight = Math.min(image.getHeight(), image.getWidth());
                int[] pixels = new int[SCALE * SCALE];
                for (int y = 0; y < SCALE; y++) {
                    for (int x = 0; x < SCALE; x++) {
                        int left = x * image.getWidth() / SCALE;
                        int top = y * frameHeight / SCALE;
                        int right = Math.max(left + 1, (x + 1) * image.getWidth() / SCALE);
                        int bottom = Math.max(top + 1, (y + 1) * frameHeight / SCALE);
                        long alpha = 0;
                        long red = 0;
                        long green = 0;
                        long blue = 0;
                        for (int py = top; py < bottom; py++) {
                            for (int px = left; px < right; px++) {
                                int rgba = image.getRGB(px, py);
                                int a = rgba >>> 24;
                                alpha += a;
                                red += (rgba >>> 16 & 255) * a;
                                green += (rgba >>> 8 & 255) * a;
                                blue += (rgba & 255) * a;
                            }
                        }
                        if (alpha > 0) {
                            pixels[y * SCALE + x] = (int) (alpha / ((right - left) * (bottom - top))) << 24
                                    | (int) (red / alpha) << 16 | (int) (green / alpha) << 8 | (int) (blue / alpha);
                        }
                    }
                }
                return pixels;
            }
        }
    }
}
