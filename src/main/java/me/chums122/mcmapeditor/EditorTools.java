package me.chums122.mcmapeditor;

import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

final class EditorTools {
    private record Action(JMenuItem item, BooleanSupplier enabled) {}

    private final Main app;
    private final List<Action> actions = new ArrayList<>();
    private BlockTools.Clipboard clipboard;

    EditorTools(Main app) {
        this.app = app;
    }

    JMenuBar menu() {
        var menu = new JMenuBar();
        var edit = new JMenu("Edit");
        var chunk = new JMenu("Chunk");
        var view = new JMenu("View");
        var world = new JMenu("World");
        var structures = new JMenu("Structures");
        menu.add(edit);
        menu.add(chunk);
        menu.add(view);
        menu.add(world);
        menu.add(structures);

        int shortcut = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        item(edit, "Undo Last Edit", () -> app.history != null, () -> app.replayEdit(false))
                .setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_Z, shortcut));
        item(edit, "Redo Last Edit", () -> app.redoHistory != null, () -> app.replayEdit(true))
                .setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_Z, shortcut | java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        edit.addSeparator();
        item(edit, "Block Bounds…", this::hasWorld, this::chooseBounds);
        item(edit, "Fill Blocks…", this::hasArea, () -> fill(false));
        item(edit, "Replace Blocks…", this::hasArea, () -> fill(true));
        item(edit, "Delete Blocks…", this::hasArea, this::erase);
        edit.addSeparator();
        item(edit, "Cut Blocks", this::hasArea, () -> copy(true))
                .setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_X, shortcut));
        item(edit, "Copy Blocks", this::hasArea, () -> copy(false))
                .setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_C, shortcut));
        item(edit, "Paste Blocks…", () -> hasWorld() && clipboard != null, () -> place(clipboard, null))
                .setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_V, shortcut));
        item(edit, "Rotate Clipboard Right", () -> clipboard != null, () -> transformClipboard(true));
        item(edit, "Mirror Clipboard East–West", () -> clipboard != null, () -> transformClipboard(false));
        item(edit, "Clone Selection…", this::hasArea, () -> cloneOrMove(false));
        item(edit, "Move Selection…", this::hasArea, () -> cloneOrMove(true));
        edit.addSeparator();
        item(edit, "Inspect Block…", this::hasWorld, this::inspect);
        item(edit, "Analyze Selection…", this::hasArea, this::analyze);

        var brush = new JMenu("Brush");
        menu.add(brush, 2);
        item(brush, "Paint Brush…", this::hasWorld, this::paintBrush);
        item(brush, "Paste Brush…", () -> hasWorld() && clipboard != null, this::pasteBrush);
        item(brush, "Flood Fill Selection…", this::hasArea, this::flood);
        item(brush, "Stop Brush", () -> hasWorld() && app.map.isBrushActive(), () -> {
            app.map.setBrush(null);
            app.updateHelp();
        });

        item(chunk, "Generate Chunks…", this::hasWorld, this::generateChunks);
        item(chunk, "Invert Selection", this::hasWorld, () -> app.map.replaceSelection(app.map.inverseSelection()));
        item(chunk, "Prune Outside Selection…", this::hasChunks, () ->
                app.deleteChunks(app.map.inverseSelection(), true, World.CHUNK_STORES));
        item(chunk, "Delete Entities in Selected Chunks…", this::hasChunks, () ->
                app.deleteChunks(app.map.copySelection(), false, List.of("entities")));

        item(view, "Preview Selection in 3D…", this::hasArea, this::preview3D);
        item(view, "Go to Coordinates…", this::hasWorld, this::goTo);
        item(view, "View at Y…", this::hasWorld, this::slice);
        item(view, "View Surface", () -> hasWorld() && app.map.slice() != null, () -> {
            app.map.setSlice(null);
            app.message.setText("Showing the surface");
            update(true);
        });
        view.addSeparator();
        var quality = new javax.swing.JCheckBoxMenuItem("High-Quality Overview");
        quality.addActionListener(e -> app.map.setHighQuality(quality.isSelected()));
        view.add(quality);
        item(view, "Choose Minecraft Client JAR…", () -> true, this::chooseTextures);
        item(view, "Use Installed Version Automatically", this::hasWorld, this::autoTextures);
        item(view, "Texture Source…", () -> true, this::textureSource);

        item(world, "Saved Maps…", this::hasWorld, this::savedMaps);
        item(world, "Cleanup…", this::hasWorld, this::cleanup);
        item(world, "Generation Settings…", this::hasWorld, this::generationSettings);
        world.addSeparator();
        item(world, "Go to World Spawn", this::hasWorld, this::goToSpawn);
        item(world, "Set World Spawn…", this::hasWorld, this::setSpawn);
        item(world, "Move Saved Player…", this::hasWorld, this::movePlayer);

        item(structures, "Import to Clipboard…", () -> true, this::importStructure);
        item(structures, "Export Selection…", this::hasArea, this::exportStructure);
        return menu;
    }

    private JMenuItem item(JMenu menu, String label, BooleanSupplier enabled, Runnable action) {
        var item = new JMenuItem(label);
        menu.add(item);
        item.addActionListener(event -> {
            try {
                action.run();
            } catch (IllegalArgumentException | ArithmeticException e) {
                app.showFailure(e);
            }
        });
        actions.add(new Action(item, enabled));
        return item;
    }

    void update(boolean idle) {
        for (Action action : actions) {
            action.item.setEnabled(idle && action.enabled.getAsBoolean());
        }
    }

    private boolean hasWorld() { return app.dimension != null; }
    private boolean hasArea() { return hasWorld() && app.map.area() != null; }
    private boolean hasChunks() { return hasWorld() && app.map.selectionSize() != 0; }

    private void chooseBounds() {
        BlockBounds current = app.map.area();
        if (current == null) {
            int x = app.map.centerBlockX();
            int y = app.map.slice() == null ? 64 : app.map.slice();
            int z = app.map.centerBlockZ();
            current = new BlockBounds(x, y, z, x, y, z);
        }
        String[] fields = form("Block Bounds", "Enter the two inclusive corners of the selection.",
                new String[]{"Min X", "Min Y", "Min Z", "Max X", "Max Y", "Max Z"},
                values(current.minX(), current.minY(), current.minZ(), current.maxX(), current.maxY(), current.maxZ()));
        if (fields != null) {
            app.enableBlockSelection();
            app.map.setArea(new BlockBounds(integer(fields[0]), integer(fields[1]), integer(fields[2]),
                    integer(fields[3]), integer(fields[4]), integer(fields[5])));
        }
    }

    private void fill(boolean replace) {
        BlockBounds bounds = app.map.area();
        String[] fields = form(replace ? "Replace Blocks" : "Fill Blocks",
                "Enter Minecraft block IDs. You can add properties such as [axis=y].",
                replace ? new String[]{"Find", "Replace with"} : new String[]{"Block"},
                replace ? new String[]{"minecraft:stone", "minecraft:glass"} : new String[]{"minecraft:stone"});
        if (fields != null) {
            BlockState target = replacement(fields[fields.length - 1]);
            BlockState match = replace ? BlockState.parse(fields[0]) : null;
            World.Dimension dimension = app.dimension;
            editBlocks(replace ? "Replacing blocks…" : "Filling blocks…", bounds,
                    () -> BlockTools.fill(dimension, bounds, target, match, app.pool));
        }
    }

    private BlockState replacement(String value) {
        BlockState target = BlockState.parse(value);
        if (!app.manualTextures && app.textures.source() != null && target.id().startsWith("minecraft:")
                && !app.textures.knows(target.id())) {
            throw new IllegalArgumentException("Unknown block in the installed version: " + target.id());
        }
        return target;
    }

    private void generateChunks() {
        World.Dimension dimension = app.dimension;
        Path root = app.world.root;
        app.work("Finding installed Minecraft versions…", () -> ChunkGenerationDialog.load(root), options -> {
            var request = new ChunkGenerationDialog(app.map).show(app, options);
            if (request == null) {
                app.message.setText("Generation cancelled");
                return;
            }
            var progress = new ChunkGeneration.Progress();
            var selection = request.selection();
            var finish = showGenerationProgress(progress, selection.count());
            app.mutate("Generating chunks…", app.map.copySelection(), () -> {
                try {
                    return request.flat() != null
                            ? FlatChunks.generate(root, dimension, selection, request.flat(), options.version(), app.pool, progress)
                            : MinecraftGenerator.generate(root, dimension, selection, request.installation(), options.version(),
                                    request.preset(), request.seed(), request.structures(), app.pool, progress);
                } finally {
                    javax.swing.SwingUtilities.invokeLater(finish);
                }
            }, count -> count + (count == 1 ? " chunk generated" : " chunks generated"));
        }, app::showFailure);
    }

    private Runnable showGenerationProgress(ChunkGeneration.Progress progress, long total) {
        var dialog = new javax.swing.JDialog(app.frame, "Generating Chunks", false);
        dialog.setDefaultCloseOperation(javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE);
        var content = new JPanel(new BorderLayout(8, 10));
        content.setBorder(javax.swing.BorderFactory.createEmptyBorder(14, 14, 14, 14));
        var label = new JLabel(progress.stage);
        var bar = new javax.swing.JProgressBar(0, 1000);
        bar.setPreferredSize(new Dimension(370, 24));
        bar.setStringPainted(true);
        var cancel = new javax.swing.JButton("Cancel and undo generation");
        cancel.addActionListener(e -> {
            progress.cancelled = true;
            cancel.setEnabled(false);
        });
        content.add(label, BorderLayout.NORTH);
        content.add(bar, BorderLayout.CENTER);
        content.add(cancel, BorderLayout.SOUTH);
        var timer = new javax.swing.Timer(250, e -> {
            long done = progress.completed;
            label.setText(progress.cancelled ? "Cancelling and restoring regions…" : progress.stage);
            bar.setValue((int) (1000 * done / total));
            bar.setString(String.format("%,d / %,d chunks processed", done, total));
        });
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(app.frame);
        dialog.setVisible(true);
        timer.start();
        return () -> {
            timer.stop();
            dialog.dispose();
        };
    }

    private void paintBrush() {
        String[] fields = form("Paint Brush", "Choose a brush at a fixed height. The Find field is optional.",
                new String[]{"Block", "Find", "Y", "Radius", "Shape (round, diamond, square)"},
                new String[]{"minecraft:stone", "", Integer.toString(defaultY()), "2", "round"});
        if (fields == null) {
            return;
        }
        BlockState block = replacement(fields[0]);
        BlockState match = fields[1].isBlank() ? null : BlockState.parse(fields[1]);
        int y = vertical(fields[2]);
        int radius = integer(fields[3]);
        Brush.Shape shape = Brush.Shape.valueOf(fields[4].toUpperCase(Locale.ROOT));
        if (radius < 0 || radius > 32) {
            throw new IllegalArgumentException("Brush radius must be between 0 and 32 blocks.");
        }
        World.Dimension dimension = app.dimension;
        app.map.setBrush(points -> app.work("Preparing brush stroke…", () -> Brush.stroke(points, radius, y, shape),
                stroke -> editBlocks("Painting blocks…", stroke.bounds(),
                        () -> BlockTools.brush(dimension, stroke, block, match, app.pool)), app::showFailure));
        app.updateHelp();
        app.message.setText("Paint brush at Y " + y);
    }

    private void pasteBrush() {
        int y = defaultY();
        String[] fields = form("Paste Brush", "Click the minimum X and Z of the placement on the map.",
                new String[]{"Y"}, values(y));
        if (fields == null) {
            return;
        }
        int height = vertical(fields[0]);
        BlockTools.Clipboard content = clipboard;
        World.Dimension dimension = app.dimension;
        app.map.setBrush(points -> {
            try {
                Brush.Point origin = points.getFirst();
                BlockBounds destination = content.at(origin.x(), height, origin.z());
                app.mutate("Pasting structure…",
                        () -> World.paths(dimension, destination.chunks(), BlockTools.TRANSFER_STORES, true),
                        app.map.copySelection(), () -> BlockTools.paste(dimension, content, destination, false, app.pool),
                        changed -> changed + (changed == 1 ? " change applied" : " changes applied"));
            } catch (IllegalArgumentException | ArithmeticException e) {
                app.showFailure(e);
            }
        });
        app.updateHelp();
        app.message.setText("Paste brush at Y " + height);
    }

    private void flood() {
        BlockBounds bounds = app.map.area();
        String[] fields = form("Flood Fill Selection", "Choose a starting block. Matching blocks connect through their faces.",
                new String[]{"X", "Y", "Z", "Replace with"},
                new String[]{Integer.toString(bounds.minX()), Integer.toString(bounds.minY()),
                        Integer.toString(bounds.minZ()), "minecraft:stone"});
        if (fields == null) {
            return;
        }
        int x = horizontal(fields[0]);
        int y = vertical(fields[1]);
        int z = horizontal(fields[2]);
        BlockState replacement = replacement(fields[3]);
        World.Dimension dimension = app.dimension;
        editBlocks("Flood filling…", bounds,
                () -> BlockTools.flood(dimension, bounds, x, y, z, replacement, app.pool));
    }

    private int defaultY() {
        BlockBounds bounds = app.map.area();
        return bounds != null ? bounds.minY() : app.map.slice() == null ? 64 : app.map.slice();
    }

    void erase() {
        BlockBounds bounds = app.map.area();
        if (JOptionPane.showConfirmDialog(app.frame, "Replace the " + bounds.volume() + " selected blocks with air?",
                "Delete Blocks", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) {
            World.Dimension dimension = app.dimension;
            editBlocks("Deleting blocks…", bounds,
                    () -> BlockTools.fill(dimension, bounds, BlockState.AIR, null, app.pool));
        }
    }

    private void editBlocks(String label, BlockBounds bounds, Callable<Long> operation) {
        World.Dimension dimension = app.dimension;
        app.mutate(label, () -> World.paths(dimension, bounds.chunks(), BlockTools.STORES, true),
                app.map.copySelection(), operation, changed -> changed + (changed == 1 ? " block changed" : " blocks changed"));
    }

    private void copy(boolean cut) {
        BlockBounds bounds = app.map.area();
        World.Dimension dimension = app.dimension;
        app.work("Copying blocks…", () -> BlockTools.copy(dimension, bounds, app.pool), result -> {
            clipboard = result;
            app.message.setText("Copied " + bounds.volume() + " blocks");
            if (cut) {
                app.mutate("Cutting selection…",
                        () -> World.paths(dimension, bounds.chunks(), BlockTools.TRANSFER_STORES, true),
                        app.map.copySelection(), () -> BlockTools.fill(dimension, bounds, BlockState.AIR, null, app.pool)
                                + EntityFiles.erase(dimension, bounds, app.pool),
                        changed -> changed + (changed == 1 ? " change applied" : " changes applied"));
            }
        }, app::showFailure);
    }

    private void transformClipboard(boolean rotate) {
        BlockTools.Clipboard content = clipboard;
        app.work("Transforming clipboard…", () -> rotate ? StructureTransform.rotate(content) : StructureTransform.mirror(content),
                result -> {
                    clipboard = result;
                    app.message.setText(rotate ? "Clipboard rotated 90° clockwise" : "Clipboard mirrored east–west");
                }, app::showFailure);
    }

    private void preview3D() {
        BlockBounds bounds = app.map.area();
        if (bounds.volume() > SelectionPreview.MAX_VOLUME) {
            throw new IllegalArgumentException("Choose up to " + SelectionPreview.MAX_VOLUME + " blocks to preview in 3D.");
        }
        World.Dimension dimension = app.dimension;
        MinecraftTextures textures = app.textures;
        app.work("Building 3D preview…", () -> SelectionPreview.mesh(BlockTools.copy(dimension, bounds, app.pool), textures),
                mesh -> {
                    var panel = new JPanel(new BorderLayout());
                    panel.add(new SelectionPreview(mesh), BorderLayout.CENTER);
                    panel.add(new JLabel("Drag to orbit  •  Scroll to zoom"), BorderLayout.SOUTH);
                    JOptionPane.showMessageDialog(app.frame, panel, "3D Selection Preview", JOptionPane.PLAIN_MESSAGE);
                    app.message.setText("Previewed selection");
                }, app::showFailure);
    }

    private void cloneOrMove(boolean move) {
        BlockBounds bounds = app.map.area();
        World.Dimension dimension = app.dimension;
        app.work("Reading selection…", () -> BlockTools.copy(dimension, bounds, app.pool),
                result -> place(result, move ? bounds : null), app::showFailure);
    }

    private void place(BlockTools.Clipboard content, BlockBounds moving) {
        String title = moving != null ? "Move Blocks" : "Place Blocks";
        WorldLocations.Location target = askLocation(title, "Enter the minimum X, Y and Z of the destination.");
        if (target == null) {
            return;
        }
        BlockBounds destination = content.at(target.x(), target.y(), target.z());
        boolean air = moving != null || JOptionPane.showConfirmDialog(app.frame,
                "Include air blocks when placing the selection?", title, JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
        World.Dimension dimension = app.dimension;
        app.mutate(moving == null ? "Placing blocks…" : "Moving blocks…", () -> {
            Collection<Path> paths = new LinkedHashSet<>(World.paths(dimension, destination.chunks(), BlockTools.TRANSFER_STORES, true));
            if (moving != null) {
                paths.addAll(World.paths(dimension, moving.chunks(), BlockTools.TRANSFER_STORES, true));
            }
            return paths;
        }, app.map.copySelection(), () -> {
            long erased = moving == null ? 0 : BlockTools.fill(dimension, moving, BlockState.AIR, null, app.pool)
                    + EntityFiles.erase(dimension, moving, app.pool);
            long placed = BlockTools.paste(dimension, content, destination, air, moving == null, app.pool);
            return erased + placed;
        }, changed -> changed + (changed == 1 ? " change applied" : " changes applied"));
    }

    private void inspect() {
        var where = askLocation("Inspect Block", "Enter a block position in " + app.dimension + ".");
        if (where == null) {
            return;
        }
        World.Dimension dimension = app.dimension;
        app.work("Reading block…", () -> BlockTools.inspect(dimension, where.x(), where.y(), where.z()), result -> {
            String payload = WorldLocations.describe(result.blockEntity());
            app.showDetails("Block at " + where.x() + ", " + where.y() + ", " + where.z(),
                    payload.isEmpty() ? List.of(result.state().toString()) : List.of(result.state().toString(), "", payload));
            app.message.setText(result.state().toString());
        }, app::showFailure);
    }

    private void analyze() {
        BlockBounds bounds = app.map.area();
        World.Dimension dimension = app.dimension;
        app.work("Counting blocks and entities…", () -> BlockTools.analyze(dimension, bounds, app.pool),
                this::showAnalysis, app::showFailure);
    }

    private void showAnalysis(BlockTools.Analysis analysis) {
        var model = new DefaultTableModel(new Object[]{"Type", "ID", "Count"}, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
            @Override public Class<?> getColumnClass(int column) { return column == 2 ? Long.class : String.class; }
        };
        addCounts(model, "Block", analysis.blocks());
        addCounts(model, "Entity", analysis.entities());
        var results = new JTable(model);
        results.setAutoCreateRowSorter(true);
        var pane = new JScrollPane(results);
        pane.setPreferredSize(new Dimension(550, 350));
        String[] options = {"Close", "Export CSV…"};
        if (JOptionPane.showOptionDialog(app.frame, pane, "Selection Analysis", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]) == 1) {
            Path path = saveFile("Export CSV", "Counts (*.csv)", "csv");
            if (path != null) {
                var csv = new StringBuilder("Type,ID,Count\n");
                for (int row = 0; row < model.getRowCount(); row++) {
                    csv.append(model.getValueAt(row, 0)).append(',')
                            .append(csvCell(model.getValueAt(row, 1).toString())).append(',')
                            .append(model.getValueAt(row, 2)).append('\n');
                }
                app.work("Exporting counts…", () -> Files.writeString(path, csv),
                        result -> app.message.setText("Exported " + result.getFileName()), app::showFailure);
            }
        } else {
            app.message.setText("Analyzed selection");
        }
    }

    private static void addCounts(DefaultTableModel model, String kind, Map<String, Long> counts) {
        counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>, Long>comparing(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .forEach(entry -> model.addRow(new Object[]{kind, entry.getKey(), entry.getValue()}));
    }

    private static String csvCell(String value) {
        if (!value.isEmpty() && "=+@-".indexOf(value.charAt(0)) >= 0) {
            value = "'" + value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private void goTo() {
        String[] result = form("Go to Coordinates", "Enter X and Z in blocks.",
                new String[]{"X", "Z"}, values(app.map.centerBlockX(), app.map.centerBlockZ()));
        if (result != null) {
            app.map.goTo(horizontal(result[0]), horizontal(result[1]));
        }
    }

    private void slice() {
        var result = form("View at Y", "Show the highest block in each column at or below this level.",
                new String[]{"Y"}, values(app.map.slice() == null ? 64 : app.map.slice()));
        if (result != null) {
            int y = vertical(result[0]);
            app.map.setSlice(y);
            app.message.setText("Showing blocks at or below Y " + y);
            update(true);
        }
    }

    private void chooseTextures() {
        Path path = openFile("Choose Minecraft Client JAR", "Minecraft client (*.jar)", "jar");
        if (path != null) {
            app.work("Loading block textures…", () -> MinecraftTextures.load(path), result -> {
                app.useTextures(result, true);
                app.message.setText("Textures from " + result.source().getFileName());
            }, app::showFailure);
        }
    }

    private void autoTextures() {
        Path world = app.world.root;
        app.work("Finding the installed Minecraft version…", () -> MinecraftTextures.detect(world), result -> {
            app.useTextures(result, false);
            app.message.setText(result.source() == null ? "Matching installed client unavailable"
                    : "Textures from " + result.source().getFileName());
        }, app::showFailure);
    }

    private void textureSource() {
        Path path = app.textures.source();
        JOptionPane.showMessageDialog(app.frame, path == null
                        ? "The map is using built-in colors. Choose a Minecraft client JAR to load textures."
                        : path.toString(),
                "Texture Source", JOptionPane.INFORMATION_MESSAGE);
    }

    private void importStructure() {
        Path path = openFile("Import Structure", "Sponge schematics and Minecraft structures", "schem", "nbt");
        if (path != null) {
            app.work("Importing structure…", () -> StructureFiles.read(path), result -> {
                clipboard = result;
                app.message.setText("Imported " + path.getFileName() + " to the clipboard");
            }, app::showFailure);
        }
    }

    private void exportStructure() {
        BlockBounds bounds = app.map.area();
        Path path = saveFile("Export Structure", "Sponge (*.schem) or Minecraft structure (*.nbt)", "schem", "nbt");
        if (path != null) {
            World.Dimension dimension = app.dimension;
            app.work("Exporting structure…", () -> {
                var content = BlockTools.copy(dimension, bounds, app.pool);
                StructureFiles.write(path, content);
                return path;
            }, result -> app.message.setText("Exported " + result.getFileName()), app::showFailure);
        }
    }

    private void cleanup() {
        World world = app.world;
        app.work("Scanning world for cleanup…", () -> WorldCleanup.scan(world.root, world.dimensions), scan -> {
            app.message.setText("Cleanup scan complete");
            var selected = new CleanupDialog(app.frame, world.root, scan).show(app);
            if (!selected.isEmpty()) {
                app.mutate("Cleaning world…", app.map.copySelection(), () -> WorldCleanup.apply(world, selected),
                        count -> count + " files removed");
            }
        }, app::showFailure);
    }

    private void savedMaps() {
        Path root = app.world.root;
        app.work("Loading saved maps…", () -> SavedMaps.list(root), maps -> {
            if (maps.isEmpty()) {
                app.message.setText("No saved maps");
                JOptionPane.showMessageDialog(app.frame, "This world has no saved maps.", "Saved Maps",
                        JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            var selected = new SavedMapsDialog(app.frame, maps).show();
            if (selected.isEmpty()) {
                app.message.setText(maps.size() + " saved maps");
                return;
            }
            app.mutate("Deleting saved maps…", app.map.copySelection(), () -> SavedMaps.delete(root, selected),
                    count -> count + (count == 1 ? " saved map deleted" : " saved maps deleted"));
        }, app::showFailure);
    }

    private void generationSettings() {
        Path root = app.world.root;
        app.work("Reading world generation settings…", () -> WorldGeneration.open(root), opened -> {
            var edited = WorldGenerationDialog.show(app.frame, opened);
            if (edited == null || edited.equals(opened.settings())) {
                app.message.setText("World generation settings unchanged");
                return;
            }
            app.mutate("Saving world generation settings…", () -> List.of(opened.source()), app.map.copySelection(),
                    () -> WorldGeneration.save(opened, edited), ignored -> "World generation settings saved");
        }, app::showFailure);
    }

    private void goToSpawn() {
        Path root = app.world.root;
        app.work("Reading spawn location…", () -> WorldLocations.spawn(root), value -> {
            app.goTo(value);
            app.message.setText("Spawn Y " + value.y());
        }, app::showFailure);
    }

    private void setSpawn() {
        var where = askLocation("Set World Spawn", "Set the world spawn in " + app.dimension + ".");
        if (where != null) {
            Path root = app.world.root;
            app.mutate("Updating spawn…", () -> List.of(root.resolve("level.dat")), app.map.copySelection(), () -> {
                WorldLocations.setSpawn(root, where);
                return 1L;
            }, ignored -> "World spawn updated");
        }
    }

    private void movePlayer() {
        Path root = app.world.root;
        app.work("Reading saved players…", () -> WorldLocations.players(root), players -> {
            if (players.isEmpty()) {
                app.message.setText("No saved players");
                return;
            }
            var choice = new JComboBox<>(players.toArray(WorldLocations.Player[]::new));
            if (JOptionPane.showConfirmDialog(app.frame, choice, "Choose Saved Player",
                    JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION
                    || !(choice.getSelectedItem() instanceof WorldLocations.Player player)) {
                return;
            }
            var where = askLocation("Move Saved Player", "Set the player's position in " + app.dimension + ".");
            if (where != null) {
                app.mutate("Moving player…", () -> List.of(player.path()), app.map.copySelection(), () -> {
                    WorldLocations.move(player, where);
                    return 1L;
                }, ignored -> "Saved player moved");
            } else {
                app.message.setText("Player position unchanged");
            }
        }, app::showFailure);
    }

    private WorldLocations.Location askLocation(String title, String description) {
        BlockBounds bounds = app.map.area();
        int x = bounds == null ? app.map.centerBlockX() : bounds.minX();
        int z = bounds == null ? app.map.centerBlockZ() : bounds.minZ();
        int y = bounds == null ? app.map.slice() == null ? 64 : app.map.slice() : bounds.minY();
        String[] fields = form(title, description, new String[]{"X", "Y", "Z"}, values(x, y, z));
        return fields == null ? null : new WorldLocations.Location(app.dimension.id(),
                horizontal(fields[0]), vertical(fields[1]), horizontal(fields[2]));
    }

    private String[] form(String title, String description, String[] labels, String[] defaults) {
        var rows = new JPanel(new GridLayout(labels.length, 2, 6, 6));
        var fields = new JTextField[labels.length];
        for (int i = 0; i < fields.length; i++) {
            var label = new JLabel(labels[i]);
            rows.add(label);
            fields[i] = new JTextField(defaults[i], 22);
            label.setLabelFor(fields[i]);
            rows.add(fields[i]);
        }
        var panel = new JPanel(new BorderLayout(0, 12));
        panel.add(new JLabel(description), BorderLayout.NORTH);
        panel.add(rows, BorderLayout.CENTER);
        if (JOptionPane.showConfirmDialog(app.frame, panel, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return null;
        }
        var values = new String[fields.length];
        for (int i = 0; i < fields.length; i++) {
            values[i] = fields[i].getText().strip();
        }
        return values;
    }

    private Path openFile(String title, String description, String... extensions) {
        var picker = chooser(title, description, extensions);
        return picker.showOpenDialog(app.frame) == JFileChooser.APPROVE_OPTION ? picker.getSelectedFile().toPath() : null;
    }

    private Path saveFile(String title, String description, String... extensions) {
        var picker = chooser(title, description, extensions);
        if (picker.showSaveDialog(app.frame) != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        Path path = picker.getSelectedFile().toPath();
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (java.util.Arrays.stream(extensions).noneMatch(extension -> name.endsWith("." + extension))) {
            path = path.resolveSibling(path.getFileName() + "." + extensions[0]);
        }
        if (Files.exists(path) && JOptionPane.showConfirmDialog(app.frame, "Replace " + path.getFileName() + "?",
                title, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
            return null;
        }
        return path;
    }

    private JFileChooser chooser(String title, String description, String... extensions) {
        var picker = new JFileChooser();
        picker.setDialogTitle(title);
        picker.setFileFilter(new FileNameExtensionFilter(description, extensions));
        if (extensions[0].equals("jar")) {
            Path versions = MinecraftTextures.minecraftDirectory().resolve("versions");
            if (Files.isDirectory(versions)) {
                picker.setCurrentDirectory(versions.toFile());
            }
        }
        return picker;
    }

    private static String[] values(int... fields) {
        return java.util.Arrays.stream(fields).mapToObj(String::valueOf).toArray(String[]::new);
    }

    private static int integer(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a whole number for each coordinate.");
        }
    }

    private static int horizontal(String text) {
        int value = integer(text);
        if (value < -30_000_000 || value >= 30_000_000) {
            throw new IllegalArgumentException("X and Z must fall within the Minecraft world border.");
        }
        return value;
    }

    private static int vertical(String text) {
        int value = integer(text);
        if (value < -2032 || value > 2031) {
            throw new IllegalArgumentException("Y must fall within the supported build heights.");
        }
        return value;
    }
}
