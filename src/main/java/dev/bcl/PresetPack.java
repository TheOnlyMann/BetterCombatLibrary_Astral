package dev.bcl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Only writes standalone presets and direct parent links inside the editor's pack. */
final class PresetPack {
    static final String NAME = "BCL_Editor";
    static final String PREFIX = "bcl:presets/";
    static final String FOLDER = "weapon_attributes";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String META = """
            {"pack":{"pack_format":48,"description":"BCL Editor"}}
            """;
    private final Path root;
    final Map<String, JsonObject> presets = new LinkedHashMap<>();
    final Map<String, String> links = new LinkedHashMap<>();

    PresetPack(Path datapacks) throws IOException {
        root = datapacks.resolve(NAME);
        if (!Files.exists(root)) return;
        if (Files.isSymbolicLink(root) || !META.equals(Files.readString(root.resolve("pack.mcmeta"))))
            throw new IOException("The BCL_Editor folder is already in use.");
        Path data = root.resolve("data");
        if (!Files.isDirectory(data)) return;
        try (var paths = Files.walk(data)) {
            for (var path : paths.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                Path rel = data.relativize(path);
                if (rel.getNameCount() < 3 || !rel.getName(1).toString().equals(FOLDER)) continue;
                String id = rel.getName(0) + ":" + rel.subpath(2, rel.getNameCount()).toString()
                        .replace('\\', '/').replaceFirst("\\.json$", "");
                JsonObject obj = read(path);
                if (id.startsWith(PREFIX)) presets.put(id, obj);
                else if (obj.size() == 1 && obj.has("parent")) links.put(id, obj.get("parent").getAsString());
            }
        }
    }

    static String id(String name) {
        if (!name.matches("[a-z0-9_-]{1,64}") || name.matches("con|prn|aux|nul|com[1-9]|lpt[1-9]"))
            throw new IllegalArgumentException("Use 1–64 lowercase letters, digits, _ or - for the name.");
        return PREFIX + name;
    }

    private Path file(String id) throws IOException {
        if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || id.contains("..") || id.startsWith(".:"))
            throw new IOException("Invalid ID " + id);
        String[] parts = id.split(":");
        Path path = root.resolve("data").resolve(parts[0]).resolve(FOLDER).resolve(parts[1] + ".json");
        if (!path.normalize().startsWith(root) || parts[1].startsWith("/")) throw new IOException(id);
        for (Path p = path; p != null && p.startsWith(root); p = p.getParent())
            if (Files.isSymbolicLink(p)) throw new IOException("Symbolic link at " + p);
        return path;
    }

    private static JsonObject read(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static JsonObject link(String parent) {
        if (parent == null) return null;
        JsonObject obj = new JsonObject();
        obj.addProperty("parent", parent);
        return obj;
    }

    private static void write(Path file, JsonObject obj) throws IOException {
        if (obj == null) {
            Files.deleteIfExists(file);
            return;
        }
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "bcl-", ".tmp");
        try {
            Files.writeString(tmp, JSON.toJson(obj) + "\n");
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    void save(String name, JsonObject preset, Set<String> targets) throws IOException {
        String key = id(name);
        Map<String, JsonObject> changes = new LinkedHashMap<>();
        changes.put(key, preset);
        for (String item : targets) {
            if (item.startsWith(PREFIX)) throw new IOException("Preset ID conflict with " + item);
            if (!key.equals(links.get(item))) changes.put(item, link(key));
        }
        links.forEach((item, parent) -> {
            if (key.equals(parent) && !targets.contains(item)) changes.put(item, null);
        });
        Map<Path, JsonObject> before = new LinkedHashMap<>();
        for (String id : changes.keySet()) {
            Path path = file(id);
            JsonObject expected = id.equals(key) ? presets.get(id) : link(links.get(id));
            JsonObject disk = Files.exists(path) ? read(path) : null;
            if (!java.util.Objects.equals(expected, disk)) throw new IOException("External changes detected in " + id);
            before.put(path, disk);
        }
        Files.createDirectories(root);
        Path meta = root.resolve("pack.mcmeta");
        if (!Files.exists(meta)) Files.writeString(meta, META, java.nio.file.StandardOpenOption.CREATE_NEW);
        else if (!META.equals(Files.readString(meta))) throw new IOException("pack.mcmeta changed on disk.");
        Map<Path, JsonObject> written = new LinkedHashMap<>();
        try {
            for (var entry : changes.entrySet()) {
                Path path = file(entry.getKey());
                if (java.util.Objects.equals(before.get(path), entry.getValue())) continue;
                write(path, entry.getValue());
                written.put(path, before.get(path));
            }
        } catch (IOException ex) {
            for (var entry : written.entrySet()) write(entry.getKey(), entry.getValue());
            throw ex;
        }
        presets.put(key, preset.deepCopy());
        links.values().removeIf(key::equals);
        targets.forEach(item -> links.put(item, key));
    }
}
