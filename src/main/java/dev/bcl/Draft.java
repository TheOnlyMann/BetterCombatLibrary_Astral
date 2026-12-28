package dev.bcl;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.bettercombat.api.WeaponAttributes;
import net.bettercombat.api.WeaponAttributesHelper;
import net.minecraft.util.Identifier;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Set;

final class Draft {
    static final String SWORD = """
            {"attributes":{"category":"sword","attacks":[{
              "hitbox":"HORIZONTAL_PLANE","angle":120,"upswing":0.5,
              "animation":"bettercombat:one_handed_slash_horizontal_right",
              "swing_sound":{"id":"bettercombat:sword_slash"}}]}}
            """;
    final JsonObject root;
    final JsonObject attributes;
    final JsonArray attacks;
    final Set<String> targets = new LinkedHashSet<>();
    final String source;
    final String original;
    String name;
    int index;
    boolean dirty;

    Draft(PresetPack pack, String id, JsonObject source) {
        this.source = id;
        root = source == null ? JsonParser.parseString(SWORD).getAsJsonObject() : source.deepCopy();
        attributes = root.getAsJsonObject("attributes");
        attacks = attributes.getAsJsonArray("attacks");
        if (attacks == null || attacks.isEmpty()) throw new IllegalArgumentException("This preset has no attacks.");
        original = pack.presets.containsKey(id) ? id : "";
        name = original.isEmpty() ? id.substring(id.lastIndexOf(':') + 1).replace('/', '_')
                : original.substring(PresetPack.PREFIX.length());
        pack.links.forEach((item, parent) -> { if (parent.equals(original)) targets.add(item); });
    }

    JsonObject attack() {
        return attacks.get(index).getAsJsonObject();
    }

    void move(int delta) {
        var other = attacks.set(index + delta, attack());
        attacks.set(index, other);
        index += delta;
        dirty = true;
    }

    void duplicate() {
        attacks.asList().add(index + 1, attack().deepCopy());
        index++;
        dirty = true;
    }

    static String value(JsonObject obj, String key) {
        if (obj.has(key)) return obj.get(key).isJsonNull() ? "" : obj.get(key).getAsString();
        return defaultValue(key);
    }

    static String defaultValue(String key) {
        return switch (key) {
            case "damage_multiplier", "attack_speed_multiplier", "stamina_cost_multiplier" -> "1";
            case "angle", "upswing", "range_bonus", "x_addition", "y_addition", "z_addition",
                    "local_yaw", "pitch_addition", "roll_set" -> "0";
            default -> "";
        };
    }

    static double attackLimit(String key) {
        return switch (key) {
            case "upswing" -> 1;
            case "angle" -> 360;
            case "attack_speed_multiplier", "stamina_cost_multiplier" -> Float.MAX_VALUE;
            default -> Double.MAX_VALUE;
        };
    }

    static String step(String key, String text, int direction, boolean fine) {
        double current = Double.parseDouble(text.isBlank() || text.equals(".") ? defaultValue(key) : text);
        double amount = key.equals("angle") ? (fine ? 5 : 15) : (fine ? 0.05 : 0.1);
        var next = BigDecimal.valueOf(current).add(BigDecimal.valueOf(direction * amount))
                .max(BigDecimal.ZERO).min(BigDecimal.valueOf(attackLimit(key)));
        return next.doubleValue() == current ? text : next.stripTrailingZeros().toPlainString();
    }

    static void putNumber(JsonObject obj, String key, String text) {
        try {
            double n = Double.parseDouble(text);
            if (Double.isFinite(n)) {
                obj.addProperty(key, n);
                return;
            }
        } catch (NumberFormatException ignored) {
            // Keep intermediate input such as "-" until validation.
        }
        obj.addProperty(key, text);
    }

    private static double number(JsonObject obj, String key) {
        if (!obj.has(key)) return Double.parseDouble(value(obj, key));
        if (!obj.getAsJsonPrimitive(key).isNumber()
                || !Double.isFinite(obj.get(key).getAsDouble()))
            throw new IllegalArgumentException(key + " must be a finite number.");
        return obj.get(key).getAsDouble();
    }

    private static void resource(String id) {
        if (id.isBlank() || Identifier.tryParse(id) == null) throw new IllegalArgumentException("Invalid ID " + id);
    }

    static void validatePlacement(JsonObject part) {
        if (value(part, "particle_type").isBlank()) throw new IllegalArgumentException("Select a trail type.");
        for (var key : TrailEditor.OFFSETS)
            if (!Float.isFinite((float) number(part, key))) throw new IllegalArgumentException(key);
    }

    WeaponAttributes validate() throws Exception {
        if (attributes.has("trail_appearance")) {
            var trail = attributes.getAsJsonObject("trail_appearance");
            if (!trail.has("conditional")) trail.add("conditional", new JsonObject());
            if (!trail.has("default_appearance")) trail.add("default_appearance", new JsonObject());
            var style = trail.getAsJsonObject("default_appearance");
            for (String layer : new String[]{"primary", "secondary"}) {
                if (!style.has(layer)) continue;
                var color = style.getAsJsonObject(layer).getAsJsonPrimitive("color_rgba");
                if (color != null && (!color.isNumber() || color.getAsLong() < 0 || color.getAsLong() > 0xffffffffL))
                    throw new IllegalArgumentException("Enter an 8-digit RRGGBBAA trail color.");
            }
        }
        if (attributes.has("range_bonus")) number(attributes, "range_bonus");
        for (String key : new String[]{"pose", "off_hand_pose"})
            if (!value(attributes, key).isEmpty()) resource(value(attributes, key));
        if (Bcl.EXTENSION && !value(attributes, "two_handed_pose").isEmpty())
            resource(value(attributes, "two_handed_pose"));
        for (int i = 0; i < attacks.size(); i++) {
            JsonObject a = attacks.get(i).getAsJsonObject();
            try {
                resource(value(a, "animation"));
                WeaponAttributes.HitBoxShape.valueOf(value(a, "hitbox"));
                if (number(a, "damage_multiplier") < 0 || number(a, "angle") < 0
                        || number(a, "angle") > 360 || number(a, "upswing") < 0 || number(a, "upswing") > 1)
                    throw new IllegalArgumentException("Damage must be ≥ 0, angle 0–360 and upswing 0–1.");
                if (a.has("conditions")) for (var cond : a.getAsJsonArray("conditions"))
                    WeaponAttributes.Condition.valueOf(cond.getAsString());
                if (a.has("swing_sound")) resource(value(a.getAsJsonObject("swing_sound"), "id"));
                if (Bcl.EXTENSION) {
                    float speed = (float) number(a, "attack_speed_multiplier");
                    float stamina = (float) number(a, "stamina_cost_multiplier");
                    if (!Float.isFinite(speed) || speed < 0 || !Float.isFinite(stamina) || stamina < 0)
                        throw new IllegalArgumentException("Attack speed and stamina cost must be ≥ 0.");
                    String type = value(a, "damage_type");
                    if (!type.isEmpty()) resource(type);
                }
                if (a.has("trail_particles")) for (var element : a.getAsJsonArray("trail_particles"))
                    validatePlacement(element.getAsJsonObject());
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("Attack " + (i + 1) + " · " + ex.getMessage(), ex);
            }
        }
        var result = WeaponAttributesHelper.decode(new StringReader(root.toString())).attributes();
        WeaponAttributesHelper.validate(result);
        return result;
    }
}
