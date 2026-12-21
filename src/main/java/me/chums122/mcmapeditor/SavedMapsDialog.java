package me.chums122.mcmapeditor;

import me.chums122.mcmapeditor.SavedMaps.Entry;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;

final class SavedMapsDialog {
    private final List<Entry> maps;
    private final JDialog dialog;
    private final DefaultListModel<Entry> model = new DefaultListModel<>();
    private final JList<Entry> gallery = new JList<>(model);
    private final JTextField search = new JTextField(8);
    private final JComboBox<String> filter = new JComboBox<>(new String[]{
            "All maps", "With pixels", "Blank", "Locked", "Unreadable"});
    private final JLabel count = new JLabel();
    private final JButton delete = new JButton("Delete Selected…");
    private final JLabel preview = new JLabel();
    private final JTextArea details = new JTextArea(8, 24);
    private List<Entry> confirmed = List.of();

    SavedMapsDialog(JFrame owner, List<Entry> maps) {
        this.maps = maps;
        dialog = new JDialog(owner, "Saved Maps", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var content = new JPanel(new BorderLayout(14, 10));
        content.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        var toolbar = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        toolbar.add(new JLabel("Map ID"));
        toolbar.add(search);
        toolbar.add(filter);
        var selectAll = new JButton("Select All Shown");
        selectAll.addActionListener(e -> {
            if (!model.isEmpty()) gallery.setSelectionInterval(0, model.size() - 1);
        });
        var clear = new JButton("Clear Selection");
        clear.addActionListener(e -> gallery.clearSelection());
        toolbar.add(selectAll);
        toolbar.add(clear);
        content.add(toolbar, BorderLayout.NORTH);

        gallery.setLayoutOrientation(JList.HORIZONTAL_WRAP);
        gallery.setVisibleRowCount(-1);
        gallery.setFixedCellHeight(166);
        gallery.setFixedCellWidth(152);
        gallery.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        gallery.setCellRenderer(new Tile());
        gallery.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateSelection();
        });
        var scroll = new JScrollPane(gallery);
        scroll.setPreferredSize(new Dimension(636, 510));
        content.add(scroll, BorderLayout.CENTER);

        var side = new JPanel(new BorderLayout(0, 12));
        preview.setPreferredSize(new Dimension(256, 256));
        preview.setHorizontalAlignment(SwingConstants.CENTER);
        side.add(preview, BorderLayout.NORTH);
        details.setEditable(false);
        details.setFont(count.getFont());
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setOpaque(false);
        side.add(details, BorderLayout.CENTER);
        side.setPreferredSize(new Dimension(256, 420));
        content.add(side, BorderLayout.EAST);

        var bottom = new JPanel(new BorderLayout());
        bottom.add(count, BorderLayout.WEST);
        var actions = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        var close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        delete.addActionListener(e -> confirmDeletion());
        actions.add(close);
        actions.add(delete);
        bottom.add(actions, BorderLayout.EAST);
        content.add(bottom, BorderLayout.SOUTH);

        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { refresh(); }
            public void removeUpdate(DocumentEvent e) { refresh(); }
            public void changedUpdate(DocumentEvent e) { refresh(); }
        });
        filter.addActionListener(e -> refresh());
        refresh();
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
    }

    List<Entry> show() {
        dialog.setVisible(true);
        return confirmed;
    }

    private void refresh() {
        String id = search.getText().strip();
        gallery.clearSelection();
        model.clear();
        for (Entry entry : maps) {
            boolean include = switch (filter.getSelectedIndex()) {
                case 1 -> entry.image() != null && !entry.blank();
                case 2 -> entry.blank();
                case 3 -> entry.locked();
                case 4 -> entry.error() != null;
                default -> true;
            };
            if (include && Integer.toString(entry.id()).contains(id)) model.addElement(entry);
        }
        if (!model.isEmpty()) gallery.ensureIndexIsVisible(0);
        updateSelection();
    }

    private void updateSelection() {
        int size = gallery.getSelectedIndices().length;
        count.setText(model.size() + " of " + maps.size() + " shown   ·   " + size + " selected");
        delete.setEnabled(size > 0);
        int index = gallery.getLeadSelectionIndex();
        if (index < 0 || !gallery.isSelectedIndex(index)) index = gallery.getMinSelectionIndex();
        Entry entry = index < 0 ? null : model.get(index);
        preview.setIcon(new MapIcon(entry, 256));
        if (entry == null) {
            details.setText(model.isEmpty() ? "No matching maps." :
                    "Select a map to inspect it.\n\nUse Shift-click for a range or Command/Ctrl-click for individual maps.\n\nBlank means no saved pixels. Plugins can still use these map IDs.");
            return;
        }
        String info = entry.error() != null ? entry.error() :
                entry.dimension() + "\nCenter X " + entry.x() + "  ·  Z " + entry.z()
                + "\nScale " + entry.scale() + (entry.locked() ? "  ·  Locked" : "")
                + (entry.blank() ? "\n\nNo saved pixels. Plugins can still use this ID." : "");
        details.setText(entry.label() + "\n\n" + info + "\n\n" + entry.relative());
    }

    private void confirmDeletion() {
        var selected = gallery.getSelectedValuesList();
        if (selected.isEmpty()) return;
        String target = selected.size() == 1 ? "map #" + selected.getFirst().id() : selected.size() + " selected maps";
        String message = "Delete " + target + " from this world?\n\n"
                + "Items, frames and plugins referencing these IDs may lose their images.\n"
                + "The map ID counter will stay unchanged.\n\n"
                + "Use Edit → Undo Last Edit before another edit or closing the world.";
        Object[] choices = {"Delete", "Cancel"};
        if (JOptionPane.showOptionDialog(dialog, message, "Delete Saved Maps", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, choices, choices[1]) == 0) {
            confirmed = List.copyOf(selected);
            dialog.dispose();
        }
    }

    private static final class Tile extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean selected, boolean focus) {
            var entry = (Entry) value;
            super.getListCellRendererComponent(list, entry.label(), index, selected, focus);
            setHorizontalAlignment(CENTER);
            setHorizontalTextPosition(CENTER);
            setVerticalTextPosition(BOTTOM);
            setIcon(new MapIcon(entry, 128));
            return this;
        }
    }

    private record MapIcon(Entry entry, int size) implements Icon {
        @Override public int getIconWidth() { return size; }
        @Override public int getIconHeight() { return size; }

        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setColor(new Color(0xe9dcc0));
                g.fillRect(x, y, size, size);
                if (entry != null && entry.image() != null) {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g.drawImage(entry.image(), x, y, size, size, null);
                }
                g.setColor(new Color(0x987e56));
                g.drawRect(x, y, size - 1, size - 1);
                if (entry == null || entry.blank() || entry.error() != null) {
                    String label = entry == null ? "Preview" : entry.blank() ? "Blank" : "Unreadable";
                    g.drawString(label, x + (size - g.getFontMetrics().stringWidth(label)) / 2, y + size / 2 + 5);
                }
            } finally {
                g.dispose();
            }
        }
    }
}
