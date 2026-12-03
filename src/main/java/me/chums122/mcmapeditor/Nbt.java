package me.chums122.mcmapeditor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class Nbt {
    static final class Compound extends LinkedHashMap<String, Object> {
        Compound compound(String key) {
            return get(key) instanceof Compound value ? value : null;
        }

        TagList list(String key) {
            return get(key) instanceof TagList value ? value : null;
        }

        String string(String key, String backup) {
            return get(key) instanceof String value ? value : backup;
        }

        int integer(String key, int backup) {
            return get(key) instanceof Number value ? value.intValue() : backup;
        }
    }

    record TagList(int type, List<Object> values) {}
    record Root(String name, Compound data) {}

    static Root readGzip(Path path) throws IOException {
        try (var in = new GZIPInputStream(Files.newInputStream(path))) {
            return read(in);
        }
    }

    static void writeGzip(Path path, Root root) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(path))))) {
            write(out, root);
        }
    }

    static void writeGzipAtomically(Path path, Root root) throws IOException {
        Path staged = Files.createTempFile(path.toAbsolutePath().getParent(), ".mcmapeditor-metadata-", ".tmp");
        try {
            writeGzip(staged, root);
            try (var channel = FileChannel.open(staged, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            RegionFile.replace(staged, path);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    static Root read(InputStream in) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(in));
        if (input.readUnsignedByte() != 10) {
            throw new IOException("Expected a compound NBT root");
        }
        return new Root(input.readUTF(), (Compound) readValue(input, 10, 0, new Budget()));
    }

    static void write(DataOutputStream out, Root root) throws IOException {
        out.writeByte(10);
        out.writeUTF(root.name);
        writeValue(out, root.data);
    }

    private static final class Budget {
        private long remaining = 64L * 1024 * 1024;

        void spend(long bytes) throws IOException {
            remaining -= bytes;
            if (remaining < 0) {
                throw new IOException("NBT exceeds the decoded size limit");
            }
        }

        int count(DataInputStream in, int bytesPerElement) throws IOException {
            int count = in.readInt();
            if (count < 0) {
                throw new IOException("Negative NBT collection length");
            }
            spend((long) count * bytesPerElement);
            return count;
        }

        String text(DataInputStream in) throws IOException {
            String text = in.readUTF();
            spend(16L + text.length() * 2L);
            return text;
        }
    }

    private static Object readValue(DataInputStream in, int type, int depth, Budget budget) throws IOException {
        if (depth > 128) {
            throw new IOException("NBT nesting exceeds 128 levels");
        }
        budget.spend(16);
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> {
                byte[] value = new byte[budget.count(in, 1)];
                in.readFully(value);
                yield value;
            }
            case 8 -> budget.text(in);
            case 9 -> {
                int element = in.readUnsignedByte();
                int count = budget.count(in, 12);
                if (element > 12 || (element == 0 && count > 0)) {
                    throw new IOException("Invalid NBT list element type " + element);
                }
                List<Object> list = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    list.add(readValue(in, element, depth + 1, budget));
                }
                yield new TagList(element, list);
            }
            case 10 -> {
                Compound compound = new Compound();
                for (int child; (child = in.readUnsignedByte()) != 0;) {
                    budget.spend(24);
                    compound.put(budget.text(in), readValue(in, child, depth + 1, budget));
                }
                yield compound;
            }
            case 11 -> {
                int[] array = new int[budget.count(in, 4)];
                for (int i = 0; i < array.length; i++) {
                    array[i] = in.readInt();
                }
                yield array;
            }
            case 12 -> {
                long[] array = new long[budget.count(in, 8)];
                for (int i = 0; i < array.length; i++) {
                    array[i] = in.readLong();
                }
                yield array;
            }
            default -> throw new IOException("Unknown NBT type " + type);
        };
    }

    private static int type(Object value) throws IOException {
        return switch (value) {
            case Byte ignored -> 1;
            case Short ignored -> 2;
            case Integer ignored -> 3;
            case Long ignored -> 4;
            case Float ignored -> 5;
            case Double ignored -> 6;
            case byte[] ignored -> 7;
            case String ignored -> 8;
            case TagList ignored -> 9;
            case Compound ignored -> 10;
            case int[] ignored -> 11;
            case long[] ignored -> 12;
            case null, default -> throw new IOException("Unsupported NBT value " + value);
        };
    }

    private static void writeValue(DataOutputStream out, Object value) throws IOException {
        switch (value) {
            case Byte scalar -> out.writeByte(scalar);
            case Short scalar -> out.writeShort(scalar);
            case Integer scalar -> out.writeInt(scalar);
            case Long scalar -> out.writeLong(scalar);
            case Float scalar -> out.writeFloat(scalar);
            case Double scalar -> out.writeDouble(scalar);
            case byte[] array -> {
                out.writeInt(array.length);
                out.write(array);
            }
            case String scalar -> out.writeUTF(scalar);
            case TagList list -> {
                out.writeByte(list.type);
                out.writeInt(list.values.size());
                for (Object element : list.values) {
                    if (type(element) != list.type) {
                        throw new IOException("Mismatched NBT list element type");
                    }
                    writeValue(out, element);
                }
            }
            case Compound tags -> {
                for (var entry : tags.entrySet()) {
                    out.writeByte(type(entry.getValue()));
                    out.writeUTF(entry.getKey());
                    writeValue(out, entry.getValue());
                }
                out.writeByte(0);
            }
            case int[] array -> {
                out.writeInt(array.length);
                for (int number : array) {
                    out.writeInt(number);
                }
            }
            case long[] array -> {
                out.writeInt(array.length);
                for (long number : array) {
                    out.writeLong(number);
                }
            }
            case null, default -> throw new IOException("Unsupported NBT value " + value);
        }
    }

    static Compound compound(Map<String, ?> source) {
        Compound copy = new Compound();
        copy.putAll(source);
        return copy;
    }

    static TagList compounds(List<? extends Compound> values) {
        return new TagList(10, new ArrayList<>(values));
    }
}
