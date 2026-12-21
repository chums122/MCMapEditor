package me.chums122.mcmapeditor;

import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Map;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

final class MinecraftGenerator {
    record Installation(String name, int version, Path jar, Path manifest) {
        @Override public String toString() { return name; }
    }

    static List<Installation> installed(int saveVersion) throws IOException {
        Path versions = MinecraftTextures.minecraftDirectory().resolve("versions");
        if (!Files.isDirectory(versions)) {
            return List.of();
        }
        var result = new ArrayList<Installation>();
        try (var entries = Files.list(versions)) {
            for (Path folder : entries.toList()) {
                String name = folder.getFileName().toString();
                if (!name.matches("26[.][1-3]([.][0-9]+)?")) {
                    continue;
                }
                Path jar = folder.resolve(name + ".jar");
                Path manifest = folder.resolve(name + ".json");
                if (!Files.isRegularFile(jar) || !Files.isRegularFile(manifest)) {
                    continue;
                }
                try (var client = new JarFile(jar.toFile(), false)) {
                    var metadata = client.getJarEntry("version.json");
                    if (metadata == null || client.getJarEntry("net/minecraft/gametest/framework/GameTestServer.class") == null) {
                        continue;
                    }
                    try (var input = new InputStreamReader(client.getInputStream(metadata), StandardCharsets.UTF_8)) {
                        var json = JsonParser.parseReader(input).getAsJsonObject();
                        int version = json.get("world_version").getAsInt();
                        if (version <= saveVersion && name.equals(json.get("id").getAsString())) {
                            result.add(new Installation(name, version, jar, manifest));
                        }
                    }
                } catch (IOException | RuntimeException ignored) {
                    // A partially installed release should not hide the other choices.
                }
            }
        }
        result.sort(Comparator.comparingInt(Installation::version).reversed());
        return result;
    }

    private static String classpath(Installation install) throws IOException {
        var paths = new ArrayList<String>();
        paths.add(install.jar.toString());
        Path libraries = MinecraftTextures.minecraftDirectory().resolve("libraries");
        var manifest = JsonParser.parseString(Files.readString(install.manifest)).getAsJsonObject();
        for (var item : manifest.getAsJsonArray("libraries")) {
            var artifact = item.getAsJsonObject().getAsJsonObject("downloads").getAsJsonObject("artifact");
            if (artifact != null) {
                Path file = libraries.resolve(artifact.get("path").getAsString()).normalize();
                if (file.startsWith(libraries) && Files.isRegularFile(file)) {
                    paths.add(file.toString());
                }
            }
        }
        return String.join(File.pathSeparator, paths);
    }

    private static Path javaLauncher() throws IOException {
        String executable = File.separatorChar == '\\' ? "java.exe" : "java";
        if (Runtime.version().feature() >= 25 && ModuleLayer.boot().findModule("jdk.compiler").isPresent()) {
            return Path.of(System.getProperty("java.home"), "bin", executable);
        }
        var runtime = MinecraftTextures.minecraftDirectory().resolve("runtime/java-runtime-epsilon");
        if (Files.isDirectory(runtime)) {
            try (var files = Files.find(runtime, 9, (path, attrs) -> path.endsWith(Path.of("bin", executable)) && Files.isExecutable(path))) {
                var launcher = files.findFirst();
                if (launcher.isPresent()) return launcher.get();
            }
        }
        throw new IOException("Run the editor with JDK 25 or install Minecraft's Java 25 runtime.");
    }

    static EditBackup.Applied generate(Path world, World.Dimension dimension, ChunkGeneration.Selection selection, Installation install,
                                       int saveVersion, WorldGeneration.NoisePreset preset, long seed,
                                       boolean structures, ExecutorService pool, ChunkGeneration.Progress progress) throws Exception {
        if (!dimension.id().equals("minecraft:overworld") || install.version > saveVersion) {
            throw new IOException("Select an Overworld and a Minecraft version no newer than the save.");
        }
        var launcher = javaLauncher();
        var libraries = classpath(install);
        return ChunkGeneration.run(world, dimension, selection, progress, 4, (missing, backup) ->
                generateBatch(dimension, missing, install, preset, seed, structures, pool, progress, backup, launcher, libraries));
    }

