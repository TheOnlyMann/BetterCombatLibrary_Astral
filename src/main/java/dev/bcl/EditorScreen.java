package dev.bcl;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.bettercombat.api.WeaponAttributes;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvent;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.Set;
import java.util.ArrayDeque;

final class EditorScreen extends Screen {
    final Bcl session;
    private final List<Label> labels = new ArrayList<>();
    private final List<Icon> icons = new ArrayList<>();
    private record Label(int x, int y, String text) {}
    private record Icon(int x, int y, ItemStack stack, boolean linked) {}
    private static final int ANIMATIONS = 4, SOUNDS = 5, CONDITIONS = 6, TRAILS = 7, COLORS = 8,
            TRAIL_PRESETS = 9, PREVIEW_WEAPON = 10, DAMAGE_TYPES = 11;
    final MotionPreview motion = new MotionPreview();
    private boolean showList;
    private String lastAnimation;
    private long lastClick;
    private final ArrayDeque<String> folders = new ArrayDeque<>();
    private final TrailEditor trails = new TrailEditor(this);
    private List<String> sounds = List.of();
    private PositionedSoundInstance playing;
    private int left, span, tab, page, first;
    private String query = "";
    private boolean assignedOnly;

    EditorScreen(Bcl session) {
        super(Text.literal("Better Combat Library"));
        this.session = session;
    }

