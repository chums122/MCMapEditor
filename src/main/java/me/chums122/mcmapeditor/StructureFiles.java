package me.chums122.mcmapeditor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class StructureFiles {
    static BlockTools.Clipboard read(Path path) throws IOException {
        Nbt.Compound root = Nbt.readGzip(path).data();
        try {
            Nbt.Compound schematic = root.compound("Schematic");
            return schematic != null ? readSchematic(schematic) : readStructure(root);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid structure data: " + e.getMessage(), e);
        }
    }

    static void write(Path path, BlockTools.Clipboard clipboard) throws IOException {
        boolean vanilla = path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".nbt");
        Nbt.Compound root = vanilla ? writeStructure(clipboard) : writeSchematic(clipboard);
        Path temporary = Files.createTempFile(path.toAbsolutePath().getParent(), ".mcmapeditor-export-", ".tmp");
        try {
            Nbt.writeGzip(temporary, new Nbt.Root("", root));
            RegionFile.replace(temporary, path);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static BlockTools.Clipboard readSchematic(Nbt.Compound root) throws IOException {
        if (root.integer("Version", 0) != 3) {
            throw new IOException("Expected a Sponge version 3 .schem file.");
        }
        int width = unsignedShort(root, "Width");
        int height = unsignedShort(root, "Height");
        int depth = unsignedShort(root, "Length");
        BlockState[] states = allocate(width, height, depth);
        Nbt.Compound blocks = root.compound("Blocks");
        Nbt.Compound palette = blocks == null ? null : blocks.compound("Palette");
        if (palette == null || !(blocks.get("Data") instanceof byte[] bytes)) {
            throw new IOException("Schematic is missing its blocks or palette");
        }
        var byIndex = new HashMap<Integer, BlockState>();
        for (var entry : palette.entrySet()) {
            if (!(entry.getValue() instanceof Integer index) || index < 0
                    || byIndex.putIfAbsent(index, BlockState.parse(entry.getKey())) != null) {
                throw new IOException("Invalid schematic palette entry");
            }
        }
        int offset = 0;
        for (int i = 0; i < states.length; i++) {
            int value = 0;
            int shift = 0;
            int part;
            do {
                if (offset == bytes.length || shift >= 35) {
                    throw new IOException("Incomplete or invalid schematic palette index");
                }
                part = bytes[offset++] & 0xff;
                if (shift == 28 && (part & 0x78) != 0) {
                    throw new IOException("Schematic palette index exceeds the integer range");
                }
                value |= (part & 127) << shift;
                shift += 7;
            } while ((part & 128) != 0);
            states[i] = byIndex.get(value);
            if (states[i] == null) {
                throw new IOException("Schematic block refers to an unknown palette entry");
            }
        }
        if (offset != bytes.length) {
            throw new IOException("Unexpected trailing schematic block data");
        }
        var blockEntities = new HashMap<Integer, Nbt.Compound>();
        Nbt.TagList entities = blocks.list("BlockEntities");
        if (entities != null) {
            for (Object entry : entities.values()) {
                if (!(entry instanceof Nbt.Compound entity) || !(entity.get("Pos") instanceof int[] pos)
                        || pos.length != 3 || !(entity.get("Id") instanceof String id)) {
                    throw new IOException("Invalid schematic block entity");
                }
                int index = index(pos, width, height, depth);
                Nbt.Compound payload = entity.compound("Data");
                payload = payload == null ? new Nbt.Compound() : Nbt.compound(payload);
                payload.put("id", id);
                if (blockEntities.putIfAbsent(index, payload) != null) {
                    throw new IOException("Duplicate block entity coordinate");
                }
            }
        }
        return new BlockTools.Clipboard(width, height, depth, dataVersion(root), states,
                Map.copyOf(blockEntities), readEntities(root.list("Entities"), true));
    }

    private static BlockTools.Clipboard readStructure(Nbt.Compound root) throws IOException {
        int[] size = coordinates(root.list("size"));
        int width = size[0];
        int height = size[1];
        int depth = size[2];
        BlockState[] states = allocate(width, height, depth);
        var palette = root.list("palette");
        var palettes = root.list("palettes");
        if (palette == null && palettes != null && !palettes.values().isEmpty()
                && palettes.values().getFirst() instanceof Nbt.TagList first) {
            palette = first;
        }
        var blocks = root.list("blocks");
        if (palette == null || blocks == null) {
            throw new IOException("Expected a Minecraft structure block .nbt file");
        }
        List<BlockState> decoded = new ArrayList<>();
        for (Object entry : palette.values()) {
            decoded.add(BlockState.read(entry));
        }
        var blockEntities = new HashMap<Integer, Nbt.Compound>();
        for (Object entry : blocks.values()) {
            if (!(entry instanceof Nbt.Compound block)) {
                throw new IOException("Invalid structure block");
            }
            int position = index(coordinates(block.list("pos")), width, height, depth);
            int state = block.integer("state", -1);
            if (state < 0 || state >= decoded.size() || states[position] != null) {
                throw new IOException("Duplicate block or invalid structure palette index");
            }
            states[position] = decoded.get(state);
            Nbt.Compound entity = block.compound("nbt");
            if (entity != null) {
                blockEntities.put(position, entity);
            }
        }
        return new BlockTools.Clipboard(width, height, depth, dataVersion(root), states,
                Map.copyOf(blockEntities), readEntities(root.list("entities"), false));
    }

    private static List<Nbt.Compound> readEntities(Nbt.TagList entities, boolean sponge) throws IOException {
        var stored = new ArrayList<Nbt.Compound>();
        if (entities != null) {
            for (Object item : entities.values()) {
                if (!(item instanceof Nbt.Compound tag)) {
                    throw new IOException("Invalid structure entity");
                }
                var payload = tag.compound(sponge ? "Data" : "nbt");
                var result = payload == null ? new Nbt.Compound() : Nbt.compound(payload);
                String id = sponge ? tag.string("Id", "") : result.string("id", "");
                if (!id.matches("[a-z0-9_.-]+:[a-z0-9/_.-]+")) {
                    throw new IOException("Invalid structure entity ID");
                }
                var point = EntityFiles.Point.read(tag.list(sponge ? "Pos" : "pos"));
                result.put("id", id);
                result.put("Pos", point.vector());
                stored.add(result);
            }
        }
        return List.copyOf(stored);
    }

    private static Nbt.TagList writeEntities(List<Nbt.Compound> entities, boolean sponge) throws IOException {
        var stored = new ArrayList<Nbt.Compound>();
        for (Nbt.Compound entity : entities) {
            var point = EntityFiles.position(entity);
            var payload = Nbt.compound(entity);
            if (sponge) {
                payload.remove("Pos");
                payload.remove("id");
                stored.add(Nbt.compound(Map.of("Id", entity.string("id", ""), "Pos", point.vector(), "Data", payload)));
            } else {
                stored.add(Nbt.compound(Map.of("pos", point.vector(), "blockPos", vector(new int[]{
                        (int) Math.floor(point.x()), (int) Math.floor(point.y()), (int) Math.floor(point.z())}), "nbt", payload)));
            }
        }
        return Nbt.compounds(stored);
    }

    private static int dataVersion(Nbt.Compound root) throws IOException {
        int version = root.integer("DataVersion", 0);
        if (version < 4325) {
            throw new IOException("Structure data must be from Minecraft Java Edition 1.21.5 or later");
        }
        return version;
    }

    private static Nbt.Compound writeSchematic(BlockTools.Clipboard clipboard) throws IOException {
        var scheme = new Nbt.Compound();
        scheme.put("Version", 3);
        scheme.put("DataVersion", clipboard.dataVersion());
        scheme.put("Width", checkedShort(clipboard.width()));
        scheme.put("Height", checkedShort(clipboard.height()));
        scheme.put("Length", checkedShort(clipboard.depth()));
        scheme.put("Offset", new int[3]);
        var palette = new Nbt.Compound();
        var data = new ByteArrayOutputStream();
        for (BlockState value : clipboard.states()) {
            BlockState state = value == null ? BlockState.AIR : value;
            writeVarInt(data, (int) palette.computeIfAbsent(state.toString(), key -> palette.size()));
        }
        var entities = new ArrayList<Nbt.Compound>();
        for (var entry : clipboard.blockEntities().entrySet()) {
            var block = new Nbt.Compound();
            block.put("Pos", position(entry.getKey(), clipboard));
            var payload = payload(entry.getValue());
            block.put("Id", payload.string("id", ""));
            payload.remove("id");
            block.put("Data", payload);
            entities.add(block);
        }
        scheme.put("Blocks", Nbt.compound(Map.of("Palette", palette, "Data", data.toByteArray(),
                "BlockEntities", Nbt.compounds(entities))));
        scheme.put("Entities", writeEntities(clipboard.entities(), true));
        return Nbt.compound(Map.of("Schematic", scheme));
    }

    private static Nbt.Compound writeStructure(BlockTools.Clipboard clipboard) throws IOException {
        if (clipboard.states().length > 262_144) {
            throw new IOException("Choose .schem to export a selection larger than 262144 blocks.");
        }
        var palette = new HashMap<BlockState, Integer>();
        var entries = new ArrayList<Nbt.Compound>();
        var blocks = new ArrayList<Nbt.Compound>();
        for (int i = 0; i < clipboard.states().length; i++) {
            BlockState value = clipboard.states()[i];
            if (value == null) {
                continue;
            }
            var block = new Nbt.Compound();
            block.put("pos", vector(position(i, clipboard)));
            block.put("state", palette.computeIfAbsent(value, state -> {
                entries.add(state.compound(clipboard.dataVersion() >= ChunkBlocks.MODERN_STATES));
                return entries.size() - 1;
            }));
            Nbt.Compound entity = clipboard.blockEntities().get(i);
            if (entity != null) {
                block.put("nbt", payload(entity));
            }
            blocks.add(block);
        }
        return Nbt.compound(Map.of("DataVersion", clipboard.dataVersion(),
                "size", vector(new int[]{clipboard.width(), clipboard.height(), clipboard.depth()}),
                "palette", Nbt.compounds(entries), "blocks", Nbt.compounds(blocks), "entities",
                writeEntities(clipboard.entities(), false)));
    }

    private static Nbt.Compound payload(Nbt.Compound original) {
        Nbt.Compound copy = Nbt.compound(original);
        copy.remove("x");
        copy.remove("y");
        copy.remove("z");
        return copy;
    }

    private static int[] position(int index, BlockTools.Clipboard clipboard) {
        return new int[]{index % clipboard.width(), index / clipboard.width() / clipboard.depth(),
                index / clipboard.width() % clipboard.depth()};
    }

    private static int index(int[] p, int width, int height, int depth) throws IOException {
        if (p[0] < 0 || p[0] >= width || p[1] < 0 || p[1] >= height || p[2] < 0 || p[2] >= depth) {
            throw new IOException("Block position lies outside the structure");
        }
        return (p[1] * depth + p[2]) * width + p[0];
    }

    private static Nbt.TagList vector(int[] values) {
        return new Nbt.TagList(3, List.of(values[0], values[1], values[2]));
    }

    private static int[] coordinates(Nbt.TagList list) throws IOException {
        if (list == null || list.type() != 3 || list.values().size() != 3) {
            throw new IOException("Invalid structure vector");
        }
        return new int[]{(int) list.values().get(0), (int) list.values().get(1), (int) list.values().get(2)};
    }

    private static BlockState[] allocate(int width, int height, int depth) throws IOException {
        if (width <= 0 || height <= 0 || depth <= 0 || width > BlockBounds.MAX_BLOCKS || height > 4064
                || depth > BlockBounds.MAX_BLOCKS || (long) width * height * depth > BlockBounds.MAX_BLOCKS) {
            throw new IOException("Structure dimensions exceed the editable size");
        }
        return new BlockState[width * height * depth];
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~127) != 0) {
            out.write(value & 127 | 128);
            value >>>= 7;
        }
        out.write(value);
    }

    private static int unsignedShort(Nbt.Compound root, String key) throws IOException {
        if (root.get(key) instanceof Short number) {
            return Short.toUnsignedInt(number);
        }
        throw new IOException("Missing or invalid schematic dimension " + key);
    }

    private static short checkedShort(int value) throws IOException {
        if (value > 65535) {
            throw new IOException("Sponge schematics require each dimension to fit in 65535 blocks.");
        }
        return (short) value;
    }
}
