package me.chums122.mcmapeditor;

import net.jpountz.lz4.LZ4BlockInputStream;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.xxhash.XXHashFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

final class RegionFile implements AutoCloseable {
    static final int WIDTH = 32;
    static final int SLOTS = WIDTH * WIDTH;
    private static final int SECTOR_BYTES = 4096;
    private static final int HEADER_BYTES = SECTOR_BYTES * 2;
    private static final int LZ4_CHECKSUM_SEED = 0x9747b28c;

    record Position(int x, int z) {
        String fileName() {
            return "r." + x + "." + z + ".mca";
        }

        Path sidecar(Path directory, int slot) {
            return directory.resolve("c." + (x * WIDTH + slot % WIDTH)
                    + "." + (z * WIDTH + slot / WIDTH) + ".mcc");
        }
    }

    private final RandomAccessFile file;
    private final ByteBuffer header;
    private final Path path;
    private final Position position;

    RegionFile(Path path, Position position) throws IOException {
        this.path = path;
        this.position = position;
        file = new RandomAccessFile(path.toFile(), "r");
        try {
            header = readHeader(file);
        } catch (IOException e) {
            file.close();
            throw e;
        }
    }

    static BitSet readSlots(Path path) throws IOException {
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            ByteBuffer header = readHeader(file);
            BitSet slots = new BitSet(SLOTS);
            for (int slot = 0; slot < SLOTS; slot++) {
                if (header.getInt(slot * Integer.BYTES) != 0) {
                    slots.set(slot);
                }
            }
            return slots;
        }
    }

    private static ByteBuffer readHeader(RandomAccessFile file) throws IOException {
        byte[] bytes = new byte[HEADER_BYTES];
        if (file.length() != 0) {
            file.readFully(bytes);
        }
        return ByteBuffer.wrap(bytes);
    }

    boolean hasChunk(int slot) {
        return header.getInt(slot * Integer.BYTES) != 0;
    }

    DataInputStream openChunk(int slot) throws IOException {
        int location = header.getInt(slot * Integer.BYTES);
        int sectors = location & 0xff;
        long offset = (long) (location >>> 8) * SECTOR_BYTES;
        if (sectors == 0 || offset < HEADER_BYTES || offset + 5 > file.length()) {
            throw new IOException("Invalid chunk location");
        }
        file.seek(offset);
        int length = file.readInt();
        int flags = file.readUnsignedByte();
        boolean external = (flags & 0x80) != 0;
        if (length < 1 || length > sectors * SECTOR_BYTES - 4
                || offset + 4 + length > file.length() || (external && length != 1)) {
            throw new IOException("Invalid chunk length");
        }
        InputStream source;
        if (external) {
            source = new BufferedInputStream(Files.newInputStream(position.sidecar(path.getParent(), slot)));
        } else {
            byte[] bytes = new byte[length - 1];
            file.readFully(bytes);
            source = new ByteArrayInputStream(bytes);
        }
        try {
            InputStream decoded = switch (flags & 0x7f) {
                case 1 -> new GZIPInputStream(source);
                case 2 -> new InflaterInputStream(source);
                case 3 -> source;
                case 4 -> LZ4BlockInputStream.newBuilder()
                        .withDecompressor(LZ4Factory.safeInstance().safeDecompressor())
                        .withChecksum(XXHashFactory.safeInstance().newStreamingHash32(LZ4_CHECKSUM_SEED).asChecksum())
                        .build(source);
                default -> throw new IOException("Unsupported chunk compression " + (flags & 0x7f));
            };
            return new DataInputStream(new BufferedInputStream(decoded, 8192));
        } catch (IOException | RuntimeException e) {
            source.close();
            throw e;
        }
    }

    // Prepare each affected file before replacing any of the files for this region.
    static Path stageDeletion(Path path, BitSet selection) throws IOException {
        if (Files.notExists(path)) {
            return null;
        }
        ByteBuffer header;
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            header = readHeader(file);
        }
        boolean changed = false;
        for (int slot = selection.nextSetBit(0); slot >= 0; slot = selection.nextSetBit(slot + 1)) {
            int offset = slot * Integer.BYTES;
            if (header.getInt(offset) != 0 || header.getInt(SECTOR_BYTES + offset) != 0) {
                header.putInt(offset, 0);
                header.putInt(SECTOR_BYTES + offset, 0);
                changed = true;
            }
        }
        if (!changed) {
            return null;
        }

        Path staged = Files.createTempFile(path.getParent(), ".mcmapeditor-", ".tmp");
        try {
            Files.copy(path, staged, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            try (var channel = FileChannel.open(staged, StandardOpenOption.WRITE)) {
                while (header.hasRemaining()) {
                    channel.write(header);
                }
                channel.force(true);
            }
            return staged;
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    static final class Rewrite implements AutoCloseable {
        private final Path destination;
        private final Path staged;
        private final Position position;
        private final RandomAccessFile output;
        private final ByteBuffer header;
        private final BitSet used = new BitSet();
        private final Map<Path, Path> sidecars = new LinkedHashMap<>();

        Rewrite(Path destination, Position position) throws IOException {
            this.destination = destination;
            this.position = position;
            staged = Files.createTempFile(destination.getParent(), ".mcmapeditor-", ".tmp");
            RandomAccessFile opened = null;
            try {
                if (!Files.notExists(destination)) {
                    Files.copy(destination, staged, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
                opened = new RandomAccessFile(staged.toFile(), "rw");
                output = opened;
                header = readHeader(output);
                used.set(0, 2);
                long allocated = (output.length() + SECTOR_BYTES - 1) / SECTOR_BYTES;
                for (int i = 0; i < SLOTS; i++) {
                    int address = header.getInt(i * Integer.BYTES);
                    if (address != 0) {
                        int start = address >>> 8;
                        int length = address & 0xff;
                        int occupied = used.nextSetBit(start);
                        if (start < 2 || length == 0 || start + length > allocated
                                || (occupied >= 0 && occupied < start + length)) {
                            throw new IOException("Overlapping or invalid chunk sectors in " + destination.getFileName());
                        }
                        used.set(start, start + length);
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (opened != null) {
                    opened.close();
                }
                Files.deleteIfExists(staged);
                throw e;
            }
        }

        void write(int slot, Nbt.Root chunk) throws IOException {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
                Nbt.write(out, chunk);
            }

            int index = slot * Integer.BYTES;
            int old = header.getInt(index);
            if (old != 0) {
                int start = old >>> 8;
                used.clear(start, start + (old & 0xff));
            }
            int required = (bytes.size() + 5 + SECTOR_BYTES - 1) / SECTOR_BYTES;
            boolean external = required >= 256;
            int sectors = external ? 1 : required;
            int start = reserve(sectors);
            output.seek((long) start * SECTOR_BYTES);
            output.writeInt(external ? 1 : bytes.size() + 1);
            output.writeByte(external ? 0x82 : 2);
            Path sidecar = position.sidecar(destination.getParent(), slot);
            if (external) {
                Path temp = Files.createTempFile(destination.getParent(), ".mcmapeditor-sidecar-", ".tmp");
                sidecars.put(sidecar, temp);
                try (var stream = Files.newOutputStream(temp)) {
                    bytes.writeTo(stream);
                }
                try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
            } else {
                output.write(bytes.toByteArray());
                if (Files.exists(sidecar)) {
                    sidecars.put(sidecar, null);
                }
            }
            header.putInt(index, start << 8 | sectors);
            header.putInt(SECTOR_BYTES + index, (int) Instant.now().getEpochSecond());
        }

        private int reserve(int sectors) throws IOException {
            int start = 2;
            while (true) {
                start = used.nextClearBit(start);
                if (start > 0xffffff) {
                    throw new IOException("Region exceeds the Anvil address space");
                }
                int next = used.nextSetBit(start);
                if (next == -1 || next - start >= sectors) {
                    used.set(start, start + sectors);
                    return start;
                }
                start = next;
            }
        }

        void commit(EditBackup backup) throws IOException {
            backup.include(destination);
            for (Path sidecar : sidecars.keySet()) backup.include(sidecar);
            commit();
        }

        void commit() throws IOException {
            output.seek(0);
            output.write(header.array());
            long padded = Math.max(HEADER_BYTES, (long) used.length() * SECTOR_BYTES);
            if (padded > output.length()) {
                output.setLength(padded);
            }
            output.getChannel().force(true);
            output.close();
            for (var entry : sidecars.entrySet()) {
                if (entry.getValue() != null) {
                    replace(entry.getValue(), entry.getKey());
                }
            }
            replace(staged, destination);
            for (var entry : sidecars.entrySet()) {
                if (entry.getValue() == null) {
                    Files.deleteIfExists(entry.getKey());
                }
            }
        }

        @Override
        public void close() throws IOException {
            try {
                output.close();
            } finally {
                Files.deleteIfExists(staged);
                for (Path path : sidecars.values()) {
                    if (path != null) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
    }

    static void replace(Path staged, Path destination) throws IOException {
        Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
