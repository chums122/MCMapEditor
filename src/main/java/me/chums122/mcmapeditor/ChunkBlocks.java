package me.chums122.mcmapeditor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

final class ChunkBlocks {
    private static final int SECTION_SIZE = 4096;
    // 26.3 writes compact block IDs and lowercase field names.
    static final int MODERN_STATES = 5023;

    private final Nbt.Compound chunk;
    private final TreeMap<Integer, Section> sections = new TreeMap<>();
    private final Map<Cell, Nbt.Compound> blockEntities = new LinkedHashMap<>();
    private final Map<Integer, BitSet> changedBlocks = new TreeMap<>();
    private final boolean modern;
    private final int version;
    private final World.Dimension dimension;
    private final String status;
    private int changes;

    record Cell(int x, int y, int z) {}

    ChunkBlocks(Nbt.Compound chunk, World.Dimension dimension) throws IOException {
        this.chunk = chunk;
        this.dimension = dimension;
        version = chunk.integer("DataVersion", 0);
        modern = version >= MODERN_STATES;
        status = chunk.string("Status", "");
        Nbt.TagList listed = chunk.list("sections");
        if (listed == null) {
            throw new IOException("Chunk has no editable section list");
        }
        for (Object tag : listed.values()) {
            if (!(tag instanceof Nbt.Compound section)) {
                throw new IOException("Invalid chunk section");
            }
            int y = section.integer("Y", Integer.MIN_VALUE);
            if (y < Byte.MIN_VALUE || y > Byte.MAX_VALUE || sections.put(y, new Section(section)) != null) {
                throw new IOException("Invalid or duplicate section Y coordinate");
            }
        }
        Nbt.TagList entities = chunk.list("block_entities");
        if (entities != null) {
            for (Object tag : entities.values()) {
                if (!(tag instanceof Nbt.Compound entity)) {
                    throw new IOException("Invalid block entity NBT");
                }
                Cell cell = position(entity);
                if (blockEntities.putIfAbsent(cell, entity) != null) {
                    throw new IOException("Two block entities occupy " + cell);
                }
            }
        }
    }

    private static Cell position(Nbt.Compound tag) {
        return new Cell(tag.integer("x", Integer.MIN_VALUE), tag.integer("y", Integer.MIN_VALUE),
                tag.integer("z", Integer.MIN_VALUE));
    }

    int version() {
        return version;
    }

    BlockState get(int x, int y, int z) throws IOException {
        Section section = sections.get(y >> 4);
        return section == null || section.tag.compound("block_states") == null && section.states == null
                ? BlockState.AIR : section.states()[index(x, y, z)];
    }

    Nbt.Compound blockEntity(int x, int y, int z) {
        return blockEntities.get(new Cell(x, y, z));
    }

    void validateWriteRange(BlockBounds bounds) throws IOException {
        if (version < 4325) {
            throw new IOException("Upgrade this chunk in Minecraft 1.21.5 or later before editing its blocks.");
        }
        if (!status.equals("minecraft:full") && !status.equals("full")) {
            throw new IOException("Chunk has not finished generating");
        }
        int x = chunk.integer("xPos", Integer.MIN_VALUE);
        int z = chunk.integer("zPos", Integer.MIN_VALUE);
        String kind = dimension.id();
        int minY;
        int maxY;
        if (kind.equals("minecraft:overworld")) {
            minY = -64;
            maxY = 319;
        } else if (kind.equals("minecraft:the_nether") || kind.equals("minecraft:the_end")) {
            minY = 0;
            maxY = 255;
        } else {
            minY = Integer.MAX_VALUE;
            maxY = Integer.MIN_VALUE;
            for (var section : sections.entrySet()) {
                if (section.getValue().tag.compound("block_states") != null) {
                    minY = Math.min(minY, section.getKey() * 16);
                    maxY = Math.max(maxY, section.getKey() * 16 + 15);
                }
            }
        }
        if (bounds.minY() < minY || bounds.maxY() > maxY) {
            throw new IOException("Y is outside the build height at chunk " + x + ", " + z + " (" + minY + " through " + maxY + ")");
        }
    }

    boolean set(int x, int y, int z, BlockState state, Nbt.Compound replacement, boolean paste) throws IOException {
        BlockState previous = get(x, y, z);
        Cell cell = new Cell(x, y, z);
        boolean stateChanged = !previous.equals(state);
        boolean entityChanged = paste && (replacement != null || blockEntities.containsKey(cell));
        if (!stateChanged && !entityChanged) {
            return false;
        }
        if (stateChanged) {
            int sectionY = y >> 4;
            Section section = sections.get(sectionY);
            if (section == null) {
                Nbt.Compound tag = new Nbt.Compound();
                tag.put("Y", (byte) sectionY);
                var above = sections.ceilingEntry(sectionY);
                var below = sections.floorEntry(sectionY);
                Nbt.Compound biomes = above == null ? null : above.getValue().tag.compound("biomes");
                if (biomes == null && below != null) {
                    biomes = below.getValue().tag.compound("biomes");
                }
                if (biomes != null) {
                    tag.put("biomes", biomes);
                }
                section = new Section(tag);
                sections.put(sectionY, section);
            }
            section.states()[index(x, y, z)] = state;
            section.dirty = true;
        }
        if (replacement != null && !state.isAir()) {
            Nbt.Compound copy = Nbt.compound(replacement);
            copy.put("x", x);
            copy.put("y", y);
            copy.put("z", z);
            blockEntities.put(cell, copy);
        } else {
            blockEntities.remove(cell);
        }
        if (stateChanged) {
            changedBlocks.computeIfAbsent(y >> 4, key -> new BitSet(SECTION_SIZE)).set(index(x, y, z));
        }
        changes++;
        return true;
    }

