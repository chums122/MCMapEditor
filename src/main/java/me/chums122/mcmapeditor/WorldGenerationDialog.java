package me.chums122.mcmapeditor;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.concurrent.ThreadLocalRandom;

final class WorldGenerationDialog {
    static WorldGeneration.Settings show(java.awt.Component owner, WorldGeneration.Opened opened) {
        var original = opened.settings();
        var seed = new JTextField(Long.toString(original.seed()), 21);
        var randomize = new JButton("Randomize");
        randomize.addActionListener(event -> seed.setText(Long.toString(ThreadLocalRandom.current().nextLong())));
        var seedPanel = new JPanel(new BorderLayout(8, 0));
        seedPanel.add(seed, BorderLayout.CENTER);
        seedPanel.add(randomize, BorderLayout.EAST);
        var structures = new JCheckBox("Generate structures", original.structures());
        var chest = new JCheckBox("Bonus chest on world initialization", original.bonusChest());

        var options = new JPanel(new GridBagLayout());
        row(options, 0, "Seed", seedPanel);
        row(options, 1, "", structures);
        row(options, 2, "", chest);

        var terrain = new JPanel(new GridBagLayout());
        terrain.setBorder(BorderFactory.createTitledBorder("Overworld Terrain"));
        TerrainControls editedTerrain = switch (original.terrain()) {
            case WorldGeneration.Noise noise -> terrainControls(terrain, noise, opened.catalog());
            case WorldGeneration.Flat flat -> terrainControls(terrain, flat, opened.catalog());
            case WorldGeneration.Custom custom -> {
                row(terrain, 0, "Generator", new JLabel(custom.generator()));
                yield parent -> custom;
            }
        };

        var panel = new JPanel(new BorderLayout(0, 10));
        panel.add(options, BorderLayout.NORTH);
        panel.add(terrain, BorderLayout.CENTER);
        panel.add(new JLabel("<html>Minecraft applies these settings when generating chunks.<br>"
                + "Seed or terrain changes can create abrupt borders beside existing terrain.</html>"), BorderLayout.SOUTH);

        Object[] choices = {"Save Settings", "Cancel"};
        while (JOptionPane.showOptionDialog(owner, panel, "World Generation Settings", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, choices, choices[0]) == 0) {
            try {
                WorldGeneration.Terrain nextTerrain = editedTerrain.get(owner);
                if (nextTerrain == null) continue;
                return new WorldGeneration.Settings(WorldGeneration.parseSeed(seed.getText()), structures.isSelected(),
                        chest.isSelected(), nextTerrain);
            } catch (IllegalArgumentException e) {
                JOptionPane.showMessageDialog(owner, e.getMessage(), "Check Generation Settings", JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private interface TerrainControls {
        WorldGeneration.Terrain get(java.awt.Component owner);
    }

    private static TerrainControls terrainControls(JPanel panel, WorldGeneration.Terrain current,
                                                     WorldGeneration.Catalog catalog) {
        var type = new JComboBox<>(new String[]{"Minecraft", "Superflat"});
        var preset = new JComboBox<>(WorldGeneration.NoisePreset.values());
        if (current instanceof WorldGeneration.Noise noise) preset.setSelectedItem(noise.preset());
        var flat = new SuperflatPanel(current instanceof WorldGeneration.Flat saved ? saved : WorldGeneration.CLASSIC,
                catalog, true, true);
        var controls = new JPanel(new BorderLayout());
        row(panel, 0, "Generator", type);
        row(panel, 1, "", controls);
        type.addActionListener(e -> {
            controls.removeAll();
            controls.add(type.getSelectedIndex() == 1 ? flat : preset);
            controls.revalidate();
            var dialog = javax.swing.SwingUtilities.getWindowAncestor(panel);
            if (dialog != null) {
                dialog.pack();
                dialog.setLocationRelativeTo(dialog.getOwner());
            }
        });
        type.setSelectedIndex(current instanceof WorldGeneration.Flat ? 1 : 0);
        return owner -> {
            if (type.getSelectedIndex() == 0) {
                return new WorldGeneration.Noise((WorldGeneration.NoisePreset) preset.getSelectedItem());
            }
            var next = flat.value();
            WorldGeneration.validateTerrain(current, next, catalog);
            return flat.confirmBlocks(owner, next) ? next : null;
        };
    }

    private static void row(JPanel panel, int index, String text, javax.swing.JComponent control) {
        var label = new JLabel(text);
        label.setLabelFor(control);
        var layout = new GridBagConstraints();
        layout.gridy = index;
        layout.anchor = GridBagConstraints.NORTHWEST;
        layout.insets = new Insets(4, 6, 4, 6);
        panel.add(label, layout);
        layout.gridx = 1;
        layout.weightx = 1;
        layout.fill = GridBagConstraints.HORIZONTAL;
        panel.add(control, layout);
    }
}
