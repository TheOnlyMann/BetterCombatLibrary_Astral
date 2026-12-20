package dev.bcl;

import dev.bcl.mixin.RegistryAccess;
import net.bettercombat.BetterCombatMod;
import net.bettercombat.utils.PatternMatching;
import net.minecraft.item.RangedWeaponItem;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Separate effective resource links from editable BCL overrides. Empty IDs denote the root. */
final class PresetIndex {
    final Map<String, String> parents = new HashMap<>();
    final Map<String, List<String>> children = new HashMap<>();
    final Map<String, Set<String>> linked = new HashMap<>();
    final Map<String, String> owners = new HashMap<>();

    void build(Set<String> presets, Set<String> items) {
        children.clear();
        linked.clear();
        owners.clear();
        var groups = new TreeMap<String, List<String>>();
        for (String id : presets) {
            String parent = nearest(parents.get(id), presets);
            if (parent != null) {
                children.computeIfAbsent(parent, k -> new ArrayList<>()).add(id);
            } else if (id.startsWith(PresetPack.PREFIX)) {
                children.computeIfAbsent("", k -> new ArrayList<>()).add(id);
            } else {
                String folder = "#" + Identifier.of(id).getNamespace();
                var rows = groups.computeIfAbsent(folder, k -> new ArrayList<>());
                if (items.contains(id)) {
                    String weapons = "@" + folder.substring(1);
                    children.computeIfAbsent(weapons, k -> new ArrayList<>()).add(id);
                } else rows.add(id);
            }
        }
        groups.forEach((folder, rows) -> {
            String weapons = "@" + folder.substring(1);
            if (children.containsKey(weapons)) rows.add(0, weapons);
        });
        children.putAll(groups);
        children.computeIfAbsent("", k -> new ArrayList<>()).addAll(groups.keySet());
        for (String item : items) {
            String id = nearest(item, presets);
            if (id == null) id = fallback(Identifier.of(item), presets);
            if (id == null) continue;
            owners.put(item, id);
            var seen = new HashSet<String>();
            while (id != null && seen.add(id)) {
                if (presets.contains(id)) linked.computeIfAbsent(id, k -> new TreeSet<>()).add(item);
                id = parents.get(id);
            }
        }
    }

    // Only consider items actually registered by Better Combat without an item JSON.
    private String fallback(Identifier item, Set<String> presets) {
        if (!BetterCombatMod.config.fallback_compatibility_enabled || RegistryAccess.containers().containsKey(item)
                || !RegistryAccess.registrations().containsKey(item)) return null;
        var config = BetterCombatMod.fallbackConfig.value;
        var rules = Registries.ITEM.get(item) instanceof RangedWeaponItem
                ? config.ranged_weapons : config.fallback_compatibility;
        if (rules != null) for (var rule : rules) {
            if (PatternMatching.matches(item.toString(), rule.item_id_regex)
                    && RegistryAccess.containers().containsKey(Identifier.of(rule.weapon_attributes)))
                return nearest(Identifier.of(rule.weapon_attributes).toString(), presets);
        }
        return null;
    }

    private String nearest(String id, Set<String> presets) {
        var seen = new HashSet<String>();
        while (id != null && seen.add(id)) {
            if (presets.contains(id)) return id;
            id = parents.get(id);
        }
        return null;
    }

    Set<String> visible(Draft draft, PresetPack pack) {
        var ids = new LinkedHashSet<>(draft.targets);
        for (String item : linked.getOrDefault(draft.source, Set.of())) {
            if (!draft.source.equals(pack.links.get(item))) ids.add(item);
        }
        return ids;
    }
}
