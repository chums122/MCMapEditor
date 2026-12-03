package me.chums122.mcmapeditor;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

record BlockState(String id, Map<String, String> properties) {
    static final BlockState AIR = new BlockState("minecraft:air", Map.of());

    BlockState {
        properties = Map.copyOf(properties);
    }

    static BlockState parse(String text) {
        String value = text.strip();
        int bracket = value.indexOf('[');
        String id = bracket == -1 ? value : value.substring(0, bracket);
        id = id.contains(":") ? id : "minecraft:" + id;
        if (!id.matches("[a-z0-9_.-]+:[a-z0-9/_.-]+")) {
            throw new IllegalArgumentException("Invalid block ID " + id);
        }
        Map<String, String> properties = new LinkedHashMap<>();
        if (bracket >= 0) {
            if (!value.endsWith("]")) {
                throw new IllegalArgumentException("Expected properties in the form [key=value]");
            }
            for (String property : value.substring(bracket + 1, value.length() - 1).split(",", -1)) {
                String[] parts = property.split("=", -1);
                if (parts.length != 2 || !parts[0].matches("[a-z0-9_]+") || !parts[1].matches("[a-z0-9_-]+")
                        || properties.putIfAbsent(parts[0], parts[1]) != null) {
                    throw new IllegalArgumentException("Invalid or duplicate block property " + property);
                }
            }
        }
        return new BlockState(id, properties);
    }

    static BlockState read(Object tag) throws IOException {
        if (tag instanceof String id) {
            return new BlockState(id, Map.of());
        }
        if (tag instanceof Nbt.Compound compound) {
            String id = compound.string("id", compound.string("Name", compound.string("", null)));
            if (id != null) {
                Nbt.Compound props = compound.compound("properties");
                if (props == null) {
                    props = compound.compound("Properties");
                }
                var values = new LinkedHashMap<String, String>();
                if (props != null) {
                    for (var property : props.entrySet()) {
                        if (!(property.getValue() instanceof String value)) {
                            throw new IOException("Non-string block state property");
                        }
                        values.put(property.getKey(), value);
                    }
                }
                return new BlockState(id, values);
            }
        }
        throw new IOException("Invalid block state");
    }

    Nbt.Compound compound(boolean modern) {
        var tag = new Nbt.Compound();
        tag.put(modern ? "id" : "Name", id);
        if (!properties.isEmpty()) {
            tag.put(modern ? "properties" : "Properties", Nbt.compound(new TreeMap<>(properties)));
        }
        return tag;
    }

    boolean isAir() {
        return id.equals("minecraft:air") || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air");
    }

    @Override
    public String toString() {
        if (properties.isEmpty()) {
            return id;
        }
        return id + "[" + String.join(",", new TreeMap<>(properties).entrySet().stream().map(Object::toString).toList()) + "]";
    }
}
