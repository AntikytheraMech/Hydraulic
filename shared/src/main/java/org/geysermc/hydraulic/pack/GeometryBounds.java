package org.geysermc.hydraulic.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Keeps converted block geometry loadable on Bedrock.
 * <p>
 * Bedrock rejects a custom block whose geometry does not keep at least one pixel inside the block's own
 * 16x16x16 cell on every axis (x/z -8..8, y 0..16); the whole block, all permutations, then renders as the
 * "unknown" placeholder. Java models may legally sit entirely outside their cell, for example plants sunk into a
 * partial layer below. Such geometry is shifted by the smallest amount that brings one pixel back into the cell,
 * so the Bedrock look stays as close to Java as the format allows.
 */
final class GeometryBounds {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeometryBounds.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final float[] LOW = { -8, 0, -8 };
    private static final float[] HIGH = { 8, 16, 8 };

    private GeometryBounds() {
    }

    static void fix(Path packRoot) {
        Path models = packRoot.resolve("models").resolve("blocks");
        if (!Files.isDirectory(models)) {
            return;
        }
        int fixed = 0;
        try (Stream<Path> files = Files.walk(models)) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json"))::iterator) {
                if (fixFile(file)) {
                    fixed++;
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not check block geometry bounds in {}", models, e);
        }
        if (fixed > 0) {
            LOGGER.info("Shifted {} block geometries back into their Bedrock base cell", fixed);
        }
    }

    private static boolean fixFile(Path file) throws IOException {
        JsonElement root = JsonParser.parseString(Files.readString(file));
        if (!root.isJsonObject() || !root.getAsJsonObject().has("minecraft:geometry")) {
            return false;
        }
        boolean changed = false;
        for (JsonElement geometry : root.getAsJsonObject().getAsJsonArray("minecraft:geometry")) {
            var model = geometry.getAsJsonObject();
            var description = model.getAsJsonObject("description");
            if (description != null && description.has("identifier")
                    && isPoweredLaser(description.get("identifier").getAsString())) {
                changed |= thickenLaser(model);
            }
            changed |= fixGeometry(model);
        }
        if (changed) {
            Files.writeString(file, GSON.toJson(root));
        }
        return changed;
    }

    private static boolean isPoweredLaser(String id) {
        return id.equals("geometry.laserbridges.laser_block_powered")
                || id.equals("geometry.laserbridges.laser_fence_powered");
    }

    // Java uses a pair of mirrored faces on a plane. Give the Bedrock model one pixel
    // of thickness on that axis while leaving the existing UVs and face materials intact.
    private static boolean thickenLaser(JsonObject geometry) {
        boolean changed = false;
        for (JsonElement bone : geometry.getAsJsonArray("bones")) {
            var cubes = bone.getAsJsonObject().getAsJsonArray("cubes");
            if (cubes == null) continue;
            for (JsonElement element : cubes) {
                var cube = element.getAsJsonObject();
                var size = cube.getAsJsonArray("size");
                var origin = cube.getAsJsonArray("origin");
                for (int i = 0; i < 3; i++) {
                    if (size.get(i).getAsFloat() != 0) continue;
                    size.set(i, GSON.toJsonTree(1));
                    origin.set(i, GSON.toJsonTree(origin.get(i).getAsFloat() - 0.5f));
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean fixGeometry(JsonObject geometry) {
        JsonArray bones = geometry.getAsJsonArray("bones");
        if (bones == null) {
            return false;
        }
        float[] min = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE };
        float[] max = { -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
        boolean any = false;
        for (JsonElement bone : bones) {
            JsonArray cubes = bone.getAsJsonObject().getAsJsonArray("cubes");
            if (cubes == null) {
                continue;
            }
            for (JsonElement cube : cubes) {
                JsonArray origin = cube.getAsJsonObject().getAsJsonArray("origin");
                JsonArray size = cube.getAsJsonObject().getAsJsonArray("size");
                if (origin == null || size == null) {
                    continue;
                }
                for (int i = 0; i < 3; i++) {
                    float o = origin.get(i).getAsFloat();
                    float s = size.get(i).getAsFloat();
                    min[i] = Math.min(min[i], Math.min(o, o + s));
                    max[i] = Math.max(max[i], Math.max(o, o + s));
                }
                any = true;
            }
        }
        if (!any) {
            return false;
        }
        float[] shift = new float[3];
        boolean needed = false;
        for (int i = 0; i < 3; i++) {
            if (max[i] <= LOW[i]) {
                shift[i] = LOW[i] + 1 - max[i];
                needed = true;
            } else if (min[i] >= HIGH[i]) {
                shift[i] = HIGH[i] - 1 - min[i];
                needed = true;
            }
        }
        if (!needed) {
            return false;
        }
        for (JsonElement boneElement : bones) {
            JsonObject bone = boneElement.getAsJsonObject();
            add(bone.getAsJsonArray("pivot"), shift);
            JsonArray cubes = bone.getAsJsonArray("cubes");
            if (cubes == null) {
                continue;
            }
            for (JsonElement cubeElement : cubes) {
                JsonObject cube = cubeElement.getAsJsonObject();
                add(cube.getAsJsonArray("origin"), shift);
                add(cube.getAsJsonArray("pivot"), shift);
            }
        }
        return true;
    }

    private static void add(JsonArray vector, float[] shift) {
        if (vector == null || vector.size() < 3) {
            return;
        }
        for (int i = 0; i < 3; i++) {
            vector.set(i, GSON.toJsonTree(vector.get(i).getAsFloat() + shift[i]));
        }
    }
}
