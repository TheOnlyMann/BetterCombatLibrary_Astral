package dev.bcl;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.bcl.mixin.RegistryAccess;
import dev.kosmx.playerAnim.core.data.KeyframeAnimation;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationRegistry;
import net.bettercombat.BetterCombatMod;
import net.bettercombat.api.WeaponAttributes;
import net.bettercombat.api.WeaponAttributesHelper;
import net.bettercombat.api.component.BetterCombatDataComponents;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

public final class Bcl implements ClientModInitializer {
    static final boolean EXTENSION = FabricLoader.getInstance().isModLoaded("bettercombatextension");
    private static final Logger LOG = LoggerFactory.getLogger("BCL");
    private final MinecraftClient client = MinecraftClient.getInstance();
    private IntegratedServer server;
    private EditorScreen screen;
    final Map<String, JsonObject> library = new LinkedHashMap<>();
    final PresetIndex index = new PresetIndex();
    final Map<String, String> items = new TreeMap<>();
    List<String> animations;
    PresetPack pack;
    Draft draft;
    boolean busy;
    private boolean stale;
    String status;
    int color;

    @Override public void onInitializeClient() {
        var key = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.bcl.editor", GLFW.GLFW_KEY_K, "key.categories.bcl"));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (testing() && server != null && server.isRemote()) reset();
            while (key.wasPressed()) if (mc.currentScreen == null && mc.player != null) open();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            restore();
            server = null;
            screen = null;
            busy = false;
            library.clear();
            items.clear();
        });
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((s, resources, success) -> {
            if (s instanceof IntegratedServer integrated && !integrated.isRemote() && success) {
                try {
                    rebuild(s);
                    client.execute(() -> {
                        if (s != server) return;
                        busy = false;
                        previewBase = null;
                        try {
                            var previous = pack;
                            readLibrary();
                            String id = draft.original;
                            if (!id.isEmpty() && (!Objects.equals(previous.presets.get(id), pack.presets.get(id))
                                    || !previous.links.equals(pack.links))) {
                                if (draft.dirty || !pack.presets.containsKey(id)) stale = true;
                                else select(id);
                            }
                            message(stale ? "External changes detected. Reopen from Library or save under a new name."
                                    : "Reloaded · " + library.size() + " presets");
                        } catch (Exception ex) { error(ex); }
                        screen.update();
                    });
                } catch (Exception ex) {
                    LOG.error("Could not reload Better Combat", ex);
                    failReload(s, ex);
                }
            }
        });
    }

    private void open() {
        var integrated = client.getServer();
        if (integrated == null || integrated.isRemote() || busy) {
            if (busy) {
                client.player.sendMessage(Text.literal("BCL is reloading."), true);
                return;
            }
            client.player.sendMessage(Text.literal("BCL requires a singleplayer world closed to LAN."), true);
            return;
        }
        try {
            if (screen == null || server != integrated) {
                server = integrated;
                for (var item : Registries.ITEM) {
                    if (!item.getDefaultStack().isEmpty())
                        items.put(Registries.ITEM.getId(item).toString(), item.getName().getString());
                }
                readLibrary();
                select("");
                screen = new EditorScreen(this);
            }
            client.setScreen(screen);
        } catch (Exception ex) {
            error(ex);
        }
    }

    private void readLibrary() throws IOException {
        pack = new PresetPack(server.getSavePath(WorldSavePath.DATAPACKS));
        library.clear();
        index.parents.clear();
        library.putAll(pack.presets);
        var presets = new TreeMap<String, JsonObject>();
        var overrides = new HashMap<String, JsonObject>();
        var resources = server.getResourceManager().findResources(PresetPack.FOLDER, id -> id.getPath().endsWith(".json"));
        for (var entry : resources.entrySet()) {
            var key = entry.getKey();
            String path = key.getPath();
            var id = Identifier.of(key.getNamespace(), path.substring(PresetPack.FOLDER.length() + 1, path.length() - 5));
            if (library.containsKey(id.toString())) continue;
            try (var reader = entry.getValue().getReader()) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                if (root.has("parent")) {
                    index.parents.put(id.toString(), Identifier.of(root.get("parent").getAsString()).toString());
                    if (!root.has("attributes") || root.getAsJsonObject("attributes").size() == 0) continue;
                    var container = RegistryAccess.containers().get(id);
                    if (container == null) continue;
                    if (!EXTENSION) overrides.put(id.toString(), root.getAsJsonObject("attributes"));
                    root = JsonParser.parseString(WeaponAttributesHelper.encode(container)).getAsJsonObject();
                    root.remove("parent");
                }
                var attrs = root.getAsJsonObject("attributes");
                if (attrs != null && attrs.has("attacks") && !attrs.getAsJsonArray("attacks").isEmpty())
                    presets.put(id.toString(), root);
            } catch (RuntimeException ex) {
                LOG.warn("Skipping unreadable preset {}", id, ex);
            }
        }
        library.putAll(presets);
        for (String id : overrides.keySet()) {
            if (library.containsKey(id)) restoreExtension(id, overrides);
        }
        index.build(library.keySet(), items.keySet());
        animations = PlayerAnimationRegistry.getAnimations().entrySet().stream()
                .filter(e -> e.getValue() instanceof KeyframeAnimation)
                .map(e -> e.getKey().toString()).sorted().toList();
    }

    // Without the extension, Better Combat drops its fields when flattening derived presets.
    void restoreExtension(String id, Map<String, JsonObject> overrides) {
        var result = library.get(id).getAsJsonObject("attributes");
        var attacks = result.getAsJsonArray("attacks");
        int count = attacks.size();
        var visited = new HashSet<String>();
        for (; id != null && visited.add(id); id = index.parents.get(id)) {
            var attrs = overrides.get(id);
            if (attrs == null && library.containsKey(id)) attrs = library.get(id).getAsJsonObject("attributes");
            if (attrs == null) continue;
            if (!result.has("two_handed_pose") && attrs.has("two_handed_pose") && !attrs.get("two_handed_pose").isJsonNull())
                result.add("two_handed_pose", attrs.get("two_handed_pose"));
            if (!attrs.has("attacks") || !attrs.get("attacks").isJsonArray()) continue;
            var source = attrs.getAsJsonArray("attacks");
            if (source.isEmpty()) continue;
            count = Math.min(count, source.size());
            for (int i = 0; i < count; i++) {
                if (!source.get(i).isJsonObject()) continue;
                var from = source.get(i).getAsJsonObject();
                var to = attacks.get(i).getAsJsonObject();
                for (String key : List.of("attack_speed_multiplier", "stamina_cost_multiplier", "damage_type")) {
                    if (to.has(key) || !from.has(key) || !from.get(key).isJsonPrimitive()) continue;
                    var value = from.getAsJsonPrimitive(key);
                    if (index.parents.containsKey(id) && (key.equals("damage_type")
                            ? value.getAsString().isEmpty() : value.isNumber() && value.getAsFloat() == 1f)) continue;
                    to.add(key, value);
                }
            }
        }
    }

    void select(String id) {
        draft = new Draft(pack, id, library.get(id));
        stale = false;
        message(id.isEmpty() ? "Enter a name in Properties." : draft.original.isEmpty()
                ? "Editing a copy. The original preset stays unchanged." : id);
    }

    void message(String text) {
        color = 0x86f0ce;
        status = text;
        if (client.player != null && client.currentScreen != screen)
            client.player.sendMessage(Text.literal("BCL · " + text), true);
    }

    void error(Throwable ex) {
        LOG.warn("BCL editor", ex);
        message(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        color = 0xff978c;
    }

    void save() {
        try {
            if (busy || server.isRemote()) return;
            draft.validate();
            String id = PresetPack.id(draft.name);
            if (stale && id.equals(draft.original)) throw new IOException("External changes detected. Reopen from Library.");
            if (Registries.ITEM.containsId(Identifier.of(id))) throw new IllegalArgumentException("Name conflicts with an item ID.");
            pack.save(draft.name, draft.root, draft.targets);
            library.put(id, draft.root.deepCopy());
            int index = draft.index;
            select(id);
            draft.index = index;
            reload(true);
        } catch (Exception ex) { error(ex); }
    }

    void reload(boolean saved) {
        if (busy || server.isRemote()) return;
        var current = server;
        busy = true;
        message(saved ? "Saved · Applying…" : "Reloading data packs…");
        screen.update();
        current.execute(() -> {
            try {
                var manager = current.getDataPackManager();
                var enabled = new ArrayList<>(manager.getEnabledIds());
                manager.scanPacks();
                String own = "file/" + PresetPack.NAME;
                if (manager.getProfile(own) != null) {
                    enabled.remove(own);
                    enabled.add(own);
                } else if (saved) throw new IOException("Saved, but the data pack could not be found.");
                // The future may complete before Fabric fires END_DATA_PACK_RELOAD and rebuilds the registry.
                current.reloadResources(enabled).whenComplete((ignored, failure) -> {
                    if (failure != null) failReload(current, failure);
                });
            } catch (Exception ex) { failReload(current, ex); }
        });
    }

    private void failReload(MinecraftServer current, Throwable failure) {
        client.execute(() -> {
            if (current != server) return;
            busy = false;
            error(failure);
            screen.update();
        });
    }

    private static void rebuild(MinecraftServer server) throws IOException {
        // Better Combat normally populates these static maps only at server startup.
        // Check inheritance before calling its unbounded parent traversal.
        Map<String, String> parents = new HashMap<>();
        for (var entry : server.getResourceManager().findResources(PresetPack.FOLDER,
                id -> id.getPath().endsWith(".json")).entrySet()) {
            try (var reader = entry.getValue().getReader()) {
                var json = JsonParser.parseReader(reader).getAsJsonObject();
                if (!json.has("parent")) continue;
                var id = entry.getKey();
                String path = id.getPath();
                parents.put(id.getNamespace() + ":" + path.substring(PresetPack.FOLDER.length() + 1, path.length() - 5),
                        Identifier.of(json.get("parent").getAsString()).toString());
            } catch (RuntimeException e) {
                throw new IOException("Invalid JSON in " + entry.getKey(), e);
            }
        }
        for (String key : parents.keySet()) {
            var seen = new HashSet<String>();
            for (String id = key; id != null; id = parents.get(id))
                if (!seen.add(id)) throw new IOException("Inheritance cycle at " + id);
        }
        var oldItems = RegistryAccess.registrations();
        var oldPresets = RegistryAccess.containers();
        RegistryAccess.registrations(new ConcurrentHashMap<>());
        try {
            BetterCombatMod.loadWeaponAttributes(server);
            LOG.info("Reloaded {} weapon registrations", RegistryAccess.registrations().size());
        } catch (RuntimeException ex) {
            RegistryAccess.registrations(oldItems);
            RegistryAccess.containers(oldPresets);
            throw ex;
        }
    }

    private Map<Identifier, WeaponAttributes> previewBase;

    boolean testing() { return previewBase != null; }

    void preview() {
        if (busy || server.isRemote()) return;
        try {
            if (((net.bettercombat.api.MinecraftClient_BetterCombat) client).isWeaponSwingInProgress())
                throw new IllegalArgumentException("Wait for the attack to finish before testing.");
            var stack = client.player.getMainHandStack();
            if (stack.isEmpty()) throw new IllegalArgumentException("Hold a weapon in your main hand.");
            if (stack.contains(BetterCombatDataComponents.WEAPON_PRESET_ID))
                throw new IllegalArgumentException("Use a weapon without an individual preset_id.");
            var value = draft.validate();
            Identifier item = Registries.ITEM.getId(stack.getItem());
            if (!testing()) previewBase = RegistryAccess.registrations();
            var copy = new HashMap<>(previewBase);
            copy.put(item, value);
            RegistryAccess.registrations(copy);
            client.setScreen(null);
            message(item + " · Testing all matching items. Press K to return.");
        } catch (Exception ex) { error(ex); }
    }

    private void restore() {
        if (previewBase != null) {
            RegistryAccess.registrations(previewBase);
            previewBase = null;
        }
    }

    void reset() {
        restore();
        message("Test ended.");
        screen.update();
    }
}