    Map<Integer, BitSet> changedBlocks() {
        return changedBlocks;
    }

    int changes() { return changes; }

    void finish() {
        var listed = new ArrayList<Nbt.Compound>(sections.size());
        for (Section section : sections.values()) {
            if (section.dirty) {
                section.store(modern);
            }
            section.tag.remove("BlockLight");
            section.tag.remove("SkyLight");
            listed.add(section.tag);
        }
        chunk.put("sections", Nbt.compounds(listed));
        chunk.put("block_entities", Nbt.compounds(new ArrayList<>(blockEntities.values())));
        chunk.remove("Heightmaps");
        chunk.put("isLightOn", (byte) 0);
        clearTicks("block_ticks");
        clearTicks("fluid_ticks");
    }

    private void clearTicks(String key) {
        if (changedBlocks.isEmpty()) {
            return;
        }
        Nbt.TagList ticks = chunk.list(key);
        if (ticks != null) {
            Iterator<Object> entries = ticks.values().iterator();
            while (entries.hasNext()) {
                if (entries.next() instanceof Nbt.Compound tick && changed(tick)) {
                    entries.remove();
                }
            }
        }
    }

    private boolean changed(Nbt.Compound tick) {
        Cell cell = position(tick);
        BitSet section = changedBlocks.get(cell.y >> 4);
        return section != null && section.get(index(cell.x, cell.y, cell.z));
    }

    static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    private static int width(int count) {
        return Math.max(4, 32 - Integer.numberOfLeadingZeros(count - 1));
    }

    private static final class Section {
        private final Nbt.Compound tag;
        private BlockState[] states;
        private boolean dirty;

        Section(Nbt.Compound tag) {
            this.tag = tag;
        }

        BlockState[] states() throws IOException {
            if (states != null) {
                return states;
            }
            Nbt.Compound storage = tag.compound("block_states");
            var decoded = new BlockState[SECTION_SIZE];
            if (storage == null) {
                java.util.Arrays.fill(decoded, BlockState.AIR);
            } else {
                Nbt.TagList list = storage.list("palette");
                if (list == null || list.values().isEmpty() || list.values().size() > SECTION_SIZE) {
                    throw new IOException("Invalid block palette");
                }
                var palette = new BlockState[list.values().size()];
                for (int i = 0; i < palette.length; i++) {
                    palette[i] = BlockState.read(list.values().get(i));
                }
                if (palette.length == 1) {
                    java.util.Arrays.fill(decoded, palette[0]);
                } else {
                    int bits = width(palette.length);
                    int perLong = Long.SIZE / bits;
                    int mask = (1 << bits) - 1;
                    if (!(storage.get("data") instanceof long[] packed)
                            || packed.length != (SECTION_SIZE + perLong - 1) / perLong) {
                        throw new IOException("Invalid packed block states");
                    }
                    for (int i = 0; i < SECTION_SIZE; i++) {
                        int paletteIndex = (int) (packed[i / perLong] >>> (i % perLong * bits)) & mask;
                        if (paletteIndex >= palette.length) {
                            throw new IOException("Block state index exceeds palette");
                        }
                        decoded[i] = palette[paletteIndex];
                    }
                }
            }
            states = decoded;
            return states;
        }

        void store(boolean modern) {
            var palette = new LinkedHashMap<BlockState, Integer>();
            int[] indices = new int[SECTION_SIZE];
            for (int i = 0; i < states.length; i++) {
                indices[i] = palette.computeIfAbsent(states[i], key -> palette.size());
            }
            var compounds = palette.keySet().stream().map(state -> state.compound(modern)).toList();
            Nbt.Compound storage = tag.compound("block_states");
            if (storage == null) {
                storage = new Nbt.Compound();
                tag.put("block_states", storage);
            }
            storage.put("palette", Nbt.compounds(compounds));
            if (palette.size() > 1) {
                int bits = width(palette.size());
                int perLong = Long.SIZE / bits;
                long[] data = new long[(SECTION_SIZE + perLong - 1) / perLong];
                for (int i = 0; i < indices.length; i++) {
                    data[i / perLong] |= (long) indices[i] << (i % perLong * bits);
                }
                storage.put("data", data);
            } else {
                storage.remove("data");
            }
        }
    }
}
