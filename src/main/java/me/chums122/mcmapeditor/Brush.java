package me.chums122.mcmapeditor;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Brush {
    private static final int MAX_FOOTPRINT = 262_144;

    enum Shape { ROUND, DIAMOND, SQUARE }
    record Point(int x, int z) {}
    record Stroke(BlockBounds bounds, Set<Point> cells) {}

    static Stroke stroke(List<Point> points, int radius, int y, Shape shape) {
        if (radius < 0 || radius > 32 || points.isEmpty()) {
            throw new IllegalArgumentException("Brush radius must be between 0 and 32 blocks.");
        }
        Set<Point> cells = new HashSet<>();
        Set<Point> centers = new HashSet<>();
        Point previous = points.getFirst();
        for (Point point : points) {
            stampLine(previous, point, radius, shape, cells, centers);
            previous = point;
        }
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Point point : cells) {
            minX = Math.min(minX, point.x);
            maxX = Math.max(maxX, point.x);
            minZ = Math.min(minZ, point.z);
            maxZ = Math.max(maxZ, point.z);
        }
        return new Stroke(new BlockBounds(minX, y, minZ, maxX, y, maxZ), cells);
    }

    private static void stampLine(Point from, Point to, int radius, Shape shape,
                                  Set<Point> cells, Set<Point> centers) {
        int x = from.x;
        int z = from.z;
        int dx = Math.abs(x - to.x);
        int dz = -Math.abs(z - to.z);
        int stepX = x < to.x ? 1 : -1;
        int stepZ = z < to.z ? 1 : -1;
        int error = dx + dz;
        if (Math.max(dx, -dz) > MAX_FOOTPRINT) {
            throw new IllegalArgumentException("Brush stroke is too long. Zoom in and use a shorter stroke.");
        }
        while (true) {
            Point center = new Point(x, z);
            if (centers.add(center)) {
                stamp(center, radius, shape, cells);
            }
            if (x == to.x && z == to.z) {
                break;
            }
            int twice = 2 * error;
            if (twice >= dz) {
                error += dz;
                x += stepX;
            }
            if (twice <= dx) {
                error += dx;
                z += stepZ;
            }
        }
    }

    private static void stamp(Point center, int radius, Shape shape, Set<Point> cells) {
        for (int z = -radius; z <= radius; z++) {
            for (int x = -radius; x <= radius; x++) {
                boolean inside = switch (shape) {
                    case ROUND -> x * x + z * z <= radius * radius;
                    case DIAMOND -> Math.abs(x) + Math.abs(z) <= radius;
                    case SQUARE -> true;
                };
                if (inside) {
                    cells.add(new Point(center.x + x, center.z + z));
                }
            }
        }
        if (cells.size() > MAX_FOOTPRINT) {
            throw new IllegalArgumentException("Brush stroke exceeds " + MAX_FOOTPRINT + " blocks.");
        }
    }
}
