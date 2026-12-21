package me.chums122.mcmapeditor;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

final class ChunkGenerationDialog {
    record Options(int version, WorldGeneration.Settings settings, WorldGeneration.Catalog catalog,
                   List<MinecraftGenerator.Installation> installations, String discoveryError) {}

    record Request(BlockBounds area, WorldGeneration.Flat flat, MinecraftGenerator.Installation installation,
                   WorldGeneration.NoisePreset preset, long seed, boolean structures) {}

    private final JTextField[] bounds = {new JTextField(7), new JTextField(7), new JTextField(7), new JTextField(7)};
    private final JLabel summary = new JLabel();
    private final JLabel coordinates = new JLabel(" ");
    private final MapCanvas map;
    private final JButton generate = new JButton("Generate");
    private BlockBounds area;
    private boolean updating;
    private Request result;

    static Options load(Path root) throws IOException {
        int version = WorldLocations.dataVersion(root);
        WorldGeneration.Settings settings = null;
        WorldGeneration.Catalog catalog;
        try {
            var opened = WorldGeneration.open(root);
            settings = opened.settings();
            catalog = opened.catalog();
        } catch (IOException e) {
            // Manual layers are also useful for saves without readable generator metadata.
            catalog = WorldGeneration.catalog(MinecraftTextures.installedClient(
                    Nbt.readGzip(root.resolve("level.dat")).data().compound("Data")));
        }
        try {
            return new Options(version, settings, catalog, MinecraftGenerator.installed(version), null);
        } catch (IOException | java.io.UncheckedIOException | SecurityException e) {
            return new Options(version, settings, catalog, List.of(), "Could not read installed Minecraft versions.");
        }
    }

