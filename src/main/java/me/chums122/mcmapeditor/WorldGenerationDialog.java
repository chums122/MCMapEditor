package me.chums122.mcmapeditor;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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
        Supplier<WorldGeneration.Terrain> editedTerrain = switch (original.terrain()) {
            case WorldGeneration.Noise noise -> noiseControls(terrain, noise);
            case WorldGeneration.Flat flat -> flatControls(terrain, flat, opened.catalog());
            case WorldGeneration.Custom custom -> {
                row(terrain, 0, "Generator", new JLabel(custom.generator()));
                yield () -> custom;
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
                WorldGeneration.Terrain nextTerrain = editedTerrain.get();
                WorldGeneration.validateTerrain(original.terrain(), nextTerrain, opened.catalog());
                return new WorldGeneration.Settings(WorldGeneration.parseSeed(seed.getText()), structures.isSelected(),
                        chest.isSelected(), nextTerrain);
            } catch (IllegalArgumentException e) {
                JOptionPane.showMessageDialog(owner, e.getMessage(), "Check Generation Settings", JOptionPane.WARNING_MESSAGE);
            }
        }
        return null;
    }

    private static Supplier<WorldGeneration.Terrain> noiseControls(JPanel panel, WorldGeneration.Noise noise) {
        var preset = new JComboBox<>(WorldGeneration.NoisePreset.values());
        preset.setSelectedItem(noise.preset());
        row(panel, 0, "Terrain preset", preset);
        return () -> new WorldGeneration.Noise((WorldGeneration.NoisePreset) preset.getSelectedItem());
    }

    private static Supplier<WorldGeneration.Terrain> flatControls(JPanel panel, WorldGeneration.Flat flat,
                                                                  WorldGeneration.Catalog catalog) {
        var biomes = new TreeSet<>(catalog.biomes());
        biomes.add(flat.biome());
        var biome = new JComboBox<>(biomes.toArray(String[]::new));
        biome.setSelectedItem(flat.biome());
        var features = new JCheckBox("Decorate with biome features", flat.features());
        var lakes = new JCheckBox("Generate lakes", flat.lakes());
        var layerText = flat.layers().stream().map(layer -> layer.height() + " " + layer.block())
                .collect(Collectors.joining("\n"));
        var layers = new JTextArea(layerText, 7, 30);
        layers.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, layers.getFont().getSize()));
        row(panel, 0, "Biome", biome);
        row(panel, 1, "", features);
        row(panel, 2, "", lakes);
        row(panel, 3, "<html>Layers<br>Bottom to top</html>", new JScrollPane(layers));
        row(panel, 4, "", new JLabel("Enter a height and block ID on each line."));
        return () -> new WorldGeneration.Flat((String) biome.getSelectedItem(), features.isSelected(), lakes.isSelected(),
                layers.getText().equals(layerText) ? flat.layers() : WorldGeneration.parseLayers(layers.getText()));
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
