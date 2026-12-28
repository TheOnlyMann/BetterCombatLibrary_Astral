package dev.bcl;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import net.bettercombat.BetterCombatMod;
import net.bettercombat.client.particle.TrailParticles;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.text.Text;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class TrailEditor {
    static final String[] OFFSETS = {"x_addition", "y_addition", "z_addition", "local_yaw", "pitch_addition", "roll_set"};
    private static final String[] LABELS = {"X", "Y", "Z", "Yaw", "Pitch", "Roll"};
    private static final String[] TYPES = {"slash45", "slash90", "slash180", "slash270", "slash360", "stab"};
    private static final String[] PALETTE = {"FFFFFFFF", "99999999", "FF605CFF", "FFBD40FF", "59E699FF", "62BFFFFF", "BD8BFFFF"};
    private final EditorScreen screen;
    final Map<String, JsonArray> presets = new LinkedHashMap<>();
    int index;

    TrailEditor(EditorScreen screen) {
        this.screen = screen;
    }

    private void changed(Draft d) {
        d.dirty = true;
        screen.update();
    }

    void loadPresets() {
        presets.clear();
        var gson = new Gson();
        BetterCombatMod.trailConfig.value.animation_based.forEach((id, placements) -> {
            if (!placements.isEmpty()) presets.put(id, gson.toJsonTree(placements).getAsJsonArray());
        });
        screen.session.library.forEach((id, root) -> {
            var attacks = root.getAsJsonObject("attributes").getAsJsonArray("attacks");
            for (int i = 0; i < attacks.size(); i++) {
                var parts = attacks.get(i).getAsJsonObject().getAsJsonArray("trail_particles");
                if (parts != null && !parts.isEmpty()) presets.put(id + " #" + (i + 1), parts);
            }
        });
        TrailParticles.ENTRIES.keySet().stream().sorted().forEach(type -> {
            var parts = new JsonArray();
            var part = new JsonObject();
            part.addProperty("particle_type", type);
            parts.add(part);
            presets.put("type · " + type, parts);
        });
    }

    void paste(String json) {
        var input = JsonParser.parseString(json);
        if (!input.isJsonArray() || input.getAsJsonArray().isEmpty())
            throw new IllegalArgumentException("Paste a nonempty trail_particles array.");
        var parts = input.getAsJsonArray();
        for (var element : parts) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("Each placement must be an object.");
            var part = element.getAsJsonObject();
            for (var key : part.keySet())
                if (!key.equals("particle_type") && !List.of(OFFSETS).contains(key))
                    throw new IllegalArgumentException("Unknown trail field " + key);
            Draft.validatePlacement(part);
            String type = Draft.value(part, "particle_type");
            if (!TrailParticles.ENTRIES.containsKey(type))
                throw new IllegalArgumentException("Unregistered trail type " + type);
        }
        apply(parts);
    }

    void apply(JsonArray parts) {
        var d = screen.session.draft;
        d.attack().add("trail_particles", parts.deepCopy());
        index = 0;
        d.dirty = true;
    }

    void edit(Draft d, int w, int x, Runnable presets, Runnable colors, Runnable back) {
        JsonObject a = d.attack();
        var parts = a.has("trail_particles") ? a.getAsJsonArray("trail_particles") : new JsonArray();
        index = Math.clamp(index, 0, Math.max(0, parts.size() - 1));
        var part = parts.isEmpty() ? new JsonObject() : parts.get(index).getAsJsonObject();
        String type = Draft.value(part, "particle_type");
        screen.button(0, 46, 25, "<", () -> { index--; screen.update(); }).active = index > 0;
        String title = parts.isEmpty() ? "Animation default" : (index + 1) + " / " + parts.size() + "  " + type;
        screen.button(27, 46, w - 135, title, () -> {}).active = false;
        screen.button(w - 106, 46, 25, ">", () -> { index++; screen.update(); }).active = index + 1 < parts.size();
        screen.button(w - 79, 46, 38, "Add", () -> {
            JsonObject next = part.deepCopy();
            if (parts.isEmpty()) next.addProperty("particle_type", "slash90");
            index = parts.size();
            parts.add(next);
            a.add("trail_particles", parts);
            changed(d);
        });
        screen.button(w - 39, 46, 39, "Delete", () -> {
            parts.remove(index);
            if (parts.isEmpty()) a.remove("trail_particles");
            changed(d);
        }).active = !parts.isEmpty();
        int column = (w - x) / 3;
        for (int i = 0; i < TYPES.length; i++) {
            String id = TYPES[i];
            String label = id.equals("stab") ? "Stab" : id.substring(5) + "°";
            screen.button(x + i % 3 * column, 68 + i / 3 * 20, column - 2, label, () -> {
                if (parts.isEmpty()) parts.add(part);
                part.addProperty("particle_type", id);
                a.add("trail_particles", parts);
                changed(d);
            }).active = !id.equals(type);
        }
        if (!parts.isEmpty()) for (int i = 0; i < OFFSETS.length; i++)
            screen.property(x + i % 3 * column, 109 + i / 3 * 31, column - 3, LABELS[i], part, OFFSETS[i], true);
        screen.button(0, 172, w / 4 - 2, "Presets", presets);
        screen.button(w / 4, 172, w / 4 - 2, "Reset trail", () -> {
            a.remove("trail_particles");
            changed(d);
        }).active = !parts.isEmpty();
        screen.button(w / 2, 172, w / 4 - 2, "Colors", colors);
        screen.button(3 * w / 4, 172, w / 4, "Back", back);
    }

    void colors(Draft d, int w, Runnable back) {
        var trail = d.attributes.has("trail_appearance") ? d.attributes.getAsJsonObject("trail_appearance") : new JsonObject();
        var style = trail.has("default_appearance") ? trail.getAsJsonObject("default_appearance") : new JsonObject();
        for (int i = 0; i < 2; i++) {
            String key = i == 0 ? "primary" : "secondary";
            JsonObject layer = style.has(key) ? style.getAsJsonObject(key) : new JsonObject();
            var rgba = layer.getAsJsonPrimitive("color_rgba");
            String hex = rgba == null ? PALETTE[i] : rgba.isNumber()
                    ? String.format(Locale.ROOT, "%08X", rgba.getAsLong()) : rgba.getAsString();
            boolean glow = layer.has("glows") && layer.get("glows").getAsBoolean();
            Runnable commit = () -> {
                if (!layer.has("color_rgba")) layer.addProperty("color_rgba", Long.parseLong(hex, 16));
                style.add(key, layer);
                trail.add("default_appearance", style);
                if (!trail.has("conditional")) trail.add("conditional", new JsonObject());
                d.attributes.add("trail_appearance", trail);
                d.dirty = true;
            };
            int y = 47 + i * 61;
            var input = screen.field(0, y, w - 109, (i == 0 ? "Primary" : "Secondary") + " · RRGGBBAA",
                    rgba == null ? "" : hex, v -> {});
            input.setPlaceholder(Text.literal(PALETTE[i]).withColor(0x999999));
            // A Part pairs color with glow. Omitting just color_rgba would make the layer transparent.
            var reset = screen.button(w - 107, y + 11, 18, "×", () -> {
                style.remove(key);
                if (style.size() == 0 && (!trail.has("conditional") || trail.getAsJsonObject("conditional").size() == 0))
                    d.attributes.remove("trail_appearance");
                changed(d);
            });
            reset.setTooltip(Tooltip.of(Text.literal("Reset " + key + " color and glow")));
            reset.active = style.has(key);
            input.setMaxLength(8);
            input.setChangedListener(v -> {
                reset.active = true;
                boolean valid = v.matches("[0-9a-fA-F]{8}");
                input.setEditableColor(valid ? 0xffffff : 0xff6666);
                if (valid) layer.addProperty("color_rgba", Long.parseLong(v, 16));
                else layer.addProperty("color_rgba", v);
                commit.run();
            });
            screen.button(w - 86, y + 11, 86, glow ? "Glow on" : "Glow off", () -> {
                layer.addProperty("glows", !glow);
                commit.run();
                screen.update();
            });
            for (int n = 0; n < PALETTE.length; n++) {
                String color = PALETTE[n];
                screen.button(n * w / PALETTE.length, y + 33, w / PALETTE.length - 2, "■■■", () -> {
                    input.setText(color);
                    screen.update();
                }).setMessage(Text.literal("■■■").withColor(Integer.parseInt(color.substring(0, 6), 16)));
            }
        }
        screen.button(0, 172, w / 2 - 2, "Reset colors", () -> {
            if (trail.has("conditional") && trail.getAsJsonObject("conditional").size() > 0)
                trail.add("default_appearance", new JsonObject());
            else d.attributes.remove("trail_appearance");
            changed(d);
        }).setTooltip(Tooltip.of(Text.literal("Keeps conditional colors.")));
        screen.button(w / 2, 172, w / 2, "Back", back);
    }
}
