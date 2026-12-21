package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.WorldCleanup.Item;
import me.chums122.mcmapeditor.WorldCleanup.Kind;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class CleanupDialog {
    private final Set<Item> checked = new LinkedHashSet<>();
    private final JButton remove = new JButton("Delete Selected…");
    private final JLabel total = new JLabel();
    private final JDialog dialog;
    private List<Item> result = List.of();
    private WorldLocations.Location destination;

    CleanupDialog(JFrame owner, Path root, WorldCleanup.Scan scan) {
        dialog = new JDialog(owner, "World Cleanup", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var items = scan.items();
        var model = new AbstractTableModel() {
            public int getRowCount() { return items.size(); }
            public int getColumnCount() { return 4; }
            public String getColumnName(int col) { return List.of("Delete", "Item", "Files", "Size").get(col); }
            public Class<?> getColumnClass(int col) { return col == 0 ? Boolean.class : String.class; }
            public boolean isCellEditable(int row, int col) { return col == 0 && items.get(row).kind() != Kind.FORCED; }
            public Object getValueAt(int row, int col) {
                var item = items.get(row);
                return switch (col) {
                    case 0 -> checked.contains(item);
                    case 1 -> item.label();
                    case 2 -> Integer.toString(item.files().size());
                    default -> size(item.bytes());
                };
            }
            public void setValueAt(Object value, int row, int col) {
                if (!isCellEditable(row, col)) return;
                if (Boolean.TRUE.equals(value)) checked.add(items.get(row));
                else checked.remove(items.get(row));
                fireTableCellUpdated(row, col);
                update();
            }
        };
        var table = new JTable(model);
        table.setRowHeight(25);
        table.getColumnModel().getColumn(1).setPreferredWidth(570);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        var details = new JTextArea(6, 60);
        details.setEditable(false);
        var visit = new JButton("Show on Map");
        visit.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(e -> {
            int row = table.getSelectedRow();
            details.setText("");
            visit.setEnabled(row >= 0 && items.get(row).location() != null);
            if (row < 0) return;
            var item = items.get(row);
            var text = new StringBuilder(switch (item.kind()) {
                case FORCED -> "Kept loaded away from players. Read only. Block center X " + item.location().x()
                        + ", Z " + item.location().z();
                case DISTANT -> "Entire region group including entities and POIs. Check for builds first.";
                case PLAYER -> "Resets saved player files below. Embedded single-player data is preserved.";
                case SCOREBOARD -> "Removes teams, objectives and scores. Commands may depend on these.";
                case EMPTY -> "No chunks indexed in these region files.";
                case JUNK -> "Finder metadata and zero-byte temporary saves.";
            });
            for (var file : item.files()) text.append("\n").append(root.relativize(file.path()));
            details.setText(text.toString());
            details.setCaretPosition(0);
        });
        visit.addActionListener(e -> {
            destination = items.get(table.getSelectedRow()).location();
            dialog.dispose();
        });
        var quick = new JButton("Select Junk & Empty");
        var players = new JButton("Select All Players");
        var clear = new JButton("Clear");
        quick.addActionListener(e -> {
            for (var item : items) if (item.kind() == Kind.JUNK || item.kind() == Kind.EMPTY) checked.add(item);
            table.repaint();
            update();
        });
        players.addActionListener(e -> {
            for (var item : items) if (item.kind() == Kind.PLAYER) checked.add(item);
            table.repaint();
            update();
        });
        clear.addActionListener(e -> { checked.clear(); table.repaint(); update(); });
        var cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        remove.addActionListener(e -> {
            StringBuilder message = new StringBuilder("Delete " + total.getText() + "?\n");
            for (Kind kind : Kind.values()) {
                long count = checked.stream().filter(item -> item.kind() == kind).count();
                if (count > 0) message.append("\n").append(kind).append(" groups: ").append(count);
            }
            message.append("\n\nThis can erase builds and player progress. Keep a separate backup.\n"
                    + "Undo is available only until another edit or closing the world.");
            if (JOptionPane.showConfirmDialog(dialog, message.toString(), "Confirm Cleanup",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                result = List.copyOf(checked);
                dialog.dispose();
            }
        });
        var top = new JPanel(new BorderLayout());
        top.add(new JLabel("Distant groups are at least 32,768 blocks from Overworld spawn. Distance alone cannot identify unused builds."), BorderLayout.NORTH);
        top.add(row(quick, players, clear, visit));
        if (!scan.warnings().isEmpty()) {
            var warnings = new JTextArea(String.join("\n", scan.warnings()), 2, 60);
            warnings.setEditable(false);
            top.add(new JScrollPane(warnings), BorderLayout.SOUTH);
        }
        var bottom = new JPanel(new BorderLayout());
        bottom.add(new JScrollPane(details));
        bottom.add(row(total, cancel, remove), BorderLayout.SOUTH);
        var panel = new JPanel(new BorderLayout(6, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(table));
        panel.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.setSize(870, 590);
        dialog.setLocationRelativeTo(owner);
        update();
        if (!items.isEmpty()) table.setRowSelectionInterval(0, 0);
        else details.setText("No cleanup candidates or forced Overworld chunks found.");
    }

    private static JPanel row(Component... components) {
        var panel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        for (var component : components) panel.add(component);
        return panel;
    }

    private static String size(long bytes) {
        return bytes < 1024 ? bytes + " B" : bytes < 1048576 ? "%.1f KiB".formatted(bytes / 1024.0)
                : "%.1f MiB".formatted(bytes / 1048576.0);
    }

    private void update() {
        total.setText(checked.stream().mapToInt(i -> i.files().size()).sum() + " files • "
                + size(checked.stream().mapToLong(Item::bytes).sum()));
        remove.setEnabled(!checked.isEmpty());
    }

    List<Item> show(Main app) {
        dialog.setVisible(true);
        if (destination != null) app.goTo(destination);
        return result;
    }
}