    ChunkGenerationDialog(MapCanvas source) {
        map = source.generationMap(this::select, coordinates::setText);
        for (var field : bounds) {
            field.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { refresh(); }
                public void removeUpdate(DocumentEvent e) { refresh(); }
                public void changedUpdate(DocumentEvent e) { refresh(); }
            });
        }
        var selected = source.area();
        if (selected == null) {
            int x = source.centerBlockX() >> 4, z = source.centerBlockZ() >> 4;
            select(new MapCanvas.Box(x, z, x, z));
        } else {
            select(new MapCanvas.Box(selected.minX() >> 4, selected.minZ() >> 4,
                    selected.maxX() >> 4, selected.maxZ() >> 4));
        }
    }

    private void select(MapCanvas.Box selected) {
        updating = true;
        int[] values = {selected.minX(), selected.minZ(), selected.maxX(), selected.maxZ()};
        for (int i = 0; i < values.length; i++) bounds[i].setText(Integer.toString(values[i]));
        updating = false;
        refresh();
    }

    private int block(int index) {
        return Math.multiplyExact(Integer.parseInt(bounds[index].getText().strip()), 16);
    }

    private void refresh() {
        if (updating) return;
        area = null;
        generate.setEnabled(false);
        try {
            int x = block(0), z = block(1), lastX = block(2), lastZ = block(3);
            if (x <= lastX && z <= lastZ && ((lastX - (long) x) / 16 + 1) * ((lastZ - (long) z) / 16 + 1) > 1024) {
                summary.setText("Select up to 1,024 chunks");
                map.setArea(null);
                return;
            }
            area = new BlockBounds(x, 0, z, lastX + 15, 0, lastZ + 15);
            int count = ChunkGeneration.count(area);
            int missing = map.missingCount(area);
            summary.setText(missing + " missing · " + (count - missing) + " existing skipped");
            generate.setEnabled(missing > 0);
        } catch (IllegalArgumentException | ArithmeticException e) {
            summary.setText("Enter a valid chunk rectangle");
        }
        map.setArea(area);
    }

    Request show(Main app, Options options) {
        boolean overworld = app.dimension.id().equals("minecraft:overworld");
        var settings = options.settings;
        var current = settings == null ? null : settings.terrain();
        var initial = current instanceof WorldGeneration.Flat flat && overworld ? flat : WorldGeneration.CLASSIC;
        var layers = new SuperflatPanel(initial, options.catalog, false, overworld);
        var versions = new JComboBox<>(options.installations.toArray(MinecraftGenerator.Installation[]::new));
        var preset = new JComboBox<>(WorldGeneration.NoisePreset.values());
        if (current instanceof WorldGeneration.Noise noise) preset.setSelectedItem(noise.preset());
        var seed = new JTextField(settings == null ? "" : Long.toString(settings.seed()));
        var structures = new JCheckBox("Generate structures", settings == null || settings.structures());
        var vanilla = new JPanel(new GridLayout(0, 1, 0, 4));
        vanilla.add(new JLabel("Installed version · compatible with save"));
        vanilla.add(versions);
        vanilla.add(new JLabel("Terrain preset"));
        vanilla.add(preset);
        vanilla.add(new JLabel("Seed"));
        vanilla.add(seed);
        vanilla.add(structures);
        vanilla.add(new JLabel("Vanilla terrain only · no server plugins or packs"));

        var layout = new CardLayout();
        var cards = new JPanel(layout);
        var mode = new JComboBox<String>();
        mode.addItem("Superflat");
        cards.add(layers, "Superflat");
        if (overworld && versions.getItemCount() > 0) {
            mode.addItem("Installed Minecraft");
            var wrapper = new JPanel(new BorderLayout());
            wrapper.add(vanilla, BorderLayout.NORTH);
            cards.add(wrapper, "Installed Minecraft");
        } else {
            mode.setEnabled(false);
        }
        mode.addActionListener(e -> layout.show(cards, (String) mode.getSelectedItem()));
        if (current instanceof WorldGeneration.Noise && mode.isEnabled()) mode.setSelectedIndex(1);

        var fields = new JPanel(new GridLayout(2, 4, 5, 5));
        for (String label : List.of("Min X", "Min Z", "Max X", "Max Z")) fields.add(new JLabel(label));
        for (var field : bounds) fields.add(field);
        fields.setBorder(BorderFactory.createTitledBorder("Chunk coordinates · inclusive"));
        var controls = new JPanel(new BorderLayout(0, 8));
        controls.add(fields, BorderLayout.NORTH);
        var generator = new JPanel(new BorderLayout(0, 6));
        generator.add(mode, BorderLayout.NORTH);
        generator.add(cards, BorderLayout.CENTER);
        controls.add(generator, BorderLayout.CENTER);
        controls.add(new JLabel(!overworld ? "Installed generation requires the Overworld."
                : options.discoveryError != null ? options.discoveryError
                : versions.getItemCount() == 0 ? "No compatible Minecraft 26.1–26.3 install found."
                : "World generation settings stay unchanged."), BorderLayout.SOUTH);

        var preview = new JPanel(new BorderLayout(0, 6));
        preview.add(new JLabel("Drag to select chunks · Right-drag to pan · Scroll to zoom"), BorderLayout.NORTH);
        map.setPreferredSize(new Dimension(540, 420));
        preview.add(map, BorderLayout.CENTER);
        var status = new JPanel(new BorderLayout());
        status.add(summary, BorderLayout.WEST);
        status.add(coordinates, BorderLayout.EAST);
        preview.add(status, BorderLayout.SOUTH);
        var content = new JPanel(new BorderLayout(14, 10));
        content.setBorder(BorderFactory.createEmptyBorder(14, 14, 12, 14));
        content.add(preview, BorderLayout.CENTER);
        content.add(controls, BorderLayout.EAST);
        var dialog = new JDialog(app.frame, "Generate Chunks — " + app.dimension, true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT));
        var cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        buttons.add(cancel);
        buttons.add(generate);
        content.add(buttons, BorderLayout.SOUTH);
        generate.addActionListener(e -> {
            try {
                if (mode.getSelectedIndex() == 0) {
                    var flat = layers.value();
                    WorldGeneration.validateTerrain(initial, flat, options.catalog);
                    int max = overworld ? 384 : 256;
                    long height = flat.layers().stream().mapToLong(WorldGeneration.Layer::height).sum();
                    if (height < 1 || height > max) throw new IllegalArgumentException("Use 1 to " + max + " blocks.");
                    if (!layers.confirmBlocks(dialog, flat)) return;
                    result = new Request(area, flat, null, null, 0, false);
                } else {
                    result = new Request(area, null, (MinecraftGenerator.Installation) versions.getSelectedItem(),
                            (WorldGeneration.NoisePreset) preset.getSelectedItem(),
                            WorldGeneration.parseSeed(seed.getText()), structures.isSelected());
                }
                dialog.dispose();
            } catch (IllegalArgumentException error) {
                JOptionPane.showMessageDialog(dialog, error.getMessage(), "Check generation settings", JOptionPane.WARNING_MESSAGE);
            }
        });
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(app.frame);
        dialog.setVisible(true);
        map.setBusy(true);
        return result;
    }
}
