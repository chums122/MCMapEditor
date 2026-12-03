package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;

final class World implements AutoCloseable {
    static final List<String> CHUNK_STORES = List.of("poi", "entities", "region");
    private static final Pattern REGION_NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final int MIN_REGION = Integer.MIN_VALUE / RegionFile.SLOTS / 2;
    private static final int MAX_REGION = Integer.MAX_VALUE / RegionFile.SLOTS / 2;

    record Dimension(String id, Path path) {
        Path terrain(Position position) {
            return path.resolve("region").resolve(position.fileName());
        }

        @Override
        public String toString() {
            return switch (id) {
                case "minecraft:overworld" -> "Overworld";
                case "minecraft:the_nether" -> "Nether";
                case "minecraft:the_end" -> "The End";
                default -> id;
            };
        }
    }

    record Region(BitSet slots, BufferedImage preview) {
        Region(BitSet slots) {
            this(slots, previewImage(slots));
        }

        private static BufferedImage previewImage(BitSet slots) {
            var image = new BufferedImage(RegionFile.WIDTH, RegionFile.WIDTH, BufferedImage.TYPE_INT_ARGB);
            for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                image.setRGB(slot % RegionFile.WIDTH, slot / RegionFile.WIDTH, 0xff34444c);
            }
            return image;
        }
    }

    record Index(Map<Position, Region> regions, List<String> errors) {}
    record Edit(int deleted, Map<Position, BitSet> failed, List<String> errors) {}
    private record Scan(Position position, Region region, String error) {}
    private record Change(Position position, BitSet slots, String error) {}

    final Path root;
    final List<Dimension> dimensions;
    private final FileChannel lockChannel;

    private World(Path root, List<Dimension> dimensions, FileChannel lockChannel) {
        this.root = root;
        this.dimensions = dimensions;
        this.lockChannel = lockChannel;
    }

    static World open(Path root) throws IOException {
        Path resolved = root.toRealPath();
        if (!Files.isRegularFile(resolved.resolve("level.dat"))) {
            throw new IOException("Choose a Java Edition world folder containing level.dat.");
        }
        List<Dimension> dimensions = dimensions(resolved);
        if (dimensions.isEmpty()) {
            throw new IOException("No Java Edition region folders were found.");
        }
        var channel = FileChannel.open(resolved.resolve("session.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null) {
                throw new IOException("This world is open in Minecraft or another editor.");
            }
            return new World(resolved, dimensions, channel);
        } catch (OverlappingFileLockException e) {
            channel.close();
            throw new IOException("This world is already open in the editor.", e);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    private static List<Dimension> dimensions(Path root) throws IOException {
        Map<String, Dimension> discovered = new TreeMap<>();
        Path namespaced = root.resolve("dimensions");
        if (Files.isDirectory(namespaced)) {
            try (var paths = Files.walk(namespaced)) {
                paths.filter(path -> path.getFileName().toString().equals("region"))
                        .filter(Files::isDirectory)
                        .map(Path::getParent)
                        .forEach(path -> {
                            Path relative = namespaced.relativize(path);
                            if (relative.getNameCount() >= 2) {
                                String id = relative.getName(0) + ":"
                                        + relative.subpath(1, relative.getNameCount()).toString().replace('\\', '/');
                                discovered.put(id, new Dimension(id, path));
                            }
                        });
            }
        }
        Map<String, Dimension> ordered = new LinkedHashMap<>();
        addDefault(ordered, discovered, "minecraft:overworld", root);
        addDefault(ordered, discovered, "minecraft:the_nether", root.resolve("DIM-1"));
        addDefault(ordered, discovered, "minecraft:the_end", root.resolve("DIM1"));
        ordered.putAll(discovered);
        return List.copyOf(ordered.values());
    }

    private static void addDefault(Map<String, Dimension> ordered, Map<String, Dimension> discovered,
                                   String id, Path legacy) {
        Dimension modern = discovered.remove(id);
        if (modern != null) {
            ordered.put(id, modern);
        } else if (Files.isDirectory(legacy.resolve("region"))) {
            ordered.put(id, new Dimension(id, legacy));
        }
    }

    static Index index(Dimension dimension, ExecutorService pool) throws IOException, InterruptedException {
        List<Callable<Scan>> jobs = new ArrayList<>();
        try (var paths = Files.newDirectoryStream(dimension.path.resolve("region"), "*.mca")) {
            for (Path path : paths) {
                var match = REGION_NAME.matcher(path.getFileName().toString());
                if (!match.matches() || !Files.isRegularFile(path)) {
                    continue;
                }
                try {
                    int x = Integer.parseInt(match.group(1));
                    int z = Integer.parseInt(match.group(2));
                    Position position = new Position(x, z);
                    if (x >= MIN_REGION && x <= MAX_REGION && z >= MIN_REGION && z <= MAX_REGION
                            && path.getFileName().toString().equals(position.fileName())) {
                        jobs.add(() -> scan(path, position));
                    }
                } catch (NumberFormatException ignored) {
                    // Non-world filenames can contain coordinates outside the integer range.
                }
            }
        }
        Map<Position, Region> regions = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (Scan scan : run(pool, jobs)) {
            if (scan.error != null) {
                errors.add(scan.error);
            } else if (!scan.region.slots.isEmpty()) {
                regions.put(scan.position, scan.region);
            }
        }
        return new Index(Map.copyOf(regions), List.copyOf(errors));
    }

    private static Scan scan(Path path, Position position) {
        try {
            return new Scan(position, new Region(RegionFile.readSlots(path)), null);
        } catch (IOException e) {
            return new Scan(position, null, path.getFileName() + ": " + e);
        }
    }

    static Edit delete(Dimension dimension, Map<Position, BitSet> selection, ExecutorService pool)
            throws IOException, InterruptedException {
        return delete(dimension, selection, pool, CHUNK_STORES);
    }

    static Edit delete(Dimension dimension, Map<Position, BitSet> selection, ExecutorService pool, List<String> stores)
            throws IOException, InterruptedException {
        List<Callable<Change>> jobs = new ArrayList<>();
        selection.forEach((position, slots) -> jobs.add(() -> deleteRegion(dimension, position, slots, stores)));
        int deleted = 0;
        Map<Position, BitSet> failed = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (Change change : run(pool, jobs)) {
            if (change.error == null) {
                deleted += change.slots.cardinality();
            } else {
                failed.put(change.position, change.slots);
                errors.add(change.position.fileName() + ": " + change.error);
            }
        }
        return new Edit(deleted, Map.copyOf(failed), List.copyOf(errors));
    }

    private static Change deleteRegion(Dimension dimension, Position position, BitSet slots, List<String> stores) {
        Map<Path, Path> staged = new LinkedHashMap<>();
        IOException failure = null;
        try {
            // Terrain comes last. A failed side-store update leaves the chunk selectable for retry.
            for (String store : stores) {
                Path directory = dimension.path.resolve(store);
                Path path = directory.resolve(position.fileName());
                Path replacement = RegionFile.stageDeletion(path, slots);
                staged.put(path, replacement);
            }
            for (var entry : staged.entrySet()) {
                if (entry.getValue() != null) {
                    Files.move(entry.getValue(), entry.getKey(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    Files.deleteIfExists(position.sidecar(entry.getKey().getParent(), slot));
                }
            }
        } catch (IOException e) {
            failure = e;
        } finally {
            for (Path replacement : staged.values()) {
                if (replacement != null) {
                    try {
                        Files.deleteIfExists(replacement);
                    } catch (IOException e) {
                        if (failure == null) {
                            failure = e;
                        } else {
                            failure.addSuppressed(e);
                        }
                    }
                }
            }
        }
        return new Change(position, slots, failure == null ? null : failure.toString());
    }

    static Collection<Path> paths(Dimension dimension, Map<Position, BitSet> selection, List<String> stores,
                                  boolean newSidecars) {
        var paths = new LinkedHashSet<Path>();
        selection.forEach((position, slots) -> {
            for (String store : stores) {
                Path directory = dimension.path.resolve(store);
                paths.add(directory.resolve(position.fileName()));
                for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                    Path sidecar = position.sidecar(directory, slot);
                    if (newSidecars || Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)) {
                        paths.add(sidecar);
                    }
                }
            }
        });
        return paths;
    }

    static <T> List<T> run(ExecutorService pool, List<Callable<T>> jobs)
            throws IOException, InterruptedException {
        var futures = jobs.stream().map(pool::submit).toList();
        var results = new ArrayList<T>(jobs.size());
        IOException failure = null;
        InterruptedException interruption = null;
        for (var future : futures) {
            boolean waiting = true;
            while (waiting) {
                try {
                    results.add(future.get());
                    waiting = false;
                } catch (InterruptedException e) {
                    // Finish waiting for every writer before a caller can restore the edit's backup.
                    interruption = e;
                } catch (ExecutionException e) {
                    waiting = false;
                    IOException error = e.getCause() instanceof IOException io ? io
                            : new IOException("A world worker failed", e.getCause());
                    if (failure == null) {
                        failure = error;
                    } else if (failure != error) {
                        failure.addSuppressed(error);
                    }
                }
            }
        }
        if (interruption != null) {
            if (failure != null) {
                interruption.addSuppressed(failure);
            }
            throw interruption;
        }
        if (failure != null) {
            throw failure;
        }
        return results;
    }

    @Override
    public void close() throws IOException {
        lockChannel.close();
    }
}
