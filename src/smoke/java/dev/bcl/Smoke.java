package dev.bcl;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.bettercombat.logic.WeaponRegistry;
import net.bettercombat.logic.PlayerAttackHelper;
import net.bettercombat.client.particle.SlashParticleUtil;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.WorldPresets;
import net.minecraft.world.level.LevelInfo;
import org.lwjgl.glfw.GLFW;
import java.io.IOException;
import java.nio.file.Files;

public final class Smoke implements ClientModInitializer {
    private int phase;
    private int ticks;
    private int previewStep;
    private int trailStep;
    private java.nio.file.Path presetFile;
    private java.nio.file.attribute.FileTime presetTime;
    private Bcl editor;
    private double original;

    @Override public void onInitializeClient() {
        var version = FabricLoader.getInstance().getModContainer("bettercombat").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        check(version.startsWith("2.4.0+"), "Unexpected Better Combat " + version);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private static double damage() {
        return WeaponRegistry.getAttributes(Items.DIAMOND_SWORD.getDefaultStack()).attacks()[0].damageMultiplier();
    }

    private static void screenshot(MinecraftClient mc, String name) {
        ScreenshotRecorder.saveScreenshot(mc.runDirectory, name + ".png", mc.getFramebuffer(), ignored -> {});
    }

    private static void press(MinecraftClient mc, String label) {
        mc.currentScreen.children().stream().filter(w -> w instanceof ButtonWidget b && b.active
                && b.getMessage().getString().equals(label)).map(ButtonWidget.class::cast).findFirst()
                .orElseThrow(() -> new AssertionError("Missing button " + label)).onPress();
    }

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static void search(MinecraftClient mc, String query) {
        mc.currentScreen.children().stream().filter(TextFieldWidget.class::isInstance)
                .map(TextFieldWidget.class::cast).findFirst().orElseThrow().setText(query);
    }

    private static TextFieldWidget input(EditorScreen screen, String label) {
        return screen.children().stream().filter(TextFieldWidget.class::isInstance).map(TextFieldWidget.class::cast)
                .filter(field -> field.getMessage().getString().equals(label)).findFirst().orElseThrow();
    }

    private static void beside(EditorScreen screen, String label, String action) {
        var field = input(screen, label);
        screen.children().stream().filter(ButtonWidget.class::isInstance).map(ButtonWidget.class::cast)
                .filter(b -> b.active && b.getMessage().getString().equals(action)
                        && b.getY() == field.getY() - 1 && b.getX() > field.getX())
                .min(java.util.Comparator.comparingInt(ButtonWidget::getX)).orElseThrow().onPress();
    }

    private static void checkExtension(JsonObject attributes) {
        var attack = attributes.getAsJsonArray("attacks").get(0).getAsJsonObject();
        check(Draft.value(attributes, "two_handed_pose").equals("bettercombat:pose_two_handed_sword")
                && attack.get("attack_speed_multiplier").getAsFloat() == 1.25f
                && attack.get("stamina_cost_multiplier").getAsFloat() == 0.75f
                && Draft.value(attack, "damage_type").equals("minecraft:magic"), "Extension data lost");
    }

    private static void checkSteps(EditorScreen screen) {
        beside(screen, "Damage ×", "+");
        check(input(screen, "Damage ×").getText().equals("1.1"), "Step from implicit damage");
        beside(screen, "Damage ×", "×");
        for (String key : new String[]{"damage_multiplier", "upswing", "attack_speed_multiplier", "stamina_cost_multiplier"}) {
            check(Draft.step(key, "0.1", 1, true).equals("0.15"), "Fine step " + key);
            check(Draft.step(key, "0.05", -1, false).equals("0"), "Lower limit " + key);
        }
        beside(screen, "Angle", "−");
        check(input(screen, "Angle").getText().equals("105") && Draft.step("angle", "105", 1, true).equals("110")
                && Draft.step("angle", "355", 1, false).equals("360"), "Angle steps");
        beside(screen, "Angle", "+");
        var upswing = input(screen, "Upswing");
        upswing.setText("0.95");
        beside(screen, "Upswing", "+");
        upswing.setText("1.1");
        check(upswing.getText().equals("1"), "Upswing upper limit");
        if (!Bcl.EXTENSION) return;
        beside(screen, "Stamina ×", "−");
        check(input(screen, "Stamina ×").getText().equals("0.9"), "Stamina step");
        input(screen, "Speed ×").setText("0.1");
        beside(screen, "Speed ×", "−");
        screen.tick();
        check(input(screen, "Speed ×").getText().equals("0") && screen.motion.frame == -1, "Zero speed");
        beside(screen, "Speed ×", "+");
        check(screen.motion.frame < -1, "Speed preview did not restart");
    }

    private static void checkExtensionFields(EditorScreen screen, String... labels) {
        for (String label : labels) {
            boolean shown = screen.children().stream().anyMatch(w -> w instanceof TextFieldWidget field
                    && field.getMessage().getString().equals(label));
            check(shown == Bcl.EXTENSION, "Unexpected visibility for " + label);
        }
    }

    private void checkSelection(EditorScreen screen, int index, String suffix, String order) {
        String id = Draft.value(editor.draft.attack(), "animation");
        check(editor.draft.index == index && id.endsWith(suffix), "Wrong attack selected: " + id);
        check(screen.motion.animationId.equals(id), "Motion out of sync");
        check(screen.children().stream().anyMatch(w -> w instanceof TextFieldWidget field
                && field.getMessage().getString().equals("Animation") && field.getText().equals(id)), "Stale animation field");
        check(order.equals(editor.draft.attacks.toString()), "Navigation reordered attacks");
    }

    private boolean preview(MinecraftClient mc) {
        var screen = (EditorScreen) mc.currentScreen;
        var motion = screen.motion;
        int x = motion.x + motion.width / 2, y = motion.y + motion.height / 2;
        switch (previewStep++) {
            case 0 -> {
                check(motion.yaw == 145 && motion.stack().isOf(Items.DIAMOND_SWORD), "Default view");
                check(motion.stack() != mc.player.getMainHandStack(), "Preview shares held stack");
                check(dev.kosmx.playerAnim.minecraftApi.PlayerAnimationAccess.getPlayerAnimLayer(motion.player).isActive(),
                        "No animation on preview player");
                check(motion.trail.visible(2) && !motion.trail.visible(-1), "Default animation trail timing");
                screenshot(mc, "combo");
                var range = motion.hitbox;
                check(!range.visible(0) && !range.visible(10), "Never");
                press(mc, "Never");
                check(range.visible(-1) && range.visible(10), "Always");
                check(range.box.minZ == 0 && range.box.getLengthX() == range.box.getLengthZ() * 2, "Horizontal box");
                press(mc, "Replay");
                check(motion.frame < 0, "Replay must start before impact");
            }
            case 1 -> {
                check(motion.trail.visible(motion.frame), "Replay did not reach the trail");
                screenshot(mc, "motion-impact");
                press(mc, "Always");
                check(!motion.hitbox.visible(motion.frame), "Active during windup");
                while (motion.frame < 0) screen.tick();
                check(motion.hitbox.visible(motion.frame), "Missing active hit");
                screen.tick();
                check(!motion.hitbox.visible(motion.frame), "Active during recovery");
                press(mc, "Active");
                check(!editor.draft.dirty, "Overlay changed draft");
                check(screen.mouseClicked(x, y, 0), "Begin drag");
                screen.mouseDragged(x, y, 0, motion.width / 2.0, 0);
                check(motion.yaw == -35, "Half turn");
                screen.mouseDragged(x, y, 0, motion.width / 2.0, 0);
                check(motion.yaw == 145, "Full turn");
                screen.mouseDragged(x, y, 0, -motion.width / 4.0, 0);
                screen.mouseReleased(x, y, 0);
                screen.mouseDragged(x, y, 0, 10, 0);
                press(mc, "Replay");
                check(motion.yaw == 55, "Replay reset rotation or drag leaked");
            }
            case 2 -> {
                screenshot(mc, "motion-rotated");
                press(mc, "");
                search(mc, "simplyswords:diamond_katana");
                press(mc, "");
                check(Registries.ITEM.getId(motion.stack().getItem()).toString().equals("simplyswords:diamond_katana")
                        && editor.draft.targets.isEmpty() && !editor.draft.dirty
                        && mc.player.getMainHandStack().isOf(Items.DIAMOND_SWORD), "Preview weapon leaked");
                press(mc, "…");
                String id = "bettercombat:one_handed_slash_horizontal_left";
                search(mc, id);
                int rowX = motion.x + motion.width + 15;
                check(screen.mouseClicked(rowX, 86, 0), "Animation row");
                screen.mouseReleased(rowX, 86, 0);
                check(!editor.draft.dirty && motion.animationId.equals(id)
                        && Draft.value(editor.draft.attack(), "animation").endsWith("_right"), "Single click changed draft");
                for (int i = 0; i < 26; i++) screen.tick();
                check(!motion.finished() && motion.animationId.equals(id), "Animation did not loop");
            }
            case 3 -> {
                screenshot(mc, "animation-picker");
                press(mc, "Back");
                check(!editor.draft.dirty && motion.animationId.endsWith("_right"), "Back changed selection");
                press(mc, "+");
                press(mc, "…");
                String id = "bettercombat:one_handed_slash_horizontal_left";
                search(mc, id);
                int rowX = motion.x + motion.width + 15;
                for (int i = 0; i < 2; i++) {
                    check(screen.mouseClicked(rowX, 86, 0), "Double-click animation");
                    screen.mouseReleased(rowX, 86, 0);
                }
                check(Draft.value(editor.draft.attack(), "animation").equals(id), "Animation picker");
            }
            case 4 -> {
                screenshot(mc, "motion-katana");
                press(mc, "HORIZONTAL_PLANE");
                check(motion.hitbox.box.getLengthX() == motion.hitbox.box.getLengthZ() / 2, "Forward box");
                press(mc, "FORWARD_BOX");
                check(motion.hitbox.box.getLengthY() == motion.hitbox.box.getLengthZ() * 2, "Vertical box");
                var angle = screen.children().stream().filter(TextFieldWidget.class::isInstance)
                        .map(TextFieldWidget.class::cast).filter(b -> b.getMessage().getString().equals("Angle"))
                        .findFirst().orElseThrow();
                angle.setText("270");
                check(motion.hitbox.box.minZ == -motion.hitbox.box.maxZ, "Wide sweep must extend behind player");
                angle.setText("120");
                press(mc, "VERTICAL_PLANE");
                press(mc, "Previous");
                check(editor.draft.index == 0 && Draft.value(editor.draft.attack(), "animation").endsWith("_right"), "Previous");
                press(mc, "Next");
                check(editor.draft.index == 1 && motion.yaw == 55, "Next or rotation");
                String order = editor.draft.attacks.toString();
                press(mc, "↑");
                checkSelection(screen, 0, "_right", order);
                press(mc, "↓");
                checkSelection(screen, 1, "_left", order);
                screen.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
                checkSelection(screen, 1, "_left", order);
                screen.keyPressed(GLFW.GLFW_KEY_UP, 0, 0);
                checkSelection(screen, 0, "_right", order);
                screen.keyPressed(GLFW.GLFW_KEY_UP, 0, 0);
                checkSelection(screen, 0, "_right", order);
                screen.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
                checkSelection(screen, 1, "_left", order);
                press(mc, "2/2");
                press(mc, "Move up");
                check(editor.draft.index == 0 && !order.equals(editor.draft.attacks.toString())
                        && Draft.value(editor.draft.attack(), "animation").endsWith("_left"), "Move up");
                press(mc, "Move down");
                check(editor.draft.index == 1 && order.equals(editor.draft.attacks.toString()), "Move down");
            }
            case 5 -> {
                screenshot(mc, "attack-order");
                press(mc, "View");
                float upswing = 0.5f * net.bettercombat.BetterCombatMod.config.getUpswingMultiplier();
                checkExtensionFields(screen, "Speed ×", "Stamina ×", "Damage type");
                check(input(screen, "Damage ×").getText().isEmpty(), "Default became explicit");
                checkSteps(screen);
                input(screen, "Damage ×").setText("1");
                check(editor.draft.attack().has("damage_multiplier"), "Explicit default was omitted");
                beside(screen, "Damage ×", "×");
                check(!editor.draft.attack().has("damage_multiplier"), "Reset damage");
                beside(screen, "Upswing", "×");
                check(!editor.draft.attack().has("upswing") && motion.frame == -1, "Reset upswing");
                input(screen, "Upswing").setText("0.5");
                if (!Bcl.EXTENSION) {
                    var test = new Bcl();
                    test.library.put("base", JsonParser.parseString("""
                            {"attributes":{"two_handed_pose":"bettercombat:pose_two_handed_sword","attacks":[
                            {"attack_speed_multiplier":1.25,"damage_type":"minecraft:magic"}]}}
                            """).getAsJsonObject());
                    test.library.put("child", editor.draft.root);
                    test.index.parents.put("child", "base");
                    test.restoreExtension("child", java.util.Map.of("child", JsonParser.parseString("""
                            {"attacks":[{"attack_speed_multiplier":1,"stamina_cost_multiplier":0.75,"damage_type":""}]}
                            """).getAsJsonObject()));
                    checkExtension(editor.draft.attributes);
                    press(mc, "Properties");
                    checkExtensionFields(screen, "Two-handed pose");
                    press(mc, "Attacks 2");
                    press(mc, "Previous");
                    checkExtensionFields(screen, "Speed ×", "Stamina ×", "Damage type");
                    check(motion.frame == -Math.round(20 * upswing), "Extension timing active without mod");
                    return true;
                }
                press(mc, "Properties");
                checkExtensionFields(screen, "Two-handed pose");
                input(screen, "Two-handed pose").setText("bettercombat:pose_two_handed_sword");
                press(mc, "Attacks 2");
                input(screen, "Speed ×").setText("2");
                check(motion.frame == -Math.round(10 * upswing), "Speed did not update impact");
                beside(screen, "Speed ×", "×");
                check(!editor.draft.attack().has("attack_speed_multiplier") && motion.frame == -Math.round(20 * upswing), "Reset speed");
                press(mc, "Previous");
                input(screen, "Speed ×").setText("1.25");
                input(screen, "Stamina ×").setText("0.75");
                beside(screen, "Damage type", "…");
                search(mc, "minecraft:magic");
                press(mc, "minecraft:magic");
                check(motion.frame == -Math.round(16 * upswing), "Extension timing");
                checkExtension(editor.draft.attributes);
            }
            case 6 -> {
                screenshot(mc, "inline-extension");
                return true;
            }
        }
        return false;
    }

    private void tick(MinecraftClient mc) {
        if (mc.getOverlay() != null || ++ticks % 10 != 0) return;
        if (ticks > 3600) throw new AssertionError("Timeout in BCL smoke phase " + phase);
        if (phase == 5 && !preview(mc)) return;
        switch (phase) {
            case 0 -> {
                if (mc.currentScreen == null || !(mc.currentScreen instanceof TitleScreen)
                        && !mc.currentScreen.getClass().getSimpleName().contains("Onboarding")) return;
                mc.options.pauseOnLostFocus = false;
                String name = "BCL-Test-" + System.currentTimeMillis();
                var info = new LevelInfo(name, GameMode.CREATIVE, false, Difficulty.PEACEFUL, true,
                        new GameRules(), DataConfiguration.SAFE_MODE);
                mc.createIntegratedServerLoader().createAndStart(name, info, new GeneratorOptions(42L, false, false),
                        WorldPresets::createDemoOptions, mc.currentScreen);
            }
            case 1 -> {
                if (mc.player == null || mc.currentScreen != null) return;
                mc.getServer().execute(() -> mc.getServer().getPlayerManager().getPlayer(mc.player.getUuid())
                        .setStackInHand(net.minecraft.util.Hand.MAIN_HAND, Items.DIAMOND_SWORD.getDefaultStack()));
            }
            case 2 -> {
                if (!mc.player.getMainHandStack().isOf(Items.DIAMOND_SWORD)) return;
                original = damage();
                KeyBinding.onKeyPressed(InputUtil.fromKeyCode(GLFW.GLFW_KEY_K, 0));
            }
            case 3 -> {
                editor = ((EditorScreen) mc.currentScreen).session;
                check(editor.library.containsKey("bettercombat:sword"), "Missing library");
                screenshot(mc, "library");
                check(!editor.library.containsKey("minecraft:diamond_sword"), "Alias in library");
                check(!editor.index.children.get("").contains("simplyswords:diamond_katana"), "Item at root");
                check(editor.index.linked.get("bettercombat:katana").contains("simplyswords:diamond_katana"), "Derived katana");
                var vanilla = editor.index.children.get("#bettercombat");
                press(mc, "> bettercombat (" + vanilla.size() + ")");
                check(vanilla.contains("bettercombat:sword"), "Missing namespace folder");
                editor.select("bettercombat:sword");
                var links = editor.index.visible(editor.draft, editor.pack);
                check(links.contains("minecraft:diamond_sword") && editor.draft.targets.isEmpty(), "Default sword link");
                ((EditorScreen) mc.currentScreen).update();
                press(mc, "Weapons " + links.size());
                press(mc, "Linked only");
            }
            case 4 -> {
                screenshot(mc, "connected");
                press(mc, "Library");
                press(mc, "Up");
                editor.select("bettercombat:axe");
                try {
                    check(editor.draft.validate().attacks()[0].damageMultiplier() == 1, "Implicit damage");
                } catch (Exception e) { throw new AssertionError(e); }
                press(mc, "+ New");
                checkExtensionFields((EditorScreen) mc.currentScreen, "Two-handed pose");
                editor.draft.name = "smoke";
                press(mc, "Attacks 1");
            }
            case 5 -> {
                press(mc, "↓");
                press(mc, "−");
                var screen = (EditorScreen) mc.currentScreen;
                beside(screen, "Swing sound", "×");
                check(!editor.draft.attack().has("swing_sound"), "Reset sound");
                beside(screen, "Angle", "×");
                editor.draft.attack().addProperty("damage_multiplier", 1.37);
                press(mc, "Conditions 0");
                press(mc, "[ ] Main hand only");
                press(mc, "[ ] Not mounted");
            }
            case 6 -> {
                screenshot(mc, "conditions");
                press(mc, "Back");
                press(mc, "Find");
                search(mc, "bettercombat:axe_slash");
                press(mc, "Play");
                check(editor.status.contains("Playing"), "Sound preview");
            }
            case 7 -> {
                screenshot(mc, "sounds");
                press(mc, "bettercombat:axe_slash");
                press(mc, "Trails");
                press(mc, "Presets");
            }
            case 8 -> {
                screenshot(mc, "trail-presets");
                String id = "bettercombat:one_handed_slash_horizontal_right";
                search(mc, id);
                press(mc, id);
                var attack = editor.draft.attack();
                var parts = attack.getAsJsonArray("trail_particles");
                check(parts.get(0).getAsJsonObject().get("y_addition").getAsFloat() == -0.1f, "Trail preset");
                var trails = new TrailEditor((EditorScreen) mc.currentScreen);
                try {
                    trails.paste("[{\"particle_type\":\"slash90\"},{\"particle_type\":\"missing\"}]");
                    throw new AssertionError("Unknown renderer accepted");
                } catch (IllegalArgumentException expected) {
                    check(attack.get("trail_particles") == parts, "Partial import");
                }
                try {
                    trails.paste("[{\"particle_type\":\"slash45\",\"roll_set\":1e100}]");
                    throw new AssertionError("Non-finite trail offset accepted");
                } catch (IllegalArgumentException expected) {
                    check(attack.get("trail_particles") == parts, "Invalid offset replaced the trail");
                }
                trails.paste("[{\"particle_type\":\"slash45\",\"roll_set\":32}]");
                check(attack.getAsJsonArray("trail_particles").get(0).getAsJsonObject()
                        .get("roll_set").getAsInt() == 32, "Custom trail");
                ((EditorScreen) mc.currentScreen).update();
                press(mc, "180°");
            }
            case 9 -> {
                var screen = (EditorScreen) mc.currentScreen;
                var motion = screen.motion;
                check(motion.frame == 2 && motion.trail.visible(motion.frame), "Trail preview must hold the impact");
                if (trailStep++ == 0) {
                    int x = motion.x + 8, y = motion.y + 8;
                    check(screen.mouseClicked(x, y, 0), "Start trail drag");
                    screen.mouseDragged(x, y, 0, motion.width / 4.0, 0);
                    screen.mouseReleased(x, y, 0);
                    check(motion.yaw == 145, "Trail rotation");
                    var roll = screen.children().stream().filter(TextFieldWidget.class::isInstance)
                            .map(TextFieldWidget.class::cast).filter(b -> b.getMessage().getString().equals("Roll"))
                            .findFirst().orElseThrow();
                    roll.setText("-");
                    check(!motion.trail.visible(2), "Invalid placement still visible");
                    roll.setText("32");
                    check(motion.trail.visible(2), "Trail edit did not refresh");
                    beside(screen, "Roll", "×");
                    check(roll.getText().isEmpty() && motion.trail.visible(2), "Reset trail offset");
                    roll.setText("32");
                    return;
                }
                screenshot(mc, "trails");
                press(mc, "Colors");
                press(mc, "Glow off");
                beside(screen, "Primary · RRGGBBAA", "×");
                check(!editor.draft.attributes.has("trail_appearance"), "Reset single color layer");
                press(mc, "Glow off");
            }
            case 10 -> {
                if (trailStep++ == 2) {
                    screenshot(mc, "colors");
                    var color = mc.currentScreen.children().stream().filter(TextFieldWidget.class::isInstance)
                            .map(TextFieldWidget.class::cast).findFirst().orElseThrow();
                    color.setText("FF605CFF");
                    press(mc, "Back");
                    press(mc, "360°");
                    return;
                }
                if (trailStep == 4) {
                    screenshot(mc, "trail-color");
                    press(mc, "Stab");
                    return;
                }
                screenshot(mc, "trail-stab");
                press(mc, "180°");
                press(mc, "Back");
                press(mc, "Weapons 0");
            }
            case 11 -> {
                screenshot(mc, "items");
                press(mc, "Add held");
                check(editor.draft.targets.contains("minecraft:diamond_sword"), "Mapping");
                editor.draft.targets.add("simplyswords:diamond_katana");
                press(mc, "Save & apply");
            }
            case 12 -> {
                if (editor.busy) return;
                check(damage() == 1.37, "Save: " + editor.status + " " + damage());
                checkExtension(editor.library.get("bcl:presets/smoke").getAsJsonObject("attributes"));
                if (Bcl.EXTENSION) checkExtension(new com.google.gson.Gson().toJsonTree(
                        WeaponRegistry.getAttributes(mc.player.getMainHandStack())).getAsJsonObject());
                var hand = PlayerAttackHelper.getCurrentAttack(mc.player, 0);
                check(hand.attack().conditions().length == 2, "Condition persistence");
                check(hand.attack().swingSound().id().equals("bettercombat:axe_slash"), "Sound persistence");
                var particles = SlashParticleUtil.trailParticlesFromAttack(hand);
                var style = SlashParticleUtil.appearanceFor(mc.player, mc.player.getMainHandStack());
                check(particles.getFirst().particle_type().equals("slash180") && style.primary.glows(), "Trail persistence");
                SlashParticleUtil.spawnParticles(mc.player, false, 1f, particles, style);
                var katana = Registries.ITEM.get(Identifier.of("simplyswords:diamond_katana")).getDefaultStack();
                check(WeaponRegistry.getAttributes(katana).attacks()[0].damageMultiplier() == 1.37, "Katana");
                press(mc, "Attacks 1");
                press(mc, "Trails");
                press(mc, "Reset trail");
                press(mc, "Presets");
                search(mc, "bcl:presets/smoke");
                press(mc, "bcl:presets/smoke #1");
                var copy = editor.draft.attack().getAsJsonArray("trail_particles");
                check(copy.get(0).getAsJsonObject().get("roll_set").getAsInt() == 32, "Imported roll lost on reload");
                press(mc, "45°");
                var saved = editor.library.get("bcl:presets/smoke").getAsJsonObject("attributes")
                        .getAsJsonArray("attacks").get(0).getAsJsonObject().getAsJsonArray("trail_particles");
                check(Draft.value(saved.get(0).getAsJsonObject(), "particle_type").equals("slash180"),
                        "Editing a trail changed the source preset");
                press(mc, "Back");
                editor.draft.attack().addProperty("damage_multiplier", 1.81);
                editor.draft.attack().addProperty("animation", "bettercombat:one_handed_slash_horizontal_left");
                editor.draft.dirty = true;
                press(mc, "Test held");
            }
            case 13 -> {
                check(mc.currentScreen == null && damage() == 1.81, "Preview");
                var player = mc.player.getUuid();
                var selected = PlayerAttackHelper.getCurrentAttack(mc.player, 0).attack();
                check(selected.damageMultiplier() == 1.81 && selected.animation().endsWith("_left"), "Client attack");
                var serverAttack = mc.getServer().submit(() -> PlayerAttackHelper.getCurrentAttack(
                        mc.getServer().getPlayerManager().getPlayer(player), 0).attack()).join();
                check(serverAttack.damageMultiplier() == 1.81 && selected.animation().equals(serverAttack.animation()), "Server attack");
                KeyBinding.onKeyPressed(InputUtil.fromKeyCode(GLFW.GLFW_KEY_K, 0));
            }
            case 14 -> {
                press(mc, "End test");
                check(damage() == 1.37, "Restore");
                presetFile = mc.getServer().getSavePath(WorldSavePath.DATAPACKS)
                        .resolve("BCL_Editor/data/bcl/weapon_attributes/presets/smoke.json");
                try {
                    Files.writeString(presetFile, Files.readString(presetFile).replace("1.37", "1.46"));
                    presetTime = Files.getLastModifiedTime(presetFile);
                } catch (IOException e) { throw new AssertionError(e); }
                press(mc, "Reload");
            }
            case 15 -> {
                if (editor.busy) return;
                check(damage() == 1.46, "External change reload: " + editor.status);
                check(editor.status.contains("External changes"), "Stale draft warning");
                editor.select("bcl:presets/smoke");
                checkExtension(editor.draft.attributes);
                check(!editor.draft.attack().has("angle")
                                && WeaponRegistry.getAttributes(mc.player.getMainHandStack()).attacks()[0].angle() == 0,
                        "Reset angle persisted in JSON");
                System.out.println("BCL Extension round trip passed, installed=" + Bcl.EXTENSION);
                editor.draft.targets.clear();
                press(mc, "Save & apply");
            }
            case 16 -> {
                if (editor.busy) return;
                check(damage() == original, "Removed mapping");
                try {
                    check(presetTime.equals(Files.getLastModifiedTime(presetFile)), "Link edit rewrote unchanged preset");
                } catch (IOException e) { throw new AssertionError(e); }
                check(editor.index.linked.get("bettercombat:sword").contains("minecraft:diamond_sword"), "Default link restored");
                System.out.println("BCL SMOKE PASS: Better Combat 2.4.0, hierarchy, motion, hitbox modes, animation preview/double-click, rotation, weapon picker, conditions, sound, trail preview/edit/timing, trail presets/import, save, client/server preview, restore, reload, unmap");
                mc.scheduleStop();
            }
        }
        System.out.println("BCL smoke phase " + phase++ + " complete");
    }
}
