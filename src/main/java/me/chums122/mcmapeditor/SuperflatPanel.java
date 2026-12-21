package me.chums122.mcmapeditor;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.TreeSet;
import java.util.stream.Collectors;

final class SuperflatPanel extends JPanel {
    private final JComboBox<String> biome;
    private final JCheckBox features = new JCheckBox("Decorate with biome features");
    private final JCheckBox lakes = new JCheckBox("Generate lakes");
    private final JTextArea layers = new JTextArea(6, 26);
    private final JLabel height = new JLabel();
    private final int bottom;
    private final WorldGeneration.Catalog catalog;
    private final WorldGeneration.Flat original;

    SuperflatPanel(WorldGeneration.Flat flat, WorldGeneration.Catalog catalog, boolean worldSettings, boolean overworld) {
        super(new BorderLayout(0, 6));
        this.catalog = catalog;
        original = flat;
        bottom = overworld ? -64 : 0;
        var biomes = new TreeSet<>(catalog.biomes());
        biomes.add(flat.biome());
        biome = new JComboBox<>(biomes.toArray(String[]::new));
        biome.setSelectedItem(flat.biome());
        features.setSelected(flat.features());
        lakes.setSelected(flat.lakes());
        var options = new JPanel(new GridLayout(0, 1, 0, 3));
        if (overworld) {
            options.add(new JLabel("Biome"));
            options.add(biome);
        }
        if (worldSettings) {
            options.add(features);
            options.add(lakes);
        }
        options.add(new JLabel("Layers from bottom to top · height and block ID"));
        add(options, BorderLayout.NORTH);
        layers.setFont(new Font(Font.MONOSPACED, Font.PLAIN, layers.getFont().getSize()));
        layers.setText(flat.layers().stream().map(layer -> layer.height() + " " + layer.block())
                .collect(Collectors.joining("\n")));
        layers.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { updateHeight(); }
            public void removeUpdate(DocumentEvent e) { updateHeight(); }
            public void changedUpdate(DocumentEvent e) { updateHeight(); }
        });
        add(new JScrollPane(layers), BorderLayout.CENTER);
        add(height, BorderLayout.SOUTH);
        updateHeight();
    }

    private void updateHeight() {
        try {
            long blocks = WorldGeneration.parseLayers(layers.getText()).stream().mapToLong(WorldGeneration.Layer::height).sum();
            height.setText(blocks + " blocks · starts at Y " + bottom + " · top Y " + (blocks + bottom - 1));
        } catch (IllegalArgumentException e) {
            height.setText("Example layer   3 minecraft:stone");
        }
    }

    boolean confirmBlocks(java.awt.Component owner, WorldGeneration.Flat flat) {
        if (catalog.hasClient() || original.layers().equals(flat.layers())) return true;
        var unknown = flat.layers().stream().map(WorldGeneration.Layer::block).distinct()
                .filter(id -> !catalog.blocks().contains(id))
                .filter(id -> original.layers().stream().noneMatch(layer -> layer.block().equals(id)))
                .limit(5).toList();
        return unknown.isEmpty() || JOptionPane.showConfirmDialog(owner,
                "No matching client is installed to verify these blocks.\n" + String.join(", ", unknown)
                        + "\nInvalid IDs can prevent Minecraft from loading terrain. Continue?",
                "Unverified layer blocks", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
    }

    WorldGeneration.Flat value() {
        return new WorldGeneration.Flat((String) biome.getSelectedItem(), features.isSelected(), lakes.isSelected(),
                WorldGeneration.parseLayers(layers.getText()));
    }
}
