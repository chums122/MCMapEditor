package me.chums122.mcmapeditor;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class SelectionPreview extends JPanel {
    private static final int[][] NORMALS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    private static final int[][] CORNERS = {
            {1, 3, 7, 5}, {0, 4, 6, 2}, {2, 6, 7, 3}, {0, 1, 5, 4}, {4, 5, 7, 6}, {0, 2, 3, 1}
    };
    static final int MAX_VOLUME = 262_144;
    private static final int MAX_FACES = 80_000;

    record Face(int x, int y, int z, int direction, int rgb) {}
    record Mesh(float width, float height, float depth, List<Face> faces) {}
    private record Projected(Face face, double distance) {}

    private final Mesh mesh;
    private double yaw = -0.7;
    private double pitch = 0.65;
    private double zoom = 1;
    private int lastX;
    private int lastY;

    SelectionPreview(Mesh mesh) {
        this.mesh = mesh;
        setPreferredSize(new Dimension(720, 540));
        var mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                lastX = event.getX();
                lastY = event.getY();
            }

            @Override public void mouseDragged(MouseEvent event) {
                yaw += (event.getX() - lastX) * 0.012;
                pitch = Math.clamp(pitch + (event.getY() - lastY) * 0.012, -1.5, 1.5);
                lastX = event.getX();
                lastY = event.getY();
                repaint();
            }

            @Override public void mouseWheelMoved(MouseWheelEvent event) {
                zoom = Math.clamp(zoom * Math.pow(1.15, -event.getPreciseWheelRotation()), 0.2, 12);
                repaint();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    static Mesh mesh(BlockTools.Clipboard data, MinecraftTextures textures) {
        if (data.states().length > MAX_VOLUME) {
            throw new IllegalArgumentException("Choose up to " + MAX_VOLUME + " blocks to preview in 3D.");
        }
        int width = data.width();
        int height = data.height();
        int depth = data.depth();
        var faces = new ArrayList<Face>();
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    BlockState block = data.states()[(y * depth + z) * width + x];
                    if (block == null || block.isAir()) {
                        continue;
                    }
                    var swatch = textures.get(block.id());
                    int color = swatch == null ? BlockColors.of(block.id()) : swatch.color();
                    if (color == 0) {
                        continue;
                    }
                    for (int direction = 0; direction < NORMALS.length; direction++) {
                        int[] normal = NORMALS[direction];
                        int nx = x + normal[0];
                        int ny = y + normal[1];
                        int nz = z + normal[2];
                        BlockState neighbor = nx >= 0 && ny >= 0 && nz >= 0 && nx < width && ny < height && nz < depth
                                ? data.states()[(ny * depth + nz) * width + nx] : null;
                        if (neighbor == null || neighbor.isAir()) {
                            int percent = direction == 2 ? 110 : direction == 3 ? 60 : direction >= 4 ? 82 : 95;
                            faces.add(new Face(x, y, z, direction, BlockColors.shade(color, percent)));
                            if (faces.size() > MAX_FACES) {
                                throw new IllegalArgumentException("This selection has too many exposed faces for the 3D preview.");
                            }
                        }
                    }
                }
            }
        }
        return new Mesh(width, height, depth, List.copyOf(faces));
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(new Color(22, 28, 32));
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            if (mesh.faces.isEmpty()) {
                g.setColor(Color.LIGHT_GRAY);
                g.drawString("The selection contains no visible blocks.", 18, 30);
                return;
            }
            double sin = Math.sin(yaw);
            double cos = Math.cos(yaw);
            double rise = Math.sin(pitch);
            double level = Math.cos(pitch);
            double unit = Math.min(getWidth(), getHeight()) * 0.8 * zoom
                    / Math.sqrt(mesh.width * mesh.width + mesh.height * mesh.height + mesh.depth * mesh.depth);
            double viewX = sin * level;
            double viewY = rise;
            double viewZ = cos * level;
            var visible = new ArrayList<Projected>();
            for (Face face : mesh.faces) {
                int[] normal = NORMALS[face.direction];
                double dot = viewX * normal[0] + viewY * normal[1] + viewZ * normal[2];
                if (dot > 0.0001) {
                    visible.add(new Projected(face, viewX * face.x + viewY * face.y + viewZ * face.z + dot * 0.5));
                }
            }
            visible.sort(Comparator.comparingDouble(Projected::distance));
            int[] px = new int[4];
            int[] py = new int[4];
            for (var projected : visible) {
                Face face = projected.face;
                int[] corners = CORNERS[face.direction];
                for (int i = 0; i < corners.length; i++) {
                    double x = face.x + (corners[i] & 1) - mesh.width / 2;
                    double y = face.y + (corners[i] >> 1 & 1) - mesh.height / 2;
                    double z = face.z + (corners[i] >> 2 & 1) - mesh.depth / 2;
                    px[i] = (int) Math.round(getWidth() * 0.5 + (x * cos - z * sin) * unit);
                    py[i] = (int) Math.round(getHeight() * 0.5 - (y * level - (x * sin + z * cos) * rise) * unit);
                }
                g.setColor(new Color(face.rgb));
                g.fillPolygon(px, py, 4);
            }
        } finally {
            g.dispose();
        }
    }
}
