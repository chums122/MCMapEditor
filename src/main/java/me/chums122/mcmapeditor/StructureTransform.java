package me.chums122.mcmapeditor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class StructureTransform {
    private static final List<String> FACINGS = List.of("north", "east", "south", "west");

    static BlockTools.Clipboard rotate(BlockTools.Clipboard source) throws IOException {
        return transform(source, true);
    }

    static BlockTools.Clipboard mirror(BlockTools.Clipboard source) throws IOException {
        return transform(source, false);
    }

    private static BlockTools.Clipboard transform(BlockTools.Clipboard source, boolean rotate) throws IOException {
        int width = rotate ? source.depth() : source.width();
        int depth = rotate ? source.width() : source.depth();
        BlockState[] target = new BlockState[source.states().length];
        var rotatedStates = new HashMap<BlockState, BlockState>();
        var entities = new HashMap<Integer, Nbt.Compound>();
        for (int index = 0; index < target.length; index++) {
            int x = index % source.width();
            int y = index / source.width() / source.depth();
            int z = index / source.width() % source.depth();
            int nextX = rotate ? width - 1 - z : width - 1 - x;
            int nextZ = rotate ? x : z;
            int destination = (y * depth + nextZ) * width + nextX;
            BlockState state = source.states()[index];
            if (state != null) {
                target[destination] = rotatedStates.computeIfAbsent(state, value -> transformState(value, rotate));
            }
            var entity = source.blockEntities().get(index);
            if (entity != null) {
                entities.put(destination, entity);
            }
        }
        var mobile = new ArrayList<Nbt.Compound>();
        for (var entity : source.entities()) {
            mobile.add(transformEntity(entity, rotate, width));
        }
        return new BlockTools.Clipboard(width, source.height(), depth, source.dataVersion(), target,
                Map.copyOf(entities), List.copyOf(mobile));
    }

    private static Nbt.Compound transformEntity(Nbt.Compound entity, boolean rotate, int width) throws IOException {
        var next = Nbt.compound(entity);
        var pos = EntityFiles.position(entity);
        double x = Math.min(Math.nextDown((double) width), width - (rotate ? pos.z() : pos.x()));
        double z = rotate ? pos.x() : pos.z();
        next.put("Pos", new EntityFiles.Point(x, pos.y(), z).vector());
        Nbt.TagList rotation = entity.list("Rotation");
        if (rotation != null && rotation.values().size() == 2
                && rotation.values().get(0) instanceof Number yaw && rotation.values().get(1) instanceof Number pitch) {
            float angle = rotate ? yaw.floatValue() + 90 : -yaw.floatValue();
            next.put("Rotation", new Nbt.TagList(5, List.of(angle, pitch.floatValue())));
        }
        if (entity.get("block_pos") instanceof int[] anchor && anchor.length == 3) {
            next.put("block_pos", new int[]{width - 1 - (rotate ? anchor[2] : anchor[0]), anchor[1],
                    rotate ? anchor[0] : anchor[2]});
        }
        if (entity.get("facing") instanceof String facing) {
            next.put("facing", facing(facing, rotate));
        }
        var passengers = entity.list("Passengers");
        if (passengers != null) {
            var riders = new ArrayList<Nbt.Compound>();
            for (Object passenger : passengers.values()) {
                if (passenger instanceof Nbt.Compound rider) {
                    riders.add(transformEntity(rider, rotate, width));
                }
            }
            next.put("Passengers", Nbt.compounds(riders));
        }
        return next;
    }

    private static BlockState transformState(BlockState state, boolean rotate) {
        var properties = new HashMap<String, String>();
        for (var entry : state.properties().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            String transformed = switch (key) {
                case "axis" -> rotate ? swap(value, "x", "z") : value;
                case "hinge", "type" -> rotate ? value : swap(value, "left", "right");
                case "rotation" -> rotation(value, rotate);
                case "shape" -> shape(value, rotate);
                case "orientation", "facing", "vertical_direction" -> directions(value, rotate);
                default -> value;
            };
            properties.put(facing(key, rotate), transformed);
        }
        return new BlockState(state.id(), properties);
    }

    private static String rotation(String value, boolean rotate) {
        try {
            int rotation = Integer.parseInt(value);
            return rotation >= 0 && rotation < 16
                    ? Integer.toString(Math.floorMod(rotate ? rotation + 4 : -rotation, 16)) : value;
        } catch (NumberFormatException ignored) {
            return value;
        }
    }

    private static String shape(String value, boolean rotate) {
        if (value.startsWith("ascending_")) {
            return directions(value, rotate);
        }
        if (value.startsWith("inner_") || value.startsWith("outer_")) {
            return rotate ? value : value.endsWith("_left") ? value.replace("_left", "_right") : value.replace("_right", "_left");
        }
        String[] edges = value.split("_");
        if (edges.length == 2 && FACINGS.contains(edges[0]) && FACINGS.contains(edges[1])) {
            String first = facing(edges[0], rotate);
            String last = facing(edges[1], rotate);
            if (first.equals("west") && last.equals("east")
                    || first.equals("south") && last.equals("north")
                    || (first.equals("east") || first.equals("west")) && (last.equals("north") || last.equals("south"))) {
                return last + "_" + first;
            }
            return first + "_" + last;
        }
        return value;
    }

    private static String directions(String value, boolean rotate) {
        String[] parts = value.split("_");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = facing(parts[i], rotate);
        }
        return String.join("_", parts);
    }

    private static String facing(String value, boolean rotate) {
        if (!rotate) {
            return swap(value, "east", "west");
        }
        int index = FACINGS.indexOf(value);
        return index < 0 ? value : FACINGS.get((index + 1) % FACINGS.size());
    }

    private static String swap(String value, String first, String second) {
        return value.equals(first) ? second : value.equals(second) ? first : value;
    }
}
