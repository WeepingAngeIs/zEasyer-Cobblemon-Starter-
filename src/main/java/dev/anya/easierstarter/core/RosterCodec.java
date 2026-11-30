package dev.anya.easierstarter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict JSON reader: rejects coercions, duplicate/unknown keys, oversized data and ambiguous IDs. */
public final class RosterCodec {
    public static final int MAX_JSON_BYTES = 1_048_576;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Set<String> ROOT_FIELDS = Set.of("schemaVersion", "allowStarterOnJoin",
            "promptStarterOnceOnly", "useConfigStarters", "regions");
    private static final Set<String> REGION_FIELDS = Set.of("id", "name", "order", "displayName",
            "entries", "randomStarter");
    private static final Set<String> ENTRY_FIELDS = Set.of("id", "properties");

    private RosterCodec() {}

    public static Roster decode(byte[] bytes) {
        if (bytes.length > MAX_JSON_BYTES) throw bad("JSON exceeds " + MAX_JSON_BYTES + " bytes");
        try {
            String json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            return decode(json);
        } catch (CharacterCodingException e) {
            throw bad("JSON is not valid UTF-8", e);
        }
    }

    public static Roster decode(String json) {
        if (json == null) throw bad("JSON is null");
        if (json.length() > MAX_JSON_BYTES || json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES)
            throw bad("JSON exceeds " + MAX_JSON_BYTES + " bytes");
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false);
            expect(reader, JsonToken.BEGIN_OBJECT, "roster object");
            reader.beginObject();
            Set<String> seen = new HashSet<>();
            int schema = -1;
            boolean onJoin = false, onceOnly = false, config = false;
            List<Roster.Region> regions = List.of();
            while (reader.hasNext()) {
                String key = field(reader, seen, ROOT_FIELDS);
                switch (key) {
                    case "schemaVersion" -> schema = integer(reader);
                    case "allowStarterOnJoin" -> onJoin = bool(reader);
                    case "promptStarterOnceOnly" -> onceOnly = bool(reader);
                    case "useConfigStarters" -> config = bool(reader);
                    case "regions" -> regions = regions(reader);
                    default -> throw new AssertionError(key);
                }
            }
            reader.endObject();
            required(seen, ROOT_FIELDS, "roster");
            expect(reader, JsonToken.END_DOCUMENT, "end of JSON");
            Roster result = new Roster(schema, onJoin, onceOnly, config, regions);
            validate(result);
            return result;
        } catch (IOException | IllegalStateException e) {
            throw bad("Malformed roster JSON: " + e.getMessage(), e);
        }
    }

    private static List<Roster.Region> regions(JsonReader reader) throws IOException {
        expect(reader, JsonToken.BEGIN_ARRAY, "regions array");
        reader.beginArray();
        List<Roster.Region> result = new ArrayList<>();
        while (reader.hasNext()) {
            if (result.size() >= Roster.MAX_REGIONS)
                throw bad("At most " + Roster.MAX_REGIONS + " regions are allowed");
            expect(reader, JsonToken.BEGIN_OBJECT, "region object");
            reader.beginObject();
            Set<String> seen = new HashSet<>();
            String id = null, name = null, displayName = null;
            int order = 0;
            boolean random = false;
            List<Roster.Entry> entries = List.of();
            while (reader.hasNext()) {
                String key = field(reader, seen, REGION_FIELDS);
                switch (key) {
                    case "id" -> id = string(reader);
                    case "name" -> name = string(reader);
                    case "order" -> order = integer(reader);
                    case "displayName" -> displayName = string(reader);
                    case "randomStarter" -> random = bool(reader);
                    case "entries" -> entries = entries(reader);
                    default -> throw new AssertionError(key);
                }
            }
            reader.endObject();
            required(seen, REGION_FIELDS, "region");
            result.add(new Roster.Region(id, name, order, displayName, entries, random));
        }
        reader.endArray();
        return List.copyOf(result);
    }

    private static List<Roster.Entry> entries(JsonReader reader) throws IOException {
        expect(reader, JsonToken.BEGIN_ARRAY, "entries array");
        reader.beginArray();
        List<Roster.Entry> result = new ArrayList<>();
        while (reader.hasNext()) {
            if (result.size() >= Roster.MAX_ENTRIES_PER_REGION)
                throw bad("A region may contain at most " + Roster.MAX_ENTRIES_PER_REGION + " starter slots");
            expect(reader, JsonToken.BEGIN_OBJECT, "entry object");
            reader.beginObject();
            Set<String> seen = new HashSet<>();
            String id = null, properties = null;
            while (reader.hasNext()) {
                String key = field(reader, seen, ENTRY_FIELDS);
                switch (key) {
                    case "id" -> id = string(reader);
                    case "properties" -> properties = string(reader);
                    default -> throw new AssertionError(key);
                }
            }
            reader.endObject();
            required(seen, ENTRY_FIELDS, "entry");
            result.add(new Roster.Entry(id, properties));
        }
        reader.endArray();
        return List.copyOf(result);
    }

    public static void validate(Roster roster) {
        if (roster == null) throw bad("Roster is null");
        if (roster.schemaVersion() != Roster.SCHEMA_VERSION)
            throw bad("Unsupported schemaVersion " + roster.schemaVersion() + "; expected 1");
        if (roster.regions().isEmpty() || roster.regions().size() > Roster.MAX_REGIONS)
            throw bad("Roster must contain 1-" + Roster.MAX_REGIONS + " regions");
        Set<String> allIds = new HashSet<>();
        for (Roster.Region region : roster.regions()) {
            uniqueId(region.id(), allIds, "region");
            text(region.name(), 80, "name for " + region.id());
            text(region.displayName(), 160, "displayName for " + region.id());
            if (region.entries().isEmpty() || region.entries().size() > Roster.MAX_ENTRIES_PER_REGION)
                throw bad("Region " + region.id() + " must contain 1-20 starter slots");
            for (Roster.Entry entry : region.entries()) {
                uniqueId(entry.id(), allIds, "entry");
                text(entry.properties(), Roster.MAX_PROPERTIES_BYTES, "properties for " + entry.id());
            }
        }
    }

    public static String encode(Roster roster) {
        validate(roster);
        return PRETTY.toJson(tree(roster)) + "\n";
    }

    public static String canonicalJson(Roster roster) {
        validate(roster);
        return COMPACT.toJson(tree(roster));
    }

    public static String revision(Roster roster) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson(roster).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static JsonObject tree(Roster roster) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", roster.schemaVersion());
        root.addProperty("allowStarterOnJoin", roster.allowStarterOnJoin());
        root.addProperty("promptStarterOnceOnly", roster.promptStarterOnceOnly());
        root.addProperty("useConfigStarters", roster.useConfigStarters());
        JsonArray regions = new JsonArray();
        for (Roster.Region region : roster.regions()) {
            JsonObject item = new JsonObject();
            item.addProperty("id", region.id());
            item.addProperty("name", region.name());
            item.addProperty("order", region.order());
            item.addProperty("displayName", region.displayName());
            item.addProperty("randomStarter", region.randomStarter());
            JsonArray entries = new JsonArray();
            for (Roster.Entry entry : region.entries()) {
                JsonObject value = new JsonObject();
                value.addProperty("id", entry.id());
                value.addProperty("properties", entry.properties());
                entries.add(value);
            }
            item.add("entries", entries);
            regions.add(item);
        }
        root.add("regions", regions);
        return root;
    }

    private static String field(JsonReader reader, Set<String> seen, Set<String> allowed) throws IOException {
        String key = reader.nextName();
        if (!allowed.contains(key)) throw bad("Unknown field '" + key + "' at " + reader.getPath());
        if (!seen.add(key)) throw bad("Duplicate field '" + key + "' at " + reader.getPath());
        return key;
    }

    private static void required(Set<String> seen, Set<String> expected, String object) {
        if (!seen.containsAll(expected)) {
            Set<String> missing = new java.util.TreeSet<>(expected);
            missing.removeAll(seen);
            throw bad("Missing fields in " + object + ": " + String.join(", ", missing));
        }
    }

    private static String string(JsonReader reader) throws IOException {
        expect(reader, JsonToken.STRING, "string");
        return reader.nextString();
    }

    private static boolean bool(JsonReader reader) throws IOException {
        expect(reader, JsonToken.BOOLEAN, "boolean");
        return reader.nextBoolean();
    }

    private static int integer(JsonReader reader) throws IOException {
        expect(reader, JsonToken.NUMBER, "integer");
        String raw = reader.nextString();
        if (!raw.matches("-?(0|[1-9][0-9]*)")) throw bad("Expected integer, got " + raw);
        try { return Integer.parseInt(raw); }
        catch (NumberFormatException e) { throw bad("Integer outside supported range: " + raw, e); }
    }

    private static void expect(JsonReader reader, JsonToken type, String description) throws IOException {
        if (reader.peek() != type) throw bad("Expected " + description + " at " + reader.getPath());
    }

    private static void uniqueId(String value, Set<String> ids, String kind) {
        if (value == null || !ID.matcher(value).matches())
            throw bad("Invalid " + kind + " ID: use 1-64 lowercase letters, digits, '.', '_' or '-'");
        if (!ids.add(value)) throw bad("Duplicate ID: " + value + "; all region and entry IDs must be unique");
    }

    private static void text(String value, int maxBytes, String label) {
        if (value == null || value.isBlank()) throw bad("Empty " + label);
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes)
            throw bad(label + " exceeds " + maxBytes + " UTF-8 bytes");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isISOControl(ch)) throw bad("Control character in " + label);
            if (Character.isHighSurrogate(ch)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw bad("Invalid Unicode in " + label);
            } else if (Character.isLowSurrogate(ch)) throw bad("Invalid Unicode in " + label);
        }
    }

    private static IllegalArgumentException bad(String message) { return new IllegalArgumentException(message); }
    private static IllegalArgumentException bad(String message, Throwable cause) {
        return new IllegalArgumentException(message, cause);
    }
}
