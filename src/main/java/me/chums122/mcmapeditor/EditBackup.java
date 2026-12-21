package me.chums122.mcmapeditor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;

final class EditBackup implements AutoCloseable {
    private final Path directory;
    private final Map<Path, Path> originals = new LinkedHashMap<>();

    private EditBackup(Path directory) {
        this.directory = directory;
    }

    record Applied(EditBackup backup, long count) {}

    static Applied apply(Path world, Collection<Path> paths, Callable<Long> operation) throws Exception {
        EditBackup backup = capture(world, paths);
        try {
            return new Applied(backup, operation.call());
        } catch (Exception error) {
            try {
                backup.restore();
                backup.discard();
            } catch (IOException restore) {
                restore.addSuppressed(error);
                throw restore;
            }
            throw error;
        }
    }

    static EditBackup capture(Path world, Collection<Path> files) throws IOException {
        world = world.toRealPath();
        var backup = new EditBackup(Files.createTempDirectory(world, ".mcmapeditor-undo-"));
        try {
            for (Path path : files) {
                Path original = path.toAbsolutePath().normalize();
                // A linked directory can escape the save even when the lexical path is inside it.
                Path parent = original.getParent();
                while (parent != null && Files.notExists(parent, LinkOption.NOFOLLOW_LINKS)) {
                    parent = parent.getParent();
                }
                if (parent != null) {
                    original = parent.toRealPath().resolve(parent.relativize(original));
                }
                if (!original.startsWith(world)) {
                    throw new IOException("Edit path is outside the world: " + path);
                }
                if (Files.notExists(original, LinkOption.NOFOLLOW_LINKS)) {
                    backup.originals.put(original, null);
                    continue;
                }
                if (!Files.isRegularFile(original, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Cannot edit non-regular file " + original);
                }
                Path copy = backup.directory.resolve(world.relativize(original));
                Files.createDirectories(copy.getParent());
                snapshot(original, copy);
                backup.originals.put(original, copy);
            }
            return backup;
        } catch (IOException | RuntimeException error) {
            try {
                backup.close();
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private static void snapshot(Path original, Path copy) throws IOException {
        // All editor writes replace files atomically, so a hard link safely retains the original.
        try {
            Files.createLink(copy, original);
        } catch (IOException | UnsupportedOperationException e) {
            Files.copy(original, copy, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private static void restoreFile(Path original, Path copy) throws IOException {
        if (copy == null) {
            Files.deleteIfExists(original);
            return;
        }
        if (Files.exists(original) && Files.isSameFile(original, copy)) {
            return;
        }
        Path staged = Files.createTempFile(original.getParent(), ".mcmapeditor-restore-", ".tmp");
        try {
            Files.copy(copy, staged, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.move(staged, original, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    Collection<Path> files() {
        return originals.keySet();
    }

    void restore() throws IOException {
        IOException errors = null;
        for (var entry : originals.entrySet()) {
            try {
                restoreFile(entry.getKey(), entry.getValue());
            } catch (IOException error) {
                if (errors == null) {
                    errors = new IOException("Restore failed. The original files are available in " + directory, error);
                } else {
                    errors.addSuppressed(error);
                }
            }
        }
        if (errors != null) {
            throw errors;
        }
    }

    void discard() {
        try {
            close();
        } catch (IOException e) {
            System.err.println("Could not remove edit backup " + directory + ": " + e);
        }
    }

    @Override
    public void close() throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