    ButtonWidget button(int x, int y, int w, String title, Runnable action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(title), b -> {
            try { action.run(); }
            catch (RuntimeException e) { session.error(e); }
        }).dimensions(left + x, y, w, 19).build());
    }

    TextFieldWidget field(int x, int y, int w, String label, String value, Consumer<String> change) {
        labels.add(new Label(x, y, label));
        var box = new TextFieldWidget(textRenderer, left + x + 1, y + (compactAttacks() ? 10 : 12), w - 2, 17, Text.literal(label));
        box.setMaxLength(256);
        box.setText(value);
        box.setChangedListener(change);
        return addDrawableChild(box);
    }

    private boolean compactAttacks() {
        return tab == 2 && Bcl.EXTENSION && height < 265;
    }

    private TextFieldWidget optionalField(int x, int y, int w, String label, String value, String fallback,
                                          String stepKey, Consumer<String> change) {
        int size = stepKey == null ? 18 : Math.clamp((w - 32) / 3, 10, 18);
        int controls = (size + 1) * (stepKey == null ? 1 : 3);
        var box = field(x, y, w - controls, label, value, change);
        box.setPlaceholder(Text.literal(fallback).withColor(0x999999));
        if (stepKey != null) {
            box.setTextPredicate(v -> {
                if (v.isEmpty() || v.equals(".")) return true;
                try {
                    double n = Double.parseDouble(v);
                    return n >= 0 && n <= Draft.attackLimit(stepKey);
                } catch (NumberFormatException e) {
                    return false;
                }
            });
            int start = x + w - controls + 1;
            adjustButton(start, size, box, stepKey, 1);
            adjustButton(start + size + 1, size, box, stepKey, -1);
        }
        var reset = button(x + w - size, box.getY() - 1, size, "×", () -> box.setText(""));
        reset.setTooltip(Tooltip.of(Text.literal("Reset " + label + " · Omit from JSON")));
        String hint = switch (stepKey) {
            case "attack_speed_multiplier" -> "Attack speed multiplier";
            case "stamina_cost_multiplier" -> "Stamina cost multiplier · Requires Stamina Attributes in combat.";
            case null, default -> null;
        };
        Consumer<String> update = v -> {
            reset.active = !v.isBlank();
            String tip = textRenderer.getWidth(v) > box.getWidth() - 8 ? v : hint;
            box.setTooltip(tip == null ? null : Tooltip.of(Text.literal(tip)));
        };
        update.accept(value);
        box.setChangedListener(v -> {
            update.accept(v);
            change.accept(v);
        });
        return box;
    }

    private void adjustButton(int x, int width, TextFieldWidget box, String key, int direction) {
        String sign = direction > 0 ? "+" : "−";
        var button = button(x, box.getY() - 1, width, sign, () -> {
            String next = Draft.step(key, box.getText(), direction, hasShiftDown());
            if (!next.equals(box.getText())) box.setText(next);
        });
        String step = key.equals("angle") ? "15° · Shift " + sign + "5°" : "0.1 · Shift " + sign + "0.05";
        button.setTooltip(Tooltip.of(Text.literal(box.getMessage().getString() + " " + sign + step)));
    }

    TextFieldWidget property(int x, int y, int w, String label, JsonObject obj, String key, boolean number) {
        Consumer<String> change = v -> {
            if (v.isBlank()) obj.remove(key);
            else if (number) Draft.putNumber(obj, key, v);
            else obj.addProperty(key, v.trim());
            if (tab == TRAILS || (!showList && (key.equals("animation") || key.equals("upswing")
                    || key.equals("angle") || key.equals("attack_speed_multiplier")))) motion.replay(connected());
            session.draft.dirty = true;
        };
        if (key.equals("animation")) return field(x, y, w, label, Draft.value(obj, key), change);
        return optionalField(x, y, w, label, obj.has(key) ? Draft.value(obj, key) : "",
                number ? Draft.defaultValue(key) : "Default", number && tab == 2 ? key : null, change);
    }

    private void open(int target) {
        if (target != SOUNDS) stopSound();
        if (target == SOUNDS) {
            sounds = client.getSoundManager().getKeys().stream().map(Identifier::toString)
                    .sorted(java.util.Comparator.comparing((String s) -> !s.startsWith("bettercombat:"))
                            .thenComparing(s -> s)).toList();
        }
        if (target == TRAILS && tab != COLORS && tab != TRAIL_PRESETS) trails.index = 0;
        if (target == 2) showList = false;
        tab = target;
        page = 0;
        query = "";
        assignedOnly = target == PREVIEW_WEAPON && !connected().isEmpty();
        clearAndInit();
    }

    @Override protected void init() {
        span = Math.min(width - 16, 520);
        left = (width - span) / 2;
        labels.clear();
        icons.clear();
        Draft d = session.draft;
        String[] tabs = {"Library", "Properties", "Attacks " + d.attacks.size(), "Weapons " + connected().size()};
        int col = span / 4;
        for (int i = 0; i < tabs.length; i++) {
            int target = i;
            button(i * col, 21, col - 2, tabs[i], () -> open(target)).active = tab != i;
        }
        if (tab == 0 || itemGrid() || tab == ANIMATIONS || tab == SOUNDS || tab == TRAIL_PRESETS || tab == DAMAGE_TYPES) browser();
        if (tab == 1) properties(d);
        if (tab == 2) combo(d);
        if (tab == CONDITIONS) conditions(d);
        if (tab == TRAILS) {
            int side = span * 2 / 5;
            motion.layout(left, 68, side, 101, d, connected(), true);
            addDrawable((ctx, mx, my, delta) -> motion.render(ctx));
            trails.edit(d, span, side + 5, () -> open(TRAIL_PRESETS), () -> open(COLORS), () -> open(2));
        }
        if (tab == COLORS) trails.colors(d, span, () -> open(TRAILS));
        int y = height - 25;
        button(0, y, col - 2, "Reload", () -> session.reload(false)).active = !session.busy;
        button(col, y, col - 2, "Save & apply", () -> save(d)).active = !session.busy;
        var test = button(col * 2, y, col - 2, "Test held", session::preview);
        test.active = !session.busy;
        test.setTooltip(Tooltip.of(Text.literal("Temporarily applies to all items with the same ID as your main hand item. Leaves files unchanged.")));
        button(col * 3, y, col - 2, "End test", session::reset).active = session.testing();
    }

    void update() {
        if (client != null && client.currentScreen == this) clearAndInit();
    }

    private void confirm(String message, Runnable accept) {
        client.setScreen(new ConfirmScreen(ok -> {
            client.setScreen(this);
            if (ok) {
                try { accept.run(); }
                catch (RuntimeException e) { session.error(e); }
            }
        }, Text.literal("BCL"), Text.literal(message)));
    }

    private void choose(String id) {
        Runnable select = () -> {
            session.select(id);
            first = 0;
            open(id.isEmpty() ? 1 : 2);
        };
        if (session.draft.dirty) confirm("Discard unsaved changes and open this preset?", select);
        else select.run();
    }

    private void save(Draft d) {
        String id = PresetPack.id(d.name);
        if (!id.equals(d.original) && session.library.containsKey(id))
            throw new IllegalArgumentException("Name already in use. Open it from Library or choose another name.");
        var moved = d.targets.stream().filter(item -> session.pack.links.containsKey(item)
                && !id.equals(session.pack.links.get(item))).toList();
        if (!moved.isEmpty()) {
            String item = moved.getFirst();
            confirm(moved.size() + " links will change. " + item + " (" + session.pack.links.get(item)
                    + " → " + id + ")", session::save);
        } else session.save();
    }

    private void properties(Draft d) {
        var a = d.attributes;
        int half = span / 2;
        field(0, 48, half - 3, "Name · bcl:presets/", d.name, v -> { d.name = v; d.dirty = true; });
        property(half, 48, half, "Category", a, "category", false);
        property(0, 84, half - 3, "Range bonus", a, "range_bonus", true);
        boolean two = a.has("two_handed") && a.get("two_handed").getAsBoolean();
        button(half, 94, half, two ? "Two-handed" : "One-handed", () -> {
            a.addProperty("two_handed", !two);
            d.dirty = true;
            clearAndInit();
        });
        property(0, 120, span, "Pose", a, "pose", false);
        property(0, 156, half - 3, "Off-hand pose", a, "off_hand_pose", false);
        if (Bcl.EXTENSION) property(half, 156, half, "Two-handed pose", a, "two_handed_pose", false);
    }

    private void combo(Draft d) {
        int side = Math.min(196, Math.min(span * 2 / 5, Math.max(100, span - 258)));
        int x = side + 6, w = span - x;
        int y = height - 86;
        if (showList) {
            attackList(d, side);
        } else {
            motion.layout(left, 46, side, y - 48, d, connected(), false);
            addDrawable((ctx, mx, my, delta) -> motion.render(ctx));
            var stack = motion.stack();
            button(side - 23, 48, 21, stack.isEmpty() ? "?" : "", () -> open(PREVIEW_WEAPON))
                    .setTooltip(Tooltip.of(Text.literal("Choose preview weapon" +
                            (stack.isEmpty() ? "" : "\n" + stack.getName().getString()))));
            icons.add(new Icon(left + side - 21, 49, stack, false));
        }
        int edge = (side - 48) / 2;
        navigationButton(0, y, edge, edge >= 50 ? "Previous" : "<", -1);
        navigationButton(side - edge, y, edge, edge >= 50 ? "Next" : ">", 1);
        button(edge + 1, y, side - edge * 2 - 2, showList ? "View" : "Replay", () -> {
            if (showList) open(tab);
            else motion.replay(connected());
        });
        int q = (side - 42) / 4;
        navigationButton(0, y + 21, q, "↑", -1);
        navigationButton(q, y + 21, q, "↓", 1);
        button(2 * q, y + 21, side - 4 * q, (d.index + 1) + "/" + d.attacks.size(), () -> {
            showList = !showList;
            clearAndInit();
        }).setTooltip(Tooltip.of(Text.literal(showList ? "Show motion" : "Show attack list")));
        button(side - 2 * q, y + 21, q, "+", () -> { d.duplicate(); clearAndInit(); })
                .setTooltip(Tooltip.of(Text.literal("Duplicate attack")));
        button(side - q, y + 21, q, "−", () -> {
            d.attacks.remove(d.index);
            d.index = Math.min(d.index, d.attacks.size() - 1);
            d.dirty = true;
            clearAndInit();
        }).active = d.attacks.size() > 1;
        JsonObject a = d.attack();
        boolean compact = compactAttacks();
        int shapeY = compact ? 72 : 79;
        property(x, compact ? 43 : 46, w - 23, "Animation", a, "animation", false);
        button(span - 21, compact ? 52 : 57, 21, "…", () -> open(ANIMATIONS))
                .setTooltip(Tooltip.of(Text.literal("Find animation")));
        var shapes = Arrays.asList(WeaponAttributes.HitBoxShape.values());
        String hitbox = Draft.value(a, "hitbox");
        button(x, shapeY, w - 55, hitbox, () -> {
            int i = shapes.indexOf(WeaponAttributes.HitBoxShape.valueOf(hitbox));
            a.addProperty("hitbox", shapes.get((i + 1) % shapes.size()).name());
            d.dirty = true;
            clearAndInit();
        });
        button(span - 53, shapeY, 53, motion.hitbox.mode.name(), () -> {
            motion.hitbox.mode = switch (motion.hitbox.mode) {
                case Never -> AttackPreview.Mode.Always;
                case Always -> AttackPreview.Mode.Active;
                case Active -> AttackPreview.Mode.Never;
            };
            clearAndInit();
        }).setTooltip(Tooltip.of(Text.literal("Attack hitbox · Never / Always / Active (hit tick)\nCyan box · Gold range and angle")));
        int third = w / 3;
        int row = compact ? 93 : 102;
        int step = compact ? 29 : 33;
        property(x, row, third - 2, "Damage ×", a, "damage_multiplier", true);
        property(x + third, row, third - 2, "Angle", a, "angle", true);
        property(x + 2 * third, row, w - 2 * third, "Upswing", a, "upswing", true);
        row += step;
        if (Bcl.EXTENSION) {
            int col = Math.min(third, Math.max(78, w * 28 / 100));
            property(x, row, col - 2, "Speed ×", a, "attack_speed_multiplier", true);
            property(x + col, row, col - 2, "Stamina ×", a, "stamina_cost_multiplier", true);
            property(x + col * 2, row, w - col * 2 - 21, "Damage type", a, "damage_type", false);
            button(span - 19, row + (compact ? 9 : 11), 19, "…", () -> open(DAMAGE_TYPES))
                    .setTooltip(Tooltip.of(Text.literal("Find damage type")));
            row += step;
        }
        var sound = a.has("swing_sound") ? a.getAsJsonObject("swing_sound") : new JsonObject();
        optionalField(x, row, w - 78, "Swing sound", Draft.value(sound, "id"), "None", null, v -> {
            if (v.isBlank()) {
                stopSound();
                sound.remove("id");
                a.remove("swing_sound");
            } else { sound.addProperty("id", v.trim()); a.add("swing_sound", sound); }
            d.dirty = true;
        });
        int soundY = row + (compact ? 9 : 11);
        button(span - 76, soundY, 37, "Find", () -> open(SOUNDS));
        button(span - 38, soundY, 38, "Play", () -> play(Draft.value(sound, "id")));
        int count = a.has("conditions") ? a.getAsJsonArray("conditions").size() : 0;
        row += compact ? 29 : 38;
        button(x, row, w / 2 - 2, "Conditions " + count, () -> open(CONDITIONS));
        button(x + w / 2, row, w - w / 2, "Trails", () -> open(TRAILS));
    }

    private void selectAttack(int index) {
        Draft d = session.draft;
        if (index < 0 || index >= d.attacks.size()) return;
        d.index = index;
        open(tab);
    }

    private void navigationButton(int x, int y, int width, String title, int step) {
        Draft d = session.draft;
        int index = d.index + step;
        var b = button(x, y, width, title, () -> selectAttack(index));
        b.active = index >= 0 && index < d.attacks.size();
        b.setTooltip(Tooltip.of(Text.literal(step < 0 ? "Previous attack" : "Next attack")));
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (tab == 2 && modifiers == 0 && !(getFocused() instanceof TextFieldWidget)
                && (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN)) {
            selectAttack(session.draft.index + (keyCode == GLFW.GLFW_KEY_UP ? -1 : 1));
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void attackList(Draft d, int side) {
        int half = side / 2;
        button(0, height - 107, half - 1, "Move up", () -> { d.move(-1); clearAndInit(); }).active = d.index > 0;
        button(half, height - 107, side - half, "Move down", () -> { d.move(1); clearAndInit(); })
                .active = d.index + 1 < d.attacks.size();
        int rows = (height - 153) / 20;
        first = Math.clamp(first, Math.max(0, d.index - rows + 1), d.index);
        for (int i = first; i < Math.min(first + rows, d.attacks.size()); i++) {
            int index = i;
            String animation = Draft.value(d.attacks.get(i).getAsJsonObject(), "animation");
            String name = animation.substring(animation.indexOf(':') + 1).replace("one_handed_", "").replace("two_handed_", "");
            var row = button(0, 46 + (i - first) * 20, side, (i + 1) + " " + textRenderer.trimToWidth(name, side - 28),
                    () -> selectAttack(index));
            row.active = i != d.index;
            row.setTooltip(Tooltip.of(Text.literal(animation)));
        }
    }

    private boolean hasViewer() {
        return tab == ANIMATIONS || tab == TRAILS || (tab == 2 && !showList);
    }

    @Override public void tick() {
        if (hasViewer()) motion.tick();
        if (tab == ANIMATIONS && motion.finished()) motion.preview(connected(), motion.animationId);
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (tab == ANIMATIONS && (button != 0 || mx < left + browserLeft() || my < 78)) lastAnimation = null;
        if (super.mouseClicked(mx, my, button)) return true;
        return hasViewer() && button == 0 && motion.startDrag(mx, my);
    }

    @Override public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (hasViewer() && button == 0 && motion.drag(dx, dy)) return true;
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override public boolean mouseReleased(double mx, double my, int button) {
        if (button == 0) motion.release();
        return super.mouseReleased(mx, my, button);
    }

    private Set<String> connected() {
        return session.index.visible(session.draft, session.pack);
    }

    private void stopSound() {
        if (playing != null) client.getSoundManager().stop(playing);
        playing = null;
    }

    @Override public void removed() {
        stopSound();
        super.removed();
    }

    private void play(String id) {
        stopSound();
        var key = Identifier.tryParse(id);
        var manager = client.getSoundManager();
        if (key == null || manager.get(key) == null) {
            session.message("Sound unavailable.");
            return;
        }
        var sound = session.draft.attack().getAsJsonObject("swing_sound");
        float volume = sound != null && sound.has("volume") ? sound.get("volume").getAsFloat() : 1f;
        float pitch = sound != null && sound.has("pitch") ? sound.get("pitch").getAsFloat() : 1f;
        playing = PositionedSoundInstance.master(SoundEvent.of(key), pitch, Math.clamp(volume, 0f, 1f));
        manager.play(playing);
        session.message("Playing · " + id);
    }

    private void conditions(Draft d) {
        var attack = d.attack();
        var selected = attack.has("conditions") ? attack.getAsJsonArray("conditions") : new JsonArray();
        labels.add(new Label(0, 49, "All selected conditions must be met."));
        int i = 0;
        for (var condition : WeaponAttributes.Condition.values()) {
            String label = switch (condition) {
                case NOT_DUAL_WIELDING -> "No dual wielding";
                case DUAL_WIELDING_ANY -> "Dual wielding";
                case DUAL_WIELDING_SAME -> "Same item in both hands";
                case DUAL_WIELDING_SAME_CATEGORY -> "Same category in both";
                case NO_OFFHAND_ITEM -> "Empty off hand";
                case OFF_HAND_SHIELD -> "Off-hand shield";
                case MAIN_HAND_ONLY -> "Main hand only";
                case OFF_HAND_ONLY -> "Off hand only";
                case MOUNTED -> "Mounted";
                case NOT_MOUNTED -> "Not mounted";
            };
            var value = new com.google.gson.JsonPrimitive(condition.name());
            boolean checked = selected.contains(value);
            button(i % 2 * (span / 2), 64 + i / 2 * 21, span / 2 - 2, (checked ? "[x] " : "[ ] ") + label, () -> {
                if (checked) selected.remove(value); else selected.add(value);
                if (selected.isEmpty()) attack.remove("conditions"); else attack.add("conditions", selected);
                d.dirty = true;
                clearAndInit();
            }).setTooltip(Tooltip.of(Text.literal(condition.name())));
            i++;
        }
        button(0, 174, span / 2 - 2, "Clear all", () -> {
            attack.remove("conditions");
            d.dirty = true;
            clearAndInit();
        }).active = !selected.isEmpty();
        button(span / 2, 174, span / 2, "Back", () -> open(2));
    }

    private boolean itemGrid() {
        return tab == 3 || tab == PREVIEW_WEAPON;
    }

    private int browserLeft() {
        return tab == ANIMATIONS ? span * 2 / 5 + 5 : 0;
    }

    private void animationViewer() {
        int w = browserLeft() - 5;
        motion.layout(left, 74, w, height - 152, session.draft, connected(), false);
        addDrawable((ctx, mx, my, delta) -> {
            motion.render(ctx);
            animationName(ctx, 45, "Current", Draft.value(session.draft.attack(), "animation"), mx, my);
            animationName(ctx, height - 75, "Preview", motion.animationId, mx, my);
        });
    }

    private void animationName(DrawContext ctx, int y, String label, String id, int mx, int my) {
        int w = motion.width;
        int split = id.indexOf(':');
        if (split > 0) label += " · " + id.substring(0, split);
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(label, w), left, y, 0xffda83);
        String name = id.substring(split + 1).replace('_', ' ');
        String firstLine = textRenderer.trimToWidth(name, w);
        if (firstLine.length() < name.length() && firstLine.lastIndexOf(' ') > 0)
            firstLine = firstLine.substring(0, firstLine.lastIndexOf(' '));
        String rest = name.substring(firstLine.length()).stripLeading();
        ctx.drawTextWithShadow(textRenderer, firstLine, left, y + 10, 0xffffff);
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(rest, w, true), left, y + 19, 0xffffff);
        if (mx >= left && mx < left + w && my >= y && my < y + 29)
            ctx.drawTooltip(textRenderer, Text.literal(id), mx, my);
    }

    private void chooseAnimation(String id) {
        long now = Util.getMeasuringTimeMs();
        if (id.equals(lastAnimation) && now - lastClick <= 300) {
            var d = session.draft;
            if (!id.equals(Draft.value(d.attack(), "animation"))) {
                d.attack().addProperty("animation", id);
                d.dirty = true;
            }
            open(2);
            return;
        }
        lastAnimation = id;
        lastClick = now;
        motion.preview(connected(), id);
    }

    private void browser() {
        if (tab == ANIMATIONS) animationViewer();
        boolean nested = tab == 0 && !folders.isEmpty();
        int right = itemGrid() || tab == SOUNDS || tab == TRAIL_PRESETS || nested ? 146 : 76;
        String label = switch (tab) {
            case ANIMATIONS -> "Find animation";
            case PREVIEW_WEAPON -> "Choose preview weapon";
            case TRAIL_PRESETS -> "Find trail preset";
            case SOUNDS -> "Find sound · " + sounds.size();
            case DAMAGE_TYPES -> "Find damage type";
            case 3 -> "Green saved / Blue linked";
            default -> nested ? folderTitle(folders.peek()) : "Find preset or weapon ID";
        };
        int fieldWidth = span - browserLeft() - right - 4;
        field(browserLeft(), 44, fieldWidth, textRenderer.trimToWidth(label, fieldWidth), query, v -> {
            query = v;
            page = 0;
            filter();
        });
        if (tab == TRAIL_PRESETS) {
            trails.loadPresets();
            button(span - right, 54, 72, "Paste JSON", () -> {
                trails.paste(client.keyboard.getClipboard());
                open(TRAILS);
            }).setTooltip(Tooltip.of(Text.literal("Replace this attack's trail with a trail_particles array.")));
            button(span - 74, 54, 74, "Back", () -> open(TRAILS));
        } else if (tab == ANIMATIONS || tab == SOUNDS || tab == DAMAGE_TYPES) {
            if (tab == SOUNDS) button(span - right, 54, 72, "Stop", this::stopSound);
            button(span - 74, 54, 74, "Back", () -> open(2));
        } else if (tab == 0) {
            if (nested) button(span - right, 54, 68, "Up", () -> { folders.pop(); open(0); });
            button(span - 76, 54, 76, "+ New", () -> choose(""));
        } else {
            button(span - right, 54, 72, assignedOnly ? "Show all" : "Linked only", () -> {
                assignedOnly = !assignedOnly;
                page = 0;
                clearAndInit();
            });
            if (tab == PREVIEW_WEAPON) button(span - 72, 54, 72, "Back", () -> open(2));
            else button(span - 72, 54, 72, "Add held", () -> {
                ItemStack stack = client.player.getMainHandStack();
                if (!stack.isEmpty()) toggle(Registries.ITEM.getId(stack.getItem()).toString(), true);
            });
        }
        filter();
    }

    private String folderTitle(String id) {
        if (id.startsWith("#")) return id.substring(1);
        return id.startsWith("@") ? "Item presets · " + id.substring(1) : id;
    }

    private void libraryRow(String id, int y) {
        var children = session.index.children.getOrDefault(id, List.of());
        var weapons = session.index.linked.getOrDefault(id, Set.of());
        Runnable enter = () -> { folders.push(id); open(0); };
        if (id.startsWith("@") || id.startsWith("#")) {
            button(0, y, span, "> " + folderTitle(id) + " (" + children.size() + ")", enter);
            return;
        }
        int offset = children.isEmpty() ? 0 : 48;
        if (offset > 0) button(0, y, offset - 2, "> " + children.size(), enter)
                .setTooltip(Tooltip.of(Text.literal("View derived presets")));
        int iconWidth = Math.min(3, weapons.size()) * 18;
        String title = textRenderer.trimToWidth(id, span - offset - iconWidth - 50);
        if (!weapons.isEmpty()) title += " (" + weapons.size() + ")";
        button(offset, y, span - offset - iconWidth, title, () -> choose(id))
                .setTooltip(Tooltip.of(Text.literal(id + (weapons.isEmpty() ? "" : "\nItems including derived presets · " + weapons.size()))));
        int pos = span - 18;
        for (String item : weapons) {
            icon(item, pos, y, false);
            pos -= 18;
            if (pos < span - iconWidth) break;
        }
    }

    private void toggle(String id, boolean add) {
        Draft d = session.draft;
        if (add) d.targets.add(id); else d.targets.remove(id);
        d.dirty = true;
        clearAndInit();
    }

    private void filter() {
        lastAnimation = null;
        int start = browserLeft();
        for (var e : List.copyOf(children())) if (e instanceof ButtonWidget b && b.getY() >= 78 && b.getY() < height - 30) remove(b);
        icons.clear();
        String match = query.toLowerCase(Locale.ROOT);
        var connected = connected();
        java.util.Collection<String> source = switch (tab) {
            case ANIMATIONS -> session.animations;
            case SOUNDS -> sounds;
            case DAMAGE_TYPES -> client.world.getRegistryManager().get(RegistryKeys.DAMAGE_TYPE)
                    .getIds().stream().map(Identifier::toString).sorted().toList();
            case TRAIL_PRESETS -> trails.presets.keySet();
            case 0 -> match.isEmpty() ? session.index.children.getOrDefault(folders.isEmpty() ? "" : folders.peek(), List.of())
                    : session.library.keySet();
            default -> assignedOnly ? connected : session.items.keySet();
        };
        var matches = source.stream().filter(id -> id.contains(match) || (itemGrid() && session.items.getOrDefault(id, "")
                .toLowerCase(Locale.ROOT).contains(match)) || (tab == 0 && session.index.linked.getOrDefault(id, Set.of())
                .stream().anyMatch(item -> item.contains(match)))).toList();
        int cols = itemGrid() ? span / 22 : 1;
        int perPage = Math.max(1, (height - 145) / 22) * cols;
        int last = Math.max(0, (matches.size() - 1) / perPage);
        page = Math.min(page, last);
        for (int i = 0; i < perPage && page * perPage + i < matches.size(); i++) {
            String id = matches.get(page * perPage + i);
            int x = (i % cols) * 22, y = 78 + (i / cols) * 22;
            if (tab == SOUNDS) {
                button(0, y, span - 46, textRenderer.trimToWidth(id, span - 54), () -> {
                    var attack = session.draft.attack();
                    if (!attack.has("swing_sound")) attack.add("swing_sound", new JsonObject());
                    attack.getAsJsonObject("swing_sound").addProperty("id", id);
                    session.draft.dirty = true;
                    open(2);
                }).setTooltip(Tooltip.of(Text.literal(id)));
                button(span - 44, y, 44, "Play", () -> play(id));
            } else if (tab == DAMAGE_TYPES) {
                button(0, y, span, textRenderer.trimToWidth(id, span - 10), () -> {
                    session.draft.attack().addProperty("damage_type", id);
                    session.draft.dirty = true;
                    open(2);
                }).setTooltip(Tooltip.of(Text.literal(id)));
            } else if (tab == TRAIL_PRESETS) {
                button(0, y, span, textRenderer.trimToWidth(id, span - 10), () -> {
                    trails.apply(trails.presets.get(id));
                    open(TRAILS);
                }).setTooltip(Tooltip.of(Text.literal(id)));
            } else if (tab == ANIMATIONS) {
                String title = id.substring(id.indexOf(':') + 1);
                if (textRenderer.getWidth(title) > span - start - 10)
                    title = "…" + textRenderer.trimToWidth(title, span - start - 20, true);
                button(start, y, span - start, title, () -> chooseAnimation(id))
                        .setTooltip(Tooltip.of(Text.literal(id + "\nClick to preview · Double-click to apply")));
            } else if (tab == 0) {
                libraryRow(id, y);
            } else if (tab == PREVIEW_WEAPON) {
                button(x, y, 21, "", () -> {
                    motion.select(id);
                    open(2);
                }).setTooltip(Tooltip.of(Text.literal(session.items.get(id) + "\n" + id)));
                icon(id, x + 1, y, connected.contains(id));
            } else {
                boolean selected = session.draft.targets.contains(id);
                var b = button(x, y, 21, "", () -> toggle(id, !selected));
                icon(id, x + 1, y, connected.contains(id));
                b.setTooltip(Tooltip.of(Text.literal(session.items.getOrDefault(id, "?") + "\n" + id + "\n"
                        + session.index.owners.getOrDefault(id, "Default") + (selected ? "\nRemove from save targets"
                        : connected.contains(id) ? "\nLinked. Click to assign to this copy." : "\nAdd link"))));
            }
        }
        int y = height - 65;
        int arrow = tab == ANIMATIONS ? 25 : 45;
        button(start, y, arrow, "<", () -> { page--; filter(); }).active = page > 0;
        button(span - arrow, y, arrow, ">", () -> { page++; filter(); }).active = page < last;
        labels.removeIf(l -> l.y == y + 5);
        String pages = (page + 1) + " / " + (last + 1) + "    " + matches.size() + " found";
        labels.add(new Label(start + arrow + 6, y + 5, textRenderer.trimToWidth(pages, span - start - 2 * arrow - 10)));
    }

    private void icon(String id, int x, int y, boolean linked) {
        var item = Registries.ITEM.get(Identifier.of(id));
        icons.add(new Icon(left + x + 1, y + 1, item.getDefaultStack(), linked));
    }

    @Override public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta);
        var d = session.draft;
        String header = "BCL   " + (d.dirty ? "* " : "") + (d.name.isEmpty() ? "New preset" : d.name);
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(header, span - 96), left, 7, 0xffda83);
        if (session.testing()) ctx.drawTextWithShadow(textRenderer, "Test active", left + span - 80, 7, 0x65ffd0);
        for (Label l : labels) ctx.drawTextWithShadow(textRenderer, l.text, left + l.x, l.y, 0xeeeeee);
        for (Icon icon : icons) {
            ctx.drawItem(icon.stack, icon.x, icon.y);
            if (itemGrid() && icon.linked)
                ctx.drawBorder(icon.x - 2, icon.y - 1, 21, 19,
                        d.targets.contains(Registries.ITEM.getId(icon.stack.getItem()).toString()) ? 0xff5bffbb : 0xff80caff);
            if (tab == 0 && mx >= icon.x && mx < icon.x + 16 && my >= icon.y && my < icon.y + 16)
                ctx.drawItemTooltip(textRenderer, icon.stack, mx, my);
        }
        boolean hovering = hasViewer() && motion.contains(mx, my);
        String status = hovering ? "Drag horizontally to rotate or vertically to tilt"
                : tab == ANIMATIONS ? "Click to preview · Double-click to apply" : session.status;
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(status, span), left, height - 39,
                hovering ? 0xa8bed5 : session.color);
        if (my >= height - 42 && my < height - 26) ctx.drawTooltip(textRenderer, Text.literal(session.status), mx, my);
    }
}
