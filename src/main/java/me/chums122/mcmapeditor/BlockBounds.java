package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;

record BlockBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    private static final int MAX_COORDINATE = 30_000_000;
    static final int MAX_BLOCKS = 8_388_608;

    BlockBounds {
        if (minX < -MAX_COORDINATE || maxX >= MAX_COORDINATE || minZ < -MAX_COORDINATE || maxZ >= MAX_COORDINATE
                || minY < -2032 || maxY > 2031 || minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Enter valid Minecraft coordinates with minimums before maximums.");
        }
        if ((maxX - minX + 1L) * (maxY - minY + 1L) * (maxZ - minZ + 1L) > MAX_BLOCKS) {
            throw new IllegalArgumentException("A block selection may contain up to " + MAX_BLOCKS + " blocks.");
        }
    }

    int width() { return maxX - minX + 1; }
    int height() { return maxY - minY + 1; }
    int depth() { return maxZ - minZ + 1; }
    int volume() { return width() * height() * depth(); }

    int index(int x, int y, int z) {
        return ((y - minY) * depth() + z - minZ) * width() + x - minX;
    }

    boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    Map<Position, BitSet> chunks() {
        var regions = new LinkedHashMap<Position, BitSet>();
        for (int z = minZ >> 4; z <= maxZ >> 4; z++) {
            for (int x = minX >> 4; x <= maxX >> 4; x++) {
                var position = new Position(x >> 5, z >> 5);
                regions.computeIfAbsent(position, key -> new BitSet(RegionFile.SLOTS)).set((z & 31) * 32 + (x & 31));
            }
        }
        return regions;
    }
}
