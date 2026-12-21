package me.chums122.mcmapeditor;

import javax.swing.*;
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

    record Request(ChunkGeneration.Selection selection, WorldGeneration.Flat flat, MinecraftGenerator.Installation installation,
                   WorldGeneration.NoisePreset preset, long seed, boolean structures) {}

    private final JTextField[] bounds = {new JTextField(7), new JTextField(7), new JTextField(7), new JTextField(7)};
    private final JLabel summary = new JLabel();
    private final JLabel coordinates = new JLabel(" ");
    private final MapCanvas map;
    private final JButton generate = new JButton("Generate");
    private long missing;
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
        if (source.area() != null) {
            map.editGeneration(new ChunkGeneration.Area(source.area()), false, false);
        } else {
            int x = Math.clamp(source.centerBlockX() >> 4, -1_875_000, 1_874_999);
            int z = Math.clamp(source.centerBlockZ() >> 4, -1_875_000, 1_874_999);
            select(new ChunkGeneration.Area(x, z, x, z));
        }
    }

    private void select(ChunkGeneration.Area selected) {
        if (selected != null) {
            int[] values = {selected.minX(), selected.minZ(), selected.maxX(), selected.maxZ()};
            for (int i = 0; i < values.length; i++) bounds[i].setText(Integer.toString(values[i]));
        }
        missing = map.missingCount();
        long count = map.generationSelection().count();
        summary.setText(String.format("%,d selected · %,d missing · %,d skipped", count, missing, count - missing));
        generate.setEnabled(missing > 0);
    }

    private int coordinate(int index) {
        return Integer.parseInt(bounds[index].getText().strip());
    }

    private void editRectangle(boolean remove) {
        try {
            map.editGeneration(new ChunkGeneration.Area(coordinate(0), coordinate(1), coordinate(2), coordinate(3)),
                    remove, false);
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(map, "Enter valid min and max chunk coordinates.");
        }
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
        var tools = new JPanel(new GridLayout(1, 3, 4, 0));
        var add = new JButton("Add");
        var remove = new JButton("Remove");
        var clear = new JButton("Clear all");
        add.addActionListener(e -> editRectangle(false));
        remove.addActionListener(e -> editRectangle(true));
        clear.addActionListener(e -> map.editGeneration(null, false, false));
        tools.add(add);
        tools.add(remove);
        tools.add(clear);
        var selection = new JPanel(new BorderLayout());
        selection.add(fields, BorderLayout.CENTER);
        selection.add(tools, BorderLayout.SOUTH);
        controls.add(selection, BorderLayout.NORTH);
        var generator = new JPanel(new BorderLayout(0, 6));
        generator.add(mode, BorderLayout.NORTH);
        generator.add(cards, BorderLayout.CENTER);
        controls.add(generator, BorderLayout.CENTER);
        controls.add(new JLabel(!overworld ? "Installed generation requires the Overworld."
                : options.discoveryError != null ? options.discoveryError
                : versions.getItemCount() == 0 ? "No compatible Minecraft 26.1–26.3 install found."
                : "World generation settings stay unchanged."), BorderLayout.SOUTH);

        var preview = new JPanel(new BorderLayout(0, 6));
        preview.add(new JLabel("Click to toggle · Drag to add · Shift-drag to remove · Right-drag to pan"), BorderLayout.NORTH);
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
                    result = new Request(map.generationSelection(), flat, null, null, 0, false);
                } else {
                    result = new Request(map.generationSelection(), null, (MinecraftGenerator.Installation) versions.getSelectedItem(),
                            (WorldGeneration.NoisePreset) preset.getSelectedItem(),
                            WorldGeneration.parseSeed(seed.getText()), structures.isSelected());
                }
                if (missing > 32768 && JOptionPane.showConfirmDialog(dialog,
                        String.format("Generate %,d missing chunks? At least %,.1f GiB of disk space is needed.\n"
                                + "Terrain, temporary files and undo data can require more.", missing, missing / 262144.0),
                        "Large generation", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
                    result = null;
                    return;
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
