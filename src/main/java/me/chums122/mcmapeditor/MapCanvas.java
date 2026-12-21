package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.RegionFile.Position;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class MapCanvas extends JComponent {
    private static final int CHUNK_BLOCKS = 16;
    private static final int REGION_BLOCKS = RegionFile.WIDTH * CHUNK_BLOCKS;
    private static final int TILE_CHUNKS = 8;
    private static final int TILE_BLOCKS = TILE_CHUNKS * CHUNK_BLOCKS;
    private static final int CACHE_LIMIT = 2400;
    private static final int DETAIL_LIMIT = 400;
    private static final double MIN_ZOOM = 1.0 / 128;
    private static final double MAX_ZOOM = 16;
    private static final int ERROR_PIXEL = 0xff80586a;
    private static final Color BACKGROUND = new Color(22, 28, 32);
    private static final Color SELECTION = new Color(255, 145, 75, 112);
    private static final Color SELECTION_BORDER = new Color(255, 174, 115, 225);
    private static final Color GRID = new Color(12, 20, 22, 90);

    private record Tile(Position position, int x, int z, int detail) {
        boolean overview() { return x == -1; }
        int blockX() { return position.x() * REGION_BLOCKS + (overview() ? 0 : x * TILE_BLOCKS); }
        int blockZ() { return position.z() * REGION_BLOCKS + (overview() ? 0 : z * TILE_BLOCKS); }
        int blocks() { return overview() ? REGION_BLOCKS : TILE_BLOCKS; }
    }

    private record Chunk(int x, int z) {}
    record Box(int minX, int minZ, int maxX, int maxZ) {
        Box(Chunk first, Chunk last) {
            this(Math.min(first.x, last.x), Math.min(first.z, last.z),
                    Math.max(first.x, last.x), Math.max(first.z, last.z));
        }
    }

    private final ExecutorService pool;
    private final int workers;
    private final BiConsumer<Integer, String> onStatus;
    private final LinkedHashMap<Tile, BufferedImage> images = new LinkedHashMap<>(32, 0.75f, true);
    private final Set<Tile> pending = new HashSet<>();
    private final Map<Position, BitSet> selection = new LinkedHashMap<>();

    private Map<Position, World.Region> regions = Map.of();
    private World.Dimension dimension;
    private double centerX;
    private double centerZ;
    private double zoom = 0.75;
    private int generation;
    private MinecraftTextures textures = MinecraftTextures.NONE;
    private Integer slice;
    private BlockBounds area;
    private boolean blockMode;
    private boolean highQuality;
    private Consumer<ChunkGeneration.Area> generationChanged;
    private ChunkGeneration.Selection generationSelection = new ChunkGeneration.Selection(List.of());
    private Consumer<List<Brush.Point>> brush;
    private final List<Brush.Point> brushPoints = new ArrayList<>();
    private long cachePixels;
    private int activeJobs;
    private int selectedCount;
    private boolean busy;
    private Point panFrom;
    private Point selectFrom;
    private Chunk anchor;
    private Chunk hover;
    private Point hoverPoint;
    private boolean dragged;

    MapCanvas(ExecutorService pool, int workers, BiConsumer<Integer, String> onStatus) {
        this.pool = pool;
        this.workers = workers;
        this.onStatus = onStatus;
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { press(event); }
            @Override public void mouseDragged(MouseEvent event) { drag(event); }
            @Override public void mouseReleased(MouseEvent event) { release(event); }
            @Override public void mouseMoved(MouseEvent event) { move(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { hover = null; status(); }
            @Override public void mouseWheelMoved(MouseWheelEvent event) {
                if (busy || dimension == null || anchor != null) {
                    return;
                }
                double x = blockX(event.getX());
                double z = blockZ(event.getY());
                zoom = Math.clamp(zoom * Math.pow(1.25, -event.getPreciseWheelRotation()), MIN_ZOOM, MAX_ZOOM);
                centerX += x - blockX(event.getX());
                centerZ += z - blockZ(event.getY());
                move(event.getPoint());
                repaint();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    void show(World.Dimension dimension, World.Index index, boolean resetView, Map<Position, BitSet> retained) {
        this.dimension = dimension;
        regions = index.regions();
        invalidateTiles();
        selection.clear();
        selection.putAll(retained);
        recountSelection();
        hover = null;
        if (resetView) {
            brush = null;
            brushPoints.clear();
            area = null;
            fit();
        }
        status();
        repaint();
    }

    void setTextures(MinecraftTextures textures) {
        this.textures = textures;
        invalidateTiles();
        repaint();
    }

    Integer slice() {
        return slice;
    }

    void setSlice(Integer y) {
        slice = y;
        invalidateTiles();
        repaint();
    }

    boolean isBrushActive() {
        return brush != null;
    }

    void setBrush(Consumer<List<Brush.Point>> brush) {
        this.brush = brush;
        brushPoints.clear();
        setCursor(brush == null ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        status();
        repaint();
    }

    private void addBrushPoint(Point point) {
        Brush.Point position = new Brush.Point((int) Math.floor(blockX(point.x)), (int) Math.floor(blockZ(point.y)));
        if (brushPoints.isEmpty() || !brushPoints.getLast().equals(position)) {
            brushPoints.add(position);
        }
    }

    void setHighQuality(boolean enabled) {
        highQuality = enabled;
        repaint();
    }

    MapCanvas generationMap(Consumer<ChunkGeneration.Area> selected, Consumer<String> coordinates) {
        var copy = new MapCanvas(pool, workers, (count, text) -> coordinates.accept(text));
        copy.dimension = dimension;
        copy.regions = regions;
        copy.textures = textures;
        copy.centerX = centerX;
        copy.centerZ = centerZ;
        copy.zoom = zoom;
        copy.highQuality = highQuality;
        copy.generationChanged = selected;
        return copy;
    }

    ChunkGeneration.Selection generationSelection() {
        return generationSelection;
    }

    long missingCount() {
        long missing = generationSelection.count();
        for (var area : generationSelection.areas()) {
            for (var position : visibleRegions(new Box(area.minX(), area.minZ(), area.maxX(), area.maxZ()))) {
                var slots = area.slots(position);
                slots.and(regions.get(position).slots());
                missing -= slots.cardinality();
            }
        }
        return missing;
    }

    void editGeneration(ChunkGeneration.Area rectangle, boolean remove, boolean toggle) {
        generationSelection = rectangle == null ? new ChunkGeneration.Selection(List.of())
                : generationSelection.edit(rectangle, remove, toggle);
        generationChanged.accept(rectangle);
        repaint();
    }

    void setBlockMode(boolean blockMode) {
        this.blockMode = blockMode;
        anchor = null;
        repaint();
    }

    BlockBounds area() {
        return area;
    }

    void setArea(BlockBounds area) {
        this.area = area;
        status();
        repaint();
    }

    int centerBlockX() {
        return (int) Math.floor(centerX);
    }

    int centerBlockZ() {
        return (int) Math.floor(centerZ);
    }

    void goTo(int x, int z) {
        centerX = x + 0.5;
        centerZ = z + 0.5;
        zoom = Math.max(zoom, 2);
        repaint();
    }

    Map<Position, BitSet> inverseSelection() {
        Map<Position, BitSet> result = new LinkedHashMap<>();
        regions.forEach((position, region) -> {
            BitSet remaining = (BitSet) region.slots().clone();
            BitSet selected = selection.get(position);
            if (selected != null) {
                remaining.andNot(selected);
            }
            if (!remaining.isEmpty()) {
                result.put(position, remaining);
            }
        });
        return result;
    }

    void replaceSelection(Map<Position, BitSet> replacement) {
        selection.clear();
        selection.putAll(replacement);
        recountSelection();
        status();
        repaint();
    }

    private void invalidateTiles() {
        generation++;
        pending.clear();
        images.clear();
        cachePixels = 0;
    }

    void setBusy(boolean busy) {
        this.busy = busy;
        panFrom = null;
        anchor = null;
        brushPoints.clear();
        setCursor(!busy && brush != null ? Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR) : Cursor.getDefaultCursor());
        repaint();
    }

    int selectionSize() {
        return selectedCount;
    }

    private void recountSelection() {
        selectedCount = selection.values().stream().mapToInt(BitSet::cardinality).sum();
    }

    Map<Position, BitSet> copySelection() {
        Map<Position, BitSet> copy = new LinkedHashMap<>();
        selection.forEach((position, slots) -> copy.put(position, (BitSet) slots.clone()));
        return copy;
    }

    void clearSelection() {
        selection.clear();
        selectedCount = 0;
        area = null;
        status();
        repaint();
    }

    void fit() {
        if (regions.isEmpty()) {
            centerX = 0;
            centerZ = 0;
            zoom = 0.75;
        } else {
            int minX = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            Position closest = null;
            for (Position position : regions.keySet()) {
                minX = Math.min(minX, position.x());
                minZ = Math.min(minZ, position.z());
                maxX = Math.max(maxX, position.x());
                maxZ = Math.max(maxZ, position.z());
                if (closest == null || distanceToOrigin(position) < distanceToOrigin(closest)) {
                    closest = position;
                }
            }
            double fit = Math.min(Math.max(240, getWidth() - 64) / ((maxX - minX + 1.0) * REGION_BLOCKS),
                    Math.max(180, getHeight() - 64) / ((maxZ - minZ + 1.0) * REGION_BLOCKS));
            if (fit >= MIN_ZOOM) {
                centerX = (minX + maxX + 1.0) * REGION_BLOCKS / 2;
                centerZ = (minZ + maxZ + 1.0) * REGION_BLOCKS / 2;
                zoom = Math.min(2, fit);
            } else {
                centerX = (closest.x() + 0.5) * REGION_BLOCKS;
                centerZ = (closest.z() + 0.5) * REGION_BLOCKS;
                zoom = 0.75;
            }
        }
        repaint();
    }

    private static long distanceToOrigin(Position position) {
        return (long) position.x() * position.x() + (long) position.z() * position.z();
    }

    private double blockX(int pixel) { return centerX + (pixel - getWidth() / 2.0) / zoom; }
    private double blockZ(int pixel) { return centerZ + (pixel - getHeight() / 2.0) / zoom; }
    private int screenX(double block) { return (int) Math.round(getWidth() / 2.0 + (block - centerX) * zoom); }
    private int screenZ(double block) { return (int) Math.round(getHeight() / 2.0 + (block - centerZ) * zoom); }

    private Chunk chunk(Point point) {
        return new Chunk((int) Math.floor(blockX(point.x) / CHUNK_BLOCKS),
                (int) Math.floor(blockZ(point.y) / CHUNK_BLOCKS));
    }

    private void press(MouseEvent event) {
        if (busy || dimension == null) {
            return;
        }
        if (SwingUtilities.isRightMouseButton(event) || SwingUtilities.isMiddleMouseButton(event)) {
            panFrom = event.getPoint();
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        } else if (SwingUtilities.isLeftMouseButton(event) && panFrom == null && brush != null) {
            if (zoom < 0.75) {
                goTo((int) Math.floor(blockX(event.getX())), (int) Math.floor(blockZ(event.getY())));
            } else {
                brushPoints.clear();
                addBrushPoint(event.getPoint());
            }
        } else if (SwingUtilities.isLeftMouseButton(event) && panFrom == null) {
            selectFrom = event.getPoint();
            anchor = chunk(selectFrom);
            dragged = false;
        }
        move(event.getPoint());
    }

    private void drag(MouseEvent event) {
        if (panFrom != null) {
            centerX -= (event.getX() - panFrom.x) / zoom;
            centerZ -= (event.getY() - panFrom.y) / zoom;
            panFrom = event.getPoint();
        } else if (!brushPoints.isEmpty()) {
            addBrushPoint(event.getPoint());
        } else if (anchor != null && selectFrom.distance(event.getPoint()) >= 4) {
            dragged = true;
        }
        move(event.getPoint());
        repaint();
    }

    private void release(MouseEvent event) {
        if (panFrom != null && (SwingUtilities.isRightMouseButton(event)
                || SwingUtilities.isMiddleMouseButton(event))) {
            panFrom = null;
            setCursor(brush == null ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        }
        if (brush != null && !brushPoints.isEmpty() && SwingUtilities.isLeftMouseButton(event)) {
            addBrushPoint(event.getPoint());
            List<Brush.Point> points = List.copyOf(brushPoints);
            brushPoints.clear();
            brush.accept(points);
        }
        if (anchor != null && SwingUtilities.isLeftMouseButton(event)) {
            if (generationChanged != null) {
                Box box = new Box(anchor, dragged ? chunk(event.getPoint()) : anchor);
                try {
                    editGeneration(new ChunkGeneration.Area(box.minX, box.minZ, box.maxX, box.maxZ),
                            event.isShiftDown(), !dragged);
                } catch (IllegalArgumentException e) {
                    javax.swing.JOptionPane.showMessageDialog(this, e.getMessage());
                }
            } else if (blockMode) {
                try {
                    area = areaFromMouse(selectFrom, event.getPoint());
                } catch (IllegalArgumentException e) {
                    javax.swing.JOptionPane.showMessageDialog(this, e.getMessage(), "Block selection",
                            javax.swing.JOptionPane.WARNING_MESSAGE);
                }
            } else {
                if (dragged) {
                    select(new Box(anchor, chunk(event.getPoint())), event.isShiftDown());
                } else {
                    toggle(anchor, event.isShiftDown());
                }
                recountSelection();
            }
            anchor = null;
        }
        hover = chunk(event.getPoint());
        status();
        repaint();
    }

    private BlockBounds areaFromMouse(Point first, Point last) {
        int x1 = (int) Math.floor(blockX(first.x));
        int x2 = (int) Math.floor(blockX(last.x));
        int z1 = (int) Math.floor(blockZ(first.y));
        int z2 = (int) Math.floor(blockZ(last.y));
        int defaultY = slice != null ? slice : 64;
        return new BlockBounds(Math.min(x1, x2), area == null ? defaultY : area.minY(), Math.min(z1, z2),
                Math.max(x1, x2), area == null ? defaultY : area.maxY(), Math.max(z1, z2));
    }

    private void toggle(Chunk chunk, boolean removeOnly) {
        Position position = new Position(Math.floorDiv(chunk.x, RegionFile.WIDTH),
                Math.floorDiv(chunk.z, RegionFile.WIDTH));
        int slot = Math.floorMod(chunk.z, RegionFile.WIDTH) * RegionFile.WIDTH
                + Math.floorMod(chunk.x, RegionFile.WIDTH);
        BitSet selected = selection.get(position);
        if (selected != null && selected.get(slot)) {
            selected.clear(slot);
            if (selected.isEmpty()) {
                selection.remove(position);
            }
        } else {
            World.Region region = regions.get(position);
            if (!removeOnly && region != null && region.slots().get(slot)) {
                selection.computeIfAbsent(position, key -> new BitSet()).set(slot);
            }
        }
    }

    private void select(Box box, boolean remove) {
        for (Position position : visibleRegions(box)) {
            int startX = position.x() * RegionFile.WIDTH;
            int startZ = position.z() * RegionFile.WIDTH;
            int minX = Math.max(startX, box.minX) - startX;
            int maxX = Math.min(startX + RegionFile.WIDTH - 1, box.maxX) - startX;
            int minZ = Math.max(startZ, box.minZ) - startZ;
            int maxZ = Math.min(startZ + RegionFile.WIDTH - 1, box.maxZ) - startZ;
            BitSet mask = new BitSet(RegionFile.SLOTS);
            for (int z = minZ; z <= maxZ; z++) {
                mask.set(z * RegionFile.WIDTH + minX, z * RegionFile.WIDTH + maxX + 1);
            }
            if (remove) {
                BitSet selected = selection.get(position);
                if (selected != null) {
                    selected.andNot(mask);
                    if (selected.isEmpty()) {
                        selection.remove(position);
                    }
                }
            } else {
                mask.and(regions.get(position).slots());
                if (!mask.isEmpty()) {
                    selection.computeIfAbsent(position, key -> new BitSet()).or(mask);
                }
            }
        }
    }

    private void move(Point point) {
        hoverPoint = point;
        Chunk next = chunk(point);
        if (!next.equals(hover)) {
            hover = next;
            status();
        }
    }

    private void status() {
        onStatus.accept(selectionSize(), hover == null || dimension == null ? " "
                : "Chunk " + hover.x + ", " + hover.z);
    }

    private List<Position> visibleRegions(Box box) {
        int minX = Math.floorDiv(box.minX, RegionFile.WIDTH);
        int maxX = Math.floorDiv(box.maxX, RegionFile.WIDTH);
        int minZ = Math.floorDiv(box.minZ, RegionFile.WIDTH);
        int maxZ = Math.floorDiv(box.maxZ, RegionFile.WIDTH);
        List<Position> visible = new ArrayList<>();
        if ((maxX - minX + 1L) * (maxZ - minZ + 1L) > regions.size()) {
            for (Position position : regions.keySet()) {
                if (position.x() >= minX && position.x() <= maxX
                        && position.z() >= minZ && position.z() <= maxZ) {
                    visible.add(position);
                }
            }
        } else {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    Position position = new Position(x, z);
                    if (regions.containsKey(position)) {
                        visible.add(position);
                    }
                }
            }
        }
        return visible;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(BACKGROUND);
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            if (regions.isEmpty() && generationChanged == null) {
                String title = dimension == null ? "Open a Minecraft Java Edition world" : "No saved chunks in this dimension";
                g.setColor(new Color(176, 192, 200));
                g.drawString(title, (getWidth() - g.getFontMetrics().stringWidth(title)) / 2, getHeight() / 2);
                return;
            }

            Box viewport = new Box(chunk(new Point()), chunk(new Point(getWidth(), getHeight())));
            List<Position> visible = visibleRegions(viewport);
            List<Tile> wanted = new ArrayList<>();
            // Keep the complete visible overview within the pixel cache for large saves.
            int overviewDetail = !highQuality ? 1 : visible.size() > 600 ? 2 : 4;
            for (Position position : visible) {
                Tile overview = new Tile(position, -1, -1, overviewDetail);
                BufferedImage image = images.get(overview);
                draw(g, overview, image == null ? regions.get(position).preview() : image);
                if (zoom < 0.34) {
                    wanted.add(overview);
                } else {
                    paintDetail(g, position, viewport, wanted);
                }
            }
            if (!busy && activeJobs < workers) {
                request(wanted);
            }
            if (zoom >= 0.7) {
                paintGrid(g, viewport);
            }
            paintSelection(g, visible, viewport);
        } finally {
            g.dispose();
        }
    }

    private void paintDetail(Graphics2D g, Position position, Box viewport, List<Tile> wanted) {
        int baseX = position.x() * RegionFile.WIDTH;
        int baseZ = position.z() * RegionFile.WIDTH;
        int minX = Math.max(0, viewport.minX - baseX) / TILE_CHUNKS;
        int maxX = Math.min(RegionFile.WIDTH - 1, viewport.maxX - baseX) / TILE_CHUNKS;
        int minZ = Math.max(0, viewport.minZ - baseZ) / TILE_CHUNKS;
        int maxZ = Math.min(RegionFile.WIDTH - 1, viewport.maxZ - baseZ) / TILE_CHUNKS;
        BitSet slots = regions.get(position).slots();
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                int detail = zoom >= 3 && textures.source() != null ? MinecraftTextures.SCALE : 1;
                Tile tile = new Tile(position, x, z, detail);
                BufferedImage image = images.get(tile);
                if (image == null && detail > 1) {
                    image = images.get(new Tile(position, x, z, 1));
                    if (image != null) {
                        draw(g, tile, image);
                        image = null;
                    }
                }
                if (image != null) {
                    draw(g, tile, image);
                }
                if (image != null || hasChunks(slots, x, z)) {
                    wanted.add(tile);
                }
            }
        }
    }

    private static boolean hasChunks(BitSet slots, int x, int z) {
        int start = z * TILE_CHUNKS * RegionFile.WIDTH + x * TILE_CHUNKS;
        for (int row = 0; row < TILE_CHUNKS; row++) {
            int next = slots.nextSetBit(start);
            if (next >= start && next < start + TILE_CHUNKS) {
                return true;
            }
            start += RegionFile.WIDTH;
        }
        return false;
    }

    private void request(List<Tile> wanted) {
        wanted.sort(Comparator.comparingDouble(this::distanceToCenter));
        int limit = zoom < 0.34 ? 2048 : DETAIL_LIMIT;
        for (int i = 0; i < Math.min(limit, wanted.size()) && activeJobs < workers; i++) {
            Tile tile = wanted.get(i);
            if (images.containsKey(tile) || !pending.add(tile)) {
                continue;
            }
            World.Dimension source = dimension;
            BitSet slots = regions.get(tile.position).slots();
            int version = generation;
            MinecraftTextures palette = textures;
            int ceiling = slice != null ? slice : source.id().equals("minecraft:the_nether") ? 120 : Integer.MAX_VALUE;
            activeJobs++;
            pool.execute(() -> {
                BufferedImage image = render(tile, source, slots, palette, ceiling);
                SwingUtilities.invokeLater(() -> {
                    activeJobs--;
                    if (version == generation) {
                        pending.remove(tile);
                        images.put(tile, image);
                        cachePixels += (long) image.getWidth() * image.getHeight();
                        while (images.size() > CACHE_LIMIT || cachePixels > 12L * 1024 * 1024) {
                            BufferedImage evicted = images.pollFirstEntry().getValue();
                            cachePixels -= (long) evicted.getWidth() * evicted.getHeight();
                        }
                    }
                    repaint();
                });
            });
        }
    }

    private double distanceToCenter(Tile tile) {
        return Math.hypot(tile.blockX() + tile.blocks() / 2.0 - centerX,
                tile.blockZ() + tile.blocks() / 2.0 - centerZ);
    }

    private void draw(Graphics2D g, Tile tile, BufferedImage image) {
        int left = screenX(tile.blockX());
        int top = screenZ(tile.blockZ());
        if (highQuality && zoom < 1) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        g.drawImage(image, left, top,
                screenX(tile.blockX() + tile.blocks()) - left, screenZ(tile.blockZ() + tile.blocks()) - top, null);
    }

    private void paintGrid(Graphics2D g, Box visible) {
        g.setColor(generationChanged == null ? GRID : new Color(160, 190, 195, 65));
        for (int x = visible.minX; x <= visible.maxX; x++) {
            int screen = screenX((double) x * CHUNK_BLOCKS);
            g.drawLine(screen, 0, screen, getHeight());
        }
        for (int z = visible.minZ; z <= visible.maxZ; z++) {
            int screen = screenZ((double) z * CHUNK_BLOCKS);
            g.drawLine(0, screen, getWidth(), screen);
        }
    }

    private void paintSelection(Graphics2D g, List<Position> visible, Box viewport) {
        for (Position position : visible) {
            BitSet slots = selection.get(position);
            if (slots == null) {
                continue;
            }
            int baseX = position.x() * RegionFile.WIDTH;
            int baseZ = position.z() * RegionFile.WIDTH;
            for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                int x = baseX + slot % RegionFile.WIDTH;
                int z = baseZ + slot / RegionFile.WIDTH;
                if (x >= viewport.minX && x <= viewport.maxX && z >= viewport.minZ && z <= viewport.maxZ) {
                    paintBox(g, new Box(x, z, x, z), zoom >= 0.7);
                }
            }
        }
        if (!brushPoints.isEmpty()) {
            g.setColor(new Color(109, 245, 237));
            g.setStroke(new BasicStroke(2));
            Brush.Point previous = brushPoints.getFirst();
            for (Brush.Point point : brushPoints) {
                g.drawLine(screenX(previous.x() + 0.5), screenZ(previous.z() + 0.5),
                        screenX(point.x() + 0.5), screenZ(point.z() + 0.5));
                previous = point;
            }
        }
        for (var selected : generationSelection.areas()) {
            paintBox(g, new Box(selected.minX(), selected.minZ(), selected.maxX(), selected.maxZ()), zoom >= 0.7);
        }
        if (area != null) {
            paintArea(g, area.minX(), area.minZ(), area.maxX() + 1, area.maxZ() + 1);
        }
        if (anchor != null && hover != null && dragged) {
            g.setStroke(new BasicStroke(2));
            if (blockMode && hoverPoint != null) {
                int x1 = (int) Math.floor(blockX(selectFrom.x));
                int x2 = (int) Math.floor(blockX(hoverPoint.x));
                int z1 = (int) Math.floor(blockZ(selectFrom.y));
                int z2 = (int) Math.floor(blockZ(hoverPoint.y));
                paintArea(g, Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2) + 1, Math.max(z1, z2) + 1);
            } else {
                paintBox(g, new Box(anchor, hover), true);
            }
        }
    }

    private void paintArea(Graphics2D g, int minX, int minZ, int maxX, int maxZ) {
        int left = screenX(minX);
        int top = screenZ(minZ);
        int width = Math.max(1, screenX(maxX) - left);
        int height = Math.max(1, screenZ(maxZ) - top);
        g.setColor(new Color(48, 217, 208, 63));
        g.fillRect(left, top, width, height);
        g.setColor(new Color(109, 245, 237, 240));
        g.drawRect(left, top, width - 1, height - 1);
    }

    private void paintBox(Graphics2D g, Box box, boolean border) {
        int left = screenX((double) box.minX * CHUNK_BLOCKS);
        int top = screenZ((double) box.minZ * CHUNK_BLOCKS);
        int width = Math.max(1, screenX((box.maxX + 1.0) * CHUNK_BLOCKS) - left);
        int height = Math.max(1, screenZ((box.maxZ + 1.0) * CHUNK_BLOCKS) - top);
        g.setColor(SELECTION);
        g.fillRect(left, top, width, height);
        if (border) {
            g.setColor(SELECTION_BORDER);
            g.drawRect(left, top, width - 1, height - 1);
        }
    }

    private static BufferedImage render(Tile tile, World.Dimension dimension, BitSet slots,
                                        MinecraftTextures textures, int ceiling) {
        int size = tile.overview() ? RegionFile.WIDTH * tile.detail : TILE_BLOCKS * tile.detail;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        int chunkPixels = CHUNK_BLOCKS * tile.detail;
        try (var file = new RegionFile(dimension.terrain(tile.position), tile.position)) {
            if (tile.overview()) {
                if (tile.detail == 1) {
                    paintOverview(image, slots, file, textures, ceiling);
                } else {
                    for (int slot = slots.nextSetBit(0); slot >= 0; slot = slots.nextSetBit(slot + 1)) {
                        paintDetailedChunk(image, slot, surface(file, slot, textures, ceiling, 1));
                    }
                }
            } else {
                for (int z = 0; z < TILE_CHUNKS; z++) {
                    for (int x = 0; x < TILE_CHUNKS; x++) {
                        int slot = (tile.z * TILE_CHUNKS + z) * RegionFile.WIDTH + tile.x * TILE_CHUNKS + x;
                        if (slots.get(slot)) {
                            image.setRGB(x * chunkPixels, z * chunkPixels, chunkPixels, chunkPixels,
                                    surface(file, slot, textures, ceiling, tile.detail), 0, chunkPixels);
                        }
                    }
                }
            }
        } catch (IOException e) {
            // The region may be unreadable. Leave a visible error tile that can still be selected.
            int[] pixels = new int[size * size];
            Arrays.fill(pixels, ERROR_PIXEL);
            image.setRGB(0, 0, size, size, pixels, 0, size);
        }
        return image;
    }

    // Average small block squares independently instead of sharing a sample across 16 chunks.
    static void paintDetailedChunk(BufferedImage image, int slot, int[] pixels) {
        int detail = image.getWidth() / RegionFile.WIDTH;
        int step = CHUNK_BLOCKS / detail;
        int left = (slot % RegionFile.WIDTH) * detail;
        int top = (slot / RegionFile.WIDTH) * detail;
        for (int z = 0; z < detail; z++) {
            for (int x = 0; x < detail; x++) {
                image.setRGB(left + x, top + z, average(pixels, (z * CHUNK_BLOCKS + x) * step, step));
            }
        }
    }

    private static void paintOverview(BufferedImage image, BitSet slots, RegionFile file, MinecraftTextures textures, int ceiling) {
        final int step = 4;
        for (int z = 0; z < RegionFile.WIDTH; z += step) {
            for (int x = 0; x < RegionFile.WIDTH; x += step) {
                Integer color = null;
                for (int dz = 0; dz < step; dz++) {
                    for (int dx = 0; dx < step; dx++) {
                        int slot = (z + dz) * RegionFile.WIDTH + x + dx;
                        if (slots.get(slot)) {
                            if (color == null) {
                                color = average(surface(file, slot, textures, ceiling, 1), 0, CHUNK_BLOCKS);
                            }
                            image.setRGB(x + dx, z + dz, color);
                        }
                    }
                }
            }
        }
    }

    private static int[] surface(RegionFile file, int slot, MinecraftTextures textures, int ceiling, int detail) {
        try (var chunk = file.openChunk(slot)) {
            return ChunkSurface.read(chunk, textures, ceiling, detail);
        } catch (IOException | RuntimeException e) {
            int[] pixels = new int[CHUNK_BLOCKS * CHUNK_BLOCKS * detail * detail];
            Arrays.fill(pixels, ERROR_PIXEL);
            return pixels;
        }
    }

    private static int average(int[] pixels, int start, int width) {
        int count = 0;
        int red = 0;
        int green = 0;
        int blue = 0;
        for (int i = 0; i < width * width; i++) {
            int color = pixels[start + (i / width) * CHUNK_BLOCKS + i % width];
            if (color != 0) {
                red += color >>> 16 & 255;
                green += color >>> 8 & 255;
                blue += color & 255;
                count++;
            }
        }
        return count == 0 ? 0 : 0xff000000 | red / count << 16 | green / count << 8 | blue / count;
    }
}
