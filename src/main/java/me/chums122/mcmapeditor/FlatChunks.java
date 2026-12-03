package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

final class FlatChunks {
    private record Height(int bottom, int top, String biome) {}

    static long generate(World.Dimension dimension, BlockBounds area, BlockState material, int dataVersion,
                         ExecutorService pool) throws IOException, InterruptedException {
        Height height = switch (dimension.id()) {
            case "minecraft:overworld" -> new Height(-64, 319, "minecraft:plains");
            case "minecraft:the_nether" -> new Height(0, 255, "minecraft:nether_wastes");
            case "minecraft:the_end" -> new Height(0, 255, "minecraft:the_end");
            default -> throw new IOException("Flat generation is available in the standard Minecraft dimensions.");
        };
        if (dataVersion < 4325 || area.minY() != area.maxY() || area.minY() < height.bottom || area.minY() > height.top
                || material.isAir()) {
            throw new IOException("Choose a solid block and a surface Y between " + height.bottom + " and " + height.top
                    + " in a Java Edition save from 1.21.5 or later.");
        }
        if (area.chunks().values().stream().mapToInt(BitSet::cardinality).sum() > 1024) {
            throw new IOException("Generate up to 1024 flat chunks in one edit.");
        }
        List<Nbt.Compound> sections = sections(height, area.minY(), material, dataVersion >= ChunkBlocks.MODERN_STATES);
        List<Callable<Long>> jobs = new ArrayList<>();
        area.chunks().forEach((position, slots) -> jobs.add(() ->
                generateRegion(dimension.terrain(position), position, slots, height, dataVersion, sections)));
        long count = 0;
        for (long result : World.run(pool, jobs)) {
            count += result;
        }
        return count;
    }

    private static long generateRegion(Path path, Position position, BitSet slots, Height height, int dataVersion,
                                       List<Nbt.Compound> sections) throws IOException {
        BitSet existing = Files.isRegularFile(path) ? RegionFile.readSlots(path) : new BitSet();
        BitSet missing = (BitSet) slots.clone();
        missing.andNot(existing);
        if (missing.isEmpty()) {
            return 0;
        }
        try (var writer = new RegionFile.Rewrite(path, position)) {
            for (int slot = missing.nextSetBit(0); slot >= 0; slot = missing.nextSetBit(slot + 1)) {
                int x = position.x() * 32 + slot % 32;
                int z = position.z() * 32 + slot / 32;
                var chunk = Nbt.compound(Map.ofEntries(
                        Map.entry("DataVersion", dataVersion), Map.entry("xPos", x), Map.entry("zPos", z),
                        Map.entry("yPos", height.bottom >> 4), Map.entry("Status", "minecraft:full"),
                        Map.entry("LastUpdate", 0L), Map.entry("InhabitedTime", 0L),
                        Map.entry("sections", Nbt.compounds(sections)),
                        Map.entry("block_entities", Nbt.compounds(List.of())),
                        Map.entry("structures", Nbt.compound(Map.of("starts", new Nbt.Compound(), "References", new Nbt.Compound())))));
                writer.write(slot, new Nbt.Root("", chunk));
            }
            writer.commit();
        }
        return missing.cardinality();
    }

    private static List<Nbt.Compound> sections(Height height, int surface, BlockState material, boolean modern) {
        var sections = new ArrayList<Nbt.Compound>();
        var solid = material.compound(modern);
        var air = BlockState.AIR.compound(modern);
        var bedrock = new BlockState("minecraft:bedrock", Map.of()).compound(modern);
        for (int section = height.bottom >> 4; section <= height.top >> 4; section++) {
            int first = section * 16;
            var tag = new Nbt.Compound();
            tag.put("Y", (byte) section);
            tag.put("biomes", Nbt.compound(Map.of("palette", new Nbt.TagList(8, List.of(height.biome)))));
            var blocks = new Nbt.Compound();
            if (first > surface || (first + 15 <= surface && first > height.bottom)) {
                blocks.put("palette", Nbt.compounds(List.of(first > surface ? air : solid)));
            } else {
                var palette = new ArrayList<Nbt.Compound>();
                long[] packed = new long[256];
                for (int y = 0; y < 16; y++) {
                    var state = first + y == height.bottom ? bedrock : first + y <= surface ? solid : air;
                    int index = palette.indexOf(state);
                    if (index < 0) {
                        index = palette.size();
                        palette.add(state);
                    }
                    long repeated = index * 0x1111111111111111L;
                    java.util.Arrays.fill(packed, y * 16, (y + 1) * 16, repeated);
                }
                blocks.put("palette", Nbt.compounds(palette));
                if (palette.size() > 1) {
                    blocks.put("data", packed);
                }
            }
            tag.put("block_states", blocks);
            sections.add(tag);
        }
        return sections;
    }
}