    private static long generateBatch(World.Dimension dimension, Map<RegionFile.Position, BitSet> missing,
                                      Installation install, WorldGeneration.NoisePreset preset, long seed,
                                      boolean structures, ExecutorService pool, ChunkGeneration.Progress progress,
                                      EditBackup backup, Path launcher, String libraries) throws Exception {
        progress.stage = "Starting Minecraft " + install + "…";
        var coords = new ArrayList<String>();
        missing.forEach((position, slots) -> slots.stream().forEach(slot ->
                coords.add(ChunkGeneration.chunk(position, slot).coordinates())));
        Path scratch = Files.createTempDirectory("mcmapeditor-terrain-");
        try {
            Files.write(scratch.resolve("chunks.txt"), coords);
            try (var source = MinecraftGenerator.class.getResourceAsStream("/TerrainWorker.java")) {
                if (source == null) throw new IOException("Missing Minecraft generation helper.");
                Files.copy(source, scratch.resolve("TerrainWorker.java"));
            }
            Path log = scratch.resolve("worker.log");
            Process process = new ProcessBuilder(launcher.toString(), "-Xmx2G", "-XX:ActiveProcessorCount=4",
                    "-Djava.awt.headless=true", "-cp", libraries, "TerrainWorker.java",
                    preset.name(), Long.toString(seed), Boolean.toString(structures))
                    .directory(scratch.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                // A large selection can run for hours. Time out only if the worker stops making progress.
                long lastUpdate = System.nanoTime();
                int exported = 0;
                Path counter = scratch.resolve("progress.txt");
                while (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                    progress.check();
                    if (Files.exists(counter)) {
                        String value = Files.readString(counter).strip();
                        if (!value.isEmpty() && Integer.parseInt(value) > exported) {
                            exported = Integer.parseInt(value);
                            lastUpdate = System.nanoTime();
                            progress.stage = "Minecraft " + install + " · batch " + exported + " / " + coords.size();
                        }
                    }
                    if (System.nanoTime() - lastUpdate > TimeUnit.MINUTES.toNanos(15)) {
                        throw new IOException("Minecraft made no progress for 15 minutes.");
                    }
                }
                if (process.exitValue() != 0) {
                    var lines = Files.readAllLines(log);
                    throw new IOException("Minecraft " + install + " could not generate terrain.\n"
                            + String.join("\n", lines.subList(Math.max(0, lines.size() - 12), lines.size())));
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            return ChunkGeneration.write(dimension, missing, pool, backup, progress, chunk ->
                    readGenerated(scratch.resolve(chunk.coordinates() + ".nbt"), chunk, install.version));
        } finally {
            try (var paths = Files.walk(scratch)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException | java.io.UncheckedIOException cleanup) {
                // A cleanup error must not discard the undo handle for a successful import.
                System.err.println("Could not remove terrain workspace " + scratch + ": " + cleanup);
            }
        }
    }

    static Nbt.Root readGenerated(Path file, ChunkGeneration.Chunk chunk, int version) throws IOException {
        var root = Nbt.readGzip(file);
        var data = root.data();
        var sections = data.list("sections");
        if (data.integer("DataVersion", -1) != version || data.integer("xPos", Integer.MIN_VALUE) != chunk.x()
                || data.integer("zPos", Integer.MIN_VALUE) != chunk.z() || !"minecraft:full".equals(data.get("Status"))
                || sections == null || sections.type() != 10 || sections.values().isEmpty()) {
            throw new IOException("Invalid Minecraft output for chunk " + chunk.coordinates());
        }
        // Light in the scratch world was computed against different neighboring chunks.
        for (Object value : sections.values()) {
            var section = (Nbt.Compound) value;
            section.remove("BlockLight");
            section.remove("SkyLight");
        }
        data.put("isLightOn", (byte) 0);
        return root;
    }
}
