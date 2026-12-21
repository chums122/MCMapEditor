package me.chums122.mcmapeditor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

final class FlatChunks {
    private record Height(int bottom, int top, String biome) {}

    static long generate(World.Dimension dimension, BlockBounds area, BlockState material, int dataVersion,
                         ExecutorService pool) throws Exception {
        int bottom = dimension.id().equals("minecraft:overworld") ? -64 : 0;
        if (area.minY() != area.maxY() || area.minY() < bottom || material.isAir()) {
            throw new IOException("Choose a valid surface and solid material.");
        }
        return generate(dimension, area, new WorldGeneration.Flat("minecraft:plains", false, false, List.of(
                new WorldGeneration.Layer(1, "minecraft:bedrock"),
                new WorldGeneration.Layer(area.minY() - bottom, material.toString()))), dataVersion, pool);
    }

    static long generate(World.Dimension dimension, BlockBounds area, WorldGeneration.Flat flat, int dataVersion,
                         ExecutorService pool) throws Exception {
        var selection = new ChunkGeneration.Selection(List.of(new ChunkGeneration.Area(area)));
        var result = generate(dimension.path(), dimension, selection, flat, dataVersion, pool, new ChunkGeneration.Progress());
        result.backup().discard();
        return result.count();
    }

    static EditBackup.Applied generate(Path world, World.Dimension dimension, ChunkGeneration.Selection selection,
                                       WorldGeneration.Flat flat, int dataVersion, ExecutorService pool,
                                       ChunkGeneration.Progress progress) throws Exception {
        Height height = switch (dimension.id()) {
            case "minecraft:overworld" -> new Height(-64, 319, flat.biome());
            case "minecraft:the_nether" -> new Height(0, 255, "minecraft:nether_wastes");
            case "minecraft:the_end" -> new Height(0, 255, "minecraft:the_end");
            default -> throw new IOException("Flat generation is available in the standard Minecraft dimensions.");
        };
        if (dataVersion < 4325) {
            throw new IOException("Flat generation requires a Java Edition save from 1.21.5 or later.");
        }
        var column = new ArrayList<BlockState>();
        for (var layer : flat.layers()) {
            if (layer.height() < 0 || layer.height() > height.top - height.bottom + 1 - column.size()) {
                throw new IOException("Layers must fit between Y " + height.bottom + " and " + height.top + ".");
            }
            column.addAll(java.util.Collections.nCopies(layer.height(), BlockState.parse(layer.block())));
        }
        if (column.isEmpty()) {
            throw new IOException("Enter at least one layer with a positive height.");
        }
        var sections = sections(height, column, dataVersion >= ChunkBlocks.MODERN_STATES);
        ChunkGeneration.Source source = pos -> {
            var chunk = Nbt.compound(Map.ofEntries(
                    Map.entry("DataVersion", dataVersion), Map.entry("xPos", pos.x()), Map.entry("zPos", pos.z()),
                    Map.entry("yPos", height.bottom >> 4), Map.entry("Status", "minecraft:full"),
                    Map.entry("LastUpdate", 0L), Map.entry("InhabitedTime", 0L),
                    Map.entry("sections", Nbt.compounds(sections)),
                    Map.entry("block_entities", Nbt.compounds(List.of())),
                    Map.entry("structures", Nbt.compound(Map.of("starts", new Nbt.Compound(), "References", new Nbt.Compound())))));
            return new Nbt.Root("", chunk);
        };
        return ChunkGeneration.run(world, dimension, selection, progress, 16, (missing, backup) ->
                ChunkGeneration.write(dimension, missing, pool, backup, progress, source));
    }

    private static List<Nbt.Compound> sections(Height height, List<BlockState> column, boolean modern) {
        var sections = new ArrayList<Nbt.Compound>();
        for (int section = height.bottom >> 4; section <= height.top >> 4; section++) {
            var tag = new Nbt.Compound();
            tag.put("Y", (byte) section);
            tag.put("biomes", Nbt.compound(Map.of("palette", new Nbt.TagList(8, List.of(height.biome)))));
            var blocks = new Nbt.Compound();
            var palette = new ArrayList<Nbt.Compound>();
            // Each of the 16 horizontal slices is uniform, so four bits always suffice.
            long[] packed = new long[256];
            for (int y = 0; y < 16; y++) {
                int offset = section * 16 + y - height.bottom;
                var state = (offset < column.size() ? column.get(offset) : BlockState.AIR).compound(modern);
                int index = palette.indexOf(state);
                if (index < 0) {
                    index = palette.size();
                    palette.add(state);
                }
                java.util.Arrays.fill(packed, y * 16, (y + 1) * 16, index * 0x1111111111111111L);
            }
            blocks.put("palette", Nbt.compounds(palette));
            if (palette.size() > 1) {
                blocks.put("data", packed);
            }
            tag.put("block_states", blocks);
            sections.add(tag);
        }
        return sections;
    }
}
