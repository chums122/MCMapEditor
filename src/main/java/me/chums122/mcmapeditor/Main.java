package me.chums122.mcmapeditor;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToolBar;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class Main {
    private static final int WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors(), 2, 12);

    private record Opened(World world, World.Dimension dimension, World.Index index, MinecraftTextures textures) {}
    private record Refreshed(World.Index index, IOException error) {}
    private record Mutated(long count, EditBackup backup, Refreshed refreshed) {}

    final ExecutorService pool = Executors.newFixedThreadPool(WORKERS,
            Thread.ofPlatform().daemon().name("map-worker-", 1).factory());
    final JFrame frame = new JFrame("MC Map Editor");
    private final JButton open = new JButton("Open World…");
    private final JComboBox<World.Dimension> dimensions = new JComboBox<>();
    private final JButton fit = new JButton("Fit Map");
    private final JButton clear = new JButton("Clear Selection");
    private final JButton delete = new JButton("Delete Selected…");
    final JLabel message = new JLabel("Choose a world folder containing level.dat.");
    private final JLabel coordinates = new JLabel(" ");
    private final JLabel selected = new JLabel("0 selected");
    final MapCanvas map = new MapCanvas(pool, WORKERS, this::mapStatus);

    final JToggleButton blocks = new JToggleButton("Block Selection");
    private final JLabel help = new JLabel();
    private final EditorTools tools = new EditorTools(this);

    World world;
    World.Dimension dimension;
    MinecraftTextures textures = MinecraftTextures.NONE;
    boolean manualTextures;
    EditBackup history;
    EditBackup redoHistory;
    private boolean busy;
    private boolean changingDimensions;

    private Main() {
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                if (!busy) {
                    map.setBusy(true);
                    discardHistory();
                    closeWorld(world);
                    pool.shutdownNow();
                    frame.dispose();
                }
            }
        });

        var toolbar = new JToolBar();
        toolbar.setFloatable(false);
        toolbar.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        toolbar.add(open);
        toolbar.addSeparator();
        JLabel dimensionLabel = new JLabel("Dimension ");
        dimensionLabel.setLabelFor(dimensions);
        toolbar.add(dimensionLabel);
        dimensions.setMaximumSize(new Dimension(240, dimensions.getPreferredSize().height));
        toolbar.add(dimensions);
        toolbar.addSeparator();
        toolbar.add(fit);
        toolbar.add(clear);
        toolbar.add(delete);
        toolbar.addSeparator();
        toolbar.add(blocks);

        var footer = new JPanel(new BorderLayout(12, 0));
        footer.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 12));
        footer.add(message, BorderLayout.CENTER);
        var indicators = new JPanel(new FlowLayout(FlowLayout.RIGHT, 16, 0));
        indicators.add(coordinates);
        indicators.add(selected);
        footer.add(indicators, BorderLayout.EAST);

        updateHelp();
        blocks.addActionListener(event -> {
            map.setBrush(null);
            map.setBlockMode(blocks.isSelected());
            updateHelp();
        });
        help.setBorder(BorderFactory.createEmptyBorder(5, 12, 7, 12));
        var content = new JPanel(new BorderLayout());
        content.add(help, BorderLayout.NORTH);
        content.add(map, BorderLayout.CENTER);

        frame.setJMenuBar(tools.menu());
        frame.add(toolbar, BorderLayout.NORTH);
        frame.add(content, BorderLayout.CENTER);
        frame.add(footer, BorderLayout.SOUTH);
        frame.setMinimumSize(new Dimension(730, 440));
        frame.setSize(1150, 780);
        frame.setLocationByPlatform(true);

        open.addActionListener(event -> chooseWorld());
        dimensions.addActionListener(event -> {
            if (!changingDimensions && !busy && dimensions.getSelectedItem() instanceof World.Dimension next
                    && !next.equals(dimension)) {
                loadDimension(next);
            }
        });
        fit.addActionListener(event -> map.fit());
        clear.addActionListener(event -> map.clearSelection());
        delete.addActionListener(event -> deleteSelected());
        frame.getRootPane().registerKeyboardAction(event -> {
            if (!busy && blocks.isSelected() && map.area() != null) {
                tools.erase();
            } else if (delete.isEnabled()) {
                deleteSelected();
            }
        }, KeyStroke.getKeyStroke("DELETE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        frame.getRootPane().registerKeyboardAction(event -> {
            if (!busy && map.isBrushActive()) {
                map.setBrush(null);
                updateHelp();
            } else if (clear.isEnabled()) {
                map.clearSelection();
            }
        }, KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);

        updateControls();
        frame.setVisible(true);
    }

    public static void main(String[] args) {
        if (args.length > 1) {
            System.err.println("Usage: java -jar mcmapeditor.jar [world-folder]");
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException ignored) {
                // Swing's cross-platform look and feel is available as a fallback.
            }
            var editor = new Main();
            if (args.length == 1) {
                editor.openWorld(Path.of(args[0]));
            }
        });
    }

    private void chooseWorld() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("Open Minecraft World");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (world != null) {
            chooser.setCurrentDirectory(world.root.getParent().toFile());
        }
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            openWorld(chooser.getSelectedFile().toPath());
        }
    }

    private void openWorld(Path path) {
        Path current = world == null ? null : world.root;
        World.Dimension currentDimension = dimension;
        var currentSelection = map.copySelection();
        boolean autoTextures = !manualTextures;
        work("Indexing world…", () -> {
            Path resolved = path.toRealPath();
            if (resolved.equals(current)) {
                return new Opened(null, currentDimension, World.index(currentDimension, pool), null);
            }
            World next = World.open(resolved);
            try {
                World.Dimension first = next.dimensions.getFirst();
                return new Opened(next, first, World.index(first, pool),
                        autoTextures ? MinecraftTextures.detect(next.root) : null);
            } catch (Exception e) {
                try {
                    next.close();
                } catch (IOException close) {
                    e.addSuppressed(close);
                }
                throw e;
            }
        }, result -> {
            if (result.world == null) {
                showIndex(currentDimension, result.index, false, currentSelection);
                return;
            }
            discardHistory();
            closeWorld(world);
            world = result.world;
            if (result.textures != null) {
                useTextures(result.textures, false);
            }
            changingDimensions = true;
            try {
                dimensions.setModel(new DefaultComboBoxModel<>(world.dimensions.toArray(World.Dimension[]::new)));
            } finally {
                changingDimensions = false;
            }
            frame.setTitle("MC Map Editor — " + world.root.getFileName());
            showIndex(result.dimension, result.index, true, Map.of());
        }, this::showFailure);
    }

    void goTo(WorldLocations.Location location) {
        World.Dimension target = world.dimensions.stream().filter(value -> value.id().equals(location.dimension()))
                .findFirst().orElse(dimension);
        if (target.equals(dimension)) {
            map.goTo(location.x(), location.z());
            return;
        }
        work("Opening " + target + "…", () -> World.index(target, pool), index -> {
            changingDimensions = true;
            try {
                dimensions.setSelectedItem(target);
            } finally {
                changingDimensions = false;
            }
            showIndex(target, index, true, Map.of());
            map.goTo(location.x(), location.z());
        }, this::showFailure);
    }

    private void loadDimension(World.Dimension next) {
        work("Indexing " + next + "…", () -> World.index(next, pool),
                index -> showIndex(next, index, true, Map.of()), error -> {
                    changingDimensions = true;
                    try {
                        dimensions.setSelectedItem(dimension);
                    } finally {
                        changingDimensions = false;
                    }
                    showFailure(error);
                });
    }

    private void showIndex(World.Dimension next, World.Index index, boolean resetView,
                           Map<RegionFile.Position, BitSet> retained) {
        dimension = next;
        map.show(dimension, index, resetView, retained);
        updateHelp();
        message.setText(index.regions().isEmpty() ? "No saved chunks" : dimension.toString());
        if (!index.errors().isEmpty()) {
            showDetails("Some regions could not be indexed", index.errors());
        }
    }

    void enableBlockSelection() {
        blocks.setSelected(true);
        map.setBlockMode(true);
        updateHelp();
    }

    void updateHelp() {
        if (map.isBrushActive()) {
            help.setText("Click or drag to use the brush  •  Esc stops brushing  •  Right-drag to pan");
            return;
        }
        help.setText(blocks.isSelected()
                ? "Drag to select blocks  •  Set the Y range in Edit → Block Bounds  •  Right-drag to pan  •  Scroll to zoom"
                : "Click to toggle chunks  •  Drag to select  •  Shift-drag to remove  •  Right-drag to pan  •  Scroll to zoom");
    }

    private void deleteSelected() {
        if (!busy && map.selectionSize() > 0) {
            deleteChunks(map.copySelection(), false, World.CHUNK_STORES);
        }
    }

    void deleteChunks(Map<RegionFile.Position, BitSet> selection, boolean prune, List<String> stores) {
        int count = selection.values().stream().mapToInt(BitSet::cardinality).sum();
        if (busy || count == 0) {
            return;
        }
        boolean terrain = stores.contains("region");
        String title = terrain ? prune ? "Prune Outside Selection" : "Delete Chunks" : "Delete Entities";
        String text = terrain
                ? "Delete " + count + (count == 1 ? " chunk" : " chunks") + " from " + dimension
                + (prune ? " outside the current selection?" : "?")
                + "\nMinecraft can regenerate the terrain when you revisit."
                : "Delete all saved entities in " + count + (count == 1 ? " chunk?" : " chunks?");
        String[] choices = {"Cancel", terrain ? "Delete Chunks" : "Delete Entities"};
        if (JOptionPane.showOptionDialog(frame, text, title, JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, choices, choices[0]) != 1) {
            return;
        }
        World.Dimension target = dimension;
        mutate(terrain ? "Deleting chunks…" : "Deleting entities…", () -> World.paths(target, selection, stores, false),
                prune || !terrain ? map.copySelection() : Map.of(), () -> {
                    World.Edit edit = World.delete(target, selection, pool, stores);
                    if (!edit.errors().isEmpty()) {
                        throw new IOException(String.join("\n", edit.errors()));
                    }
                    return (long) edit.deleted();
                }, changed -> terrain ? changed + (changed == 1 ? " chunk deleted" : " chunks deleted")
                        : "Deleted saved entities in " + changed + (changed == 1 ? " chunk" : " chunks"));
    }

    void useTextures(MinecraftTextures loaded, boolean manual) {
        textures = loaded;
        manualTextures = manual;
        map.setTextures(loaded);
    }

    void mutate(String label, Supplier<? extends Collection<Path>> paths, Map<RegionFile.Position, BitSet> selection,
                Callable<Long> operation, java.util.function.LongFunction<String> resultLabel) {
        Path root = world.root;
        World.Dimension target = dimension;
        EditBackup previous = history;
        EditBackup previousRedo = redoHistory;
        work(label, () -> {
            EditBackup backup = EditBackup.capture(root, paths.get());
            long count;
            try {
                count = operation.call();
            } catch (Exception error) {
                try {
                    backup.restore();
                    backup.discard();
                } catch (IOException restore) {
                    restore.addSuppressed(error);
                    throw restore;
                }
                throw error;
            }
            if (count == 0) {
                backup.discard();
                return new Mutated(0, previous, null);
            }
            if (previous != null) {
                previous.discard();
            }
            if (previousRedo != null) {
                previousRedo.discard();
            }
            return new Mutated(count, backup, changesMap(backup.files()) ? refresh(target) : null);
        }, result -> {
            history = result.backup;
            if (result.count != 0) {
                redoHistory = null;
            }
            applyRefresh(target, result.refreshed, selection);
            message.setText(resultLabel.apply(result.count));
        }, this::showFailure);
    }

    private record Replayed(EditBackup inverse, Refreshed refreshed) {}

    void replayEdit(boolean redo) {
        EditBackup backup = redo ? redoHistory : history;
        if (backup == null) {
            return;
        }
        Path root = world.root;
        World.Dimension target = dimension;
        work(redo ? "Reapplying edit…" : "Restoring previous edit…", () -> {
            EditBackup inverse = EditBackup.capture(root, backup.files());
            try {
                backup.restore();
            } catch (IOException error) {
                inverse.restore();
                inverse.discard();
                throw error;
            }
            backup.discard();
            return new Replayed(inverse, changesMap(inverse.files()) ? refresh(target) : null);
        }, result -> {
            history = redo ? result.inverse : null;
            redoHistory = redo ? null : result.inverse;
            applyRefresh(target, result.refreshed, Map.of());
            message.setText(redo ? "Last edit redone" : "Last edit undone");
        }, this::showFailure);
    }

    private static boolean changesMap(Collection<Path> files) {
        return files.stream().map(path -> path.getFileName().toString())
                .anyMatch(name -> name.endsWith(".mca") || name.endsWith(".mcc"));
    }

    private Refreshed refresh(World.Dimension target) {
        try {
            return new Refreshed(World.index(target, pool), null);
        } catch (IOException e) {
            return new Refreshed(null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Refreshed(null, new IOException("Map refresh interrupted", e));
        }
    }

    private void applyRefresh(World.Dimension target, Refreshed refreshed, Map<RegionFile.Position, BitSet> selection) {
        if (refreshed == null) {
            return;
        }
        if (refreshed.index != null) {
            showIndex(target, refreshed.index, false, selection);
        } else {
            map.show(target, new World.Index(Map.of(), List.of()), false, selection);
            showDetails("Map refresh failed. Open the world again to reload.", List.of(refreshed.error.toString()));
        }
    }

    private void discardHistory() {
        if (history != null) {
            history.discard();
            history = null;
        }
        if (redoHistory != null) {
            redoHistory.discard();
            redoHistory = null;
        }
    }

    <T> void work(String label, Callable<T> job, Consumer<T> success, Consumer<Throwable> failure) {
        message.setText(label);
        busy = true;
        map.setBusy(true);
        updateControls();
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return job.call();
            }

            @Override
            protected void done() {
                busy = false;
                map.setBusy(false);
                updateControls();
                try {
                    success.accept(get());
                } catch (ExecutionException e) {
                    failure.accept(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    failure.accept(e);
                } catch (IllegalArgumentException | ArithmeticException e) {
                    failure.accept(e);
                } finally {
                    updateControls();
                }
            }
        }.execute();
    }

    private void mapStatus(int count, String position) {
        BlockBounds area = map.area();
        selected.setText(area == null ? count + " chunks selected"
                : count + " chunks • " + area.volume() + " blocks, Y " + area.minY() + "–" + area.maxY());
        coordinates.setText(position);
        updateControls();
    }

    private void updateControls() {
        boolean editable = !busy && dimension != null;
        boolean hasSelection = editable && map.selectionSize() != 0;
        open.setEnabled(!busy);
        dimensions.setEnabled(!busy && world != null && world.dimensions.size() > 1);
        fit.setEnabled(editable);
        blocks.setEnabled(editable);
        clear.setEnabled(hasSelection || editable && map.area() != null);
        delete.setEnabled(hasSelection);
        tools.update(!busy);
    }

    void showFailure(Throwable error) {
        message.setText("Operation failed");
        showDetails("Operation failed", List.of(error.getMessage() == null ? error.toString() : error.getMessage()));
    }

    void showDetails(String title, List<String> details) {
        var area = new JTextArea(String.join("\n", details), Math.min(8, details.size() + 1), 58);
        area.setEditable(false);
        area.setCaretPosition(0);
        JOptionPane.showMessageDialog(frame, new JScrollPane(area), title, JOptionPane.WARNING_MESSAGE);
    }

    private void closeWorld(World previous) {
        if (previous != null) {
            try {
                previous.close();
            } catch (IOException e) {
                System.err.println("Could not release the world lock: " + e);
            }
        }
    }
}
