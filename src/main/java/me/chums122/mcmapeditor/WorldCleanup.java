package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;
import me.chums122.mcmapeditor.WorldLocations.Location;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.regex.Pattern;

final class WorldCleanup {
    enum Kind { JUNK, EMPTY, PLAYER, SCOREBOARD, DISTANT, FORCED }
    record FileInfo(Path path, long size, FileTime modified, Object key) {}
    record Item(Kind kind, String label, List<FileInfo> files, Location location) {
        long bytes() { return files.stream().mapToLong(FileInfo::size).sum(); }
    }
    record Scan(List<Item> items, List<String> warnings) {}

    private static final Pattern PLAYER = Pattern.compile("([a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12})");
    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d{1,5})\\.(-?\\d{1,5})\\.mca");
    private static final String OVERWORLD = "minecraft:overworld";

    private final Path root;
    private final List<Item> items = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private WorldCleanup(Path root) { this.root = root; }

    static Scan scan(Path root, List<World.Dimension> dimensions) throws IOException {
        var cleanup = new WorldCleanup(root);
        cleanup.metadata();
        for (var dimension : dimensions) cleanup.regions(dimension);
        return new Scan(List.copyOf(cleanup.items), List.copyOf(cleanup.warnings));
    }

    static EditBackup.Applied apply(World world, List<Item> selected) throws Exception {
        var current = new HashSet<>(scan(world.root, world.dimensions).items());
        var paths = new LinkedHashSet<Path>();
        for (var item : selected) {
            if (item.kind == Kind.FORCED || !current.remove(item))
                throw new IOException("Cleanup selection changed or is protected. Scan the world again.");
            for (var file : item.files) paths.add(file.path);
        }
        if (paths.isEmpty()) throw new IOException("No files selected.");
        return EditBackup.apply(world.root, paths, () -> {
            for (var path : paths) Files.delete(path);
            return (long) paths.size();
        });
    }

    private FileInfo info(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || !path.startsWith(root) || !path.toRealPath().equals(path))
            throw new IOException("Unsafe cleanup path: " + path);
        return new FileInfo(path, attrs.size(), attrs.lastModifiedTime(), attrs.fileKey());
    }

    private void add(Kind kind, String label, List<FileInfo> files, Location location) {
        if (!files.isEmpty()) items.add(new Item(kind, label,
                files.stream().sorted(Comparator.comparing(FileInfo::path)).toList(), location));
    }

    private void metadata() throws IOException {
        var junk = new ArrayList<FileInfo>();
        var players = new TreeMap<String, List<FileInfo>>();
        var boards = new ArrayList<FileInfo>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return dir.getFileName().toString().startsWith(".mcmapeditor-")
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
                String name = path.getFileName().toString();
                String dir = root.relativize(path.getParent()).toString().replace('\\', '/');
                if (name.equals(".DS_Store") || (dir.isEmpty() && attrs.size() == 0 && name.matches("level[0-9]+\\.dat")))
                    junk.add(info(path));
                if (name.equals("scoreboard.dat") && (dir.equals("data") || dir.equals("data/minecraft")))
                    boards.add(info(path));
                boolean player = switch (dir) {
                    case "players/data", "playerdata" -> name.endsWith(".dat") || name.endsWith(".dat_old");
                    case "players/stats", "players/advancements", "stats", "advancements" -> name.endsWith(".json");
                    default -> false;
                };
                if (player) {
                    String id = name.substring(0, name.indexOf('.'));
                    if (PLAYER.matcher(id).matches()) players.computeIfAbsent(id, k -> new ArrayList<>()).add(info(path));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        add(Kind.JUNK, "Finder metadata and empty level temp files", junk, null);
        add(Kind.SCOREBOARD, "Scoreboard • teams, objectives and scores", boards, null);
        players.forEach((id, files) -> {
            var newest = files.stream().map(FileInfo::modified).max(FileTime::compareTo).orElseThrow();
            add(Kind.PLAYER, "Player " + id + " • modified " + newest.toString().substring(0, 10), files, null);
        });
    }

    private void regions(World.Dimension dim) throws IOException {
        var terrain = new LinkedHashMap<Position, BitSet>();
        var files = new HashMap<Position, List<FileInfo>>();
        var empty = new ArrayList<FileInfo>();
        boolean safe = true;
        for (String store : World.CHUNK_STORES) {
            Path dir = dim.path().resolve(store);
            if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!dir.startsWith(root) || !dir.toRealPath().equals(dir)) {
                warnings.add("Skipped linked directory " + dir);
                safe = false;
                continue;
            }
            try (var stream = Files.list(dir)) {
                for (Path path : stream.sorted().toList()) {
                    String name = path.getFileName().toString();
                    var match = REGION.matcher(name);
                    if (!match.matches()) {
                        if (name.endsWith(".mcc") || name.endsWith(".mca")) safe = false;
                        continue;
                    }
                    var pos = new Position(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)));
                    if (!name.equals(pos.fileName())) { safe = false; continue; }
                    try {
                        var file = info(path);
                        var slots = RegionFile.readSlots(path);
                        if (slots.isEmpty()) empty.add(file);
                        else {
                            files.computeIfAbsent(pos, k -> new ArrayList<>()).add(file);
                            if (store.equals("region")) terrain.put(pos, slots);
                        }
                    } catch (IOException e) {
                        warnings.add("Skipped unreadable region " + root.relativize(path));
                        safe = false;
                    }
                }
            }
        }
        add(Kind.EMPTY, dim + " • empty terrain, entity and POI files", empty, null);
        if (!dim.id().equals(OVERWORLD)) return;
        var protectedRegions = new HashSet<Position>();
        try {
            tickets(dim, protectedRegions);
            Location spawn = WorldLocations.spawn(root);
            if (safe && spawn.dimension().equals(OVERWORLD)) distant(terrain, files, protectedRegions, spawn);
            else warnings.add("Distant scan disabled • check spawn, region files or external chunk storage.");
        } catch (IOException e) {
            warnings.add("Distant scan disabled • " + e.getMessage());
        }
    }

    private void tickets(World.Dimension dim, Set<Position> protectedRegions) throws IOException {
        for (var path : new LinkedHashSet<>(List.of(dim.path().resolve("data/minecraft/chunk_tickets.dat"),
                dim.path().resolve("data/chunks.dat"), root.resolve("data/chunks.dat"),
                root.resolve("data/minecraft/chunk_tickets.dat")))) {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) continue;
            info(path);
            var data = Nbt.readGzip(path).data().compound("data");
            if (data != null && data.list("tickets") != null) {
                for (Object entry : data.list("tickets").values()) {
                    if (!(entry instanceof Nbt.Compound ticket) || !(ticket.get("chunk_pos") instanceof int[] pos)
                            || pos.length != 2) throw new IOException("Unknown ticket format in " + path);
                    protect(pos[0], pos[1], ticket.string("type", "").equals("minecraft:forced"), protectedRegions);
                }
            } else if (data != null && data.get("Forced") instanceof long[] positions) {
                for (long pos : positions) protect((int) pos, (int) (pos >> 32), true, protectedRegions);
            } else throw new IOException("Unknown ticket format in " + path);
        }
    }

    private void protect(int x, int z, boolean forced, Set<Position> protectedRegions) {
        protectedRegions.add(new Position(x >> 5, z >> 5));
        if (forced) items.add(new Item(Kind.FORCED, "Forced chunk " + x + ", " + z + " • protected",
                List.of(), new Location(OVERWORLD, x * 16 + 8, 64, z * 16 + 8)));
    }

    // Group whole regions, including diagonal neighbors. Never trim part of a connected group.
    private void distant(Map<Position, BitSet> terrain, Map<Position, List<FileInfo>> files,
                         Set<Position> protectedRegions, Location spawn) {
        var remaining = new LinkedHashSet<>(terrain.keySet());
        while (!remaining.isEmpty()) {
            var first = remaining.iterator().next();
            remaining.remove(first);
            var queue = new ArrayDeque<Position>();
            queue.add(first);
            var group = new ArrayList<FileInfo>();
            int chunks = 0;
            boolean keep = false;
            while (!queue.isEmpty()) {
                var pos = queue.remove();
                int x = pos.x() * 512, z = pos.z() * 512;
                double dx = Math.max(0, Math.max(x - (double) spawn.x(), (double) spawn.x() - x - 511));
                double dz = Math.max(0, Math.max(z - (double) spawn.z(), (double) spawn.z() - z - 511));
                if (Math.hypot(dx, dz) < 32768 || protectedRegions.contains(pos)) keep = true;
                group.addAll(files.get(pos));
                chunks += terrain.get(pos).cardinality();
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                    var neighbor = new Position(pos.x() + i, pos.z() + j);
                    if (remaining.remove(neighbor)) queue.add(neighbor);
                }
            }
            if (keep) continue;
            int slot = terrain.get(first).nextSetBit(0);
            int x = first.x() * 512 + slot % 32 * 16 + 8, z = first.z() * 512 + slot / 32 * 16 + 8;
            add(Kind.DISTANT, "Distant terrain • " + chunks + " chunks near X " + x + ", Z " + z,
                    group, new Location(OVERWORLD, x, 64, z));
        }
    }
}
