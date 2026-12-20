package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The first "Entity being ticked" or "Block entity being ticked" section of a crash report: which entity or
 * block crashed and where. {@code playerName} is filled only when the entity is a player; a mob's name is
 * never read.
 *
 * @param kind {@code entity} or {@code block_entity}
 * @param typeId for example {@code create:encased_fluid_pipe}
 * @param pos {@code x, y, z} in whole blocks, or empty
 * @param dimension the dimension id from the "Affected level" section, for example {@code minecraft:overworld}, or empty
 */
public record TickingSection(String kind, String typeId, String pos, boolean isPlayer, String playerName,
                             String dimension) {

    private static final String PLAYER = "minecraft:player";
    private static final Pattern BLOCK_POS = Pattern.compile("World:\\s*\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)");
    private static final Pattern DIMENSION = Pattern.compile("^\\s*Level dimension:\\s*(\\S+)\\s*$");
    private static final Pattern DIMENSION_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern NUM = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    public TickingSection {
        kind = kind == null ? "" : kind;
        typeId = typeId == null ? "" : typeId;
        pos = pos == null ? "" : pos;
        playerName = isPlayer && playerName != null ? playerName : "";
        dimension = dimension == null ? "" : dimension;
    }

    public TickingSection(String kind, String typeId, String pos, boolean isPlayer, String playerName) {
        this(kind, typeId, pos, isPlayer, playerName, "");
    }

    /** The small object kept on the crash: kind, type, pos when known, player flag, and the name only for a player. */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("kind", kind);
        o.addProperty("type", typeId);
        if (!pos.isEmpty()) {
            o.addProperty("pos", pos);
        }
        o.addProperty("player", isPlayer);
        if (isPlayer && !playerName.isBlank()) {
            o.addProperty("player_name", playerName);
        }
        if (!dimension.isEmpty()) {
            o.addProperty("dimension", dimension);
        }
        return o;
    }

    /** Reads {@link #toJson()} back. Empty when the object has no type. */
    public static Optional<TickingSection> fromJson(JsonObject o) {
        if (o == null) {
            return Optional.empty();
        }
        String type = Json.str(o, "type", "");
        if (type.isEmpty()) {
            return Optional.empty();
        }
        boolean player = o.has("player") && o.get("player").isJsonPrimitive() && o.get("player").getAsBoolean();
        return Optional.of(new TickingSection(Json.str(o, "kind", ""), type, Json.str(o, "pos", ""), player, Json.str(o, "player_name", ""), Json.str(o, "dimension", "")));
    }

    public static Optional<TickingSection> parse(String reportText) {
        if (reportText == null || reportText.isEmpty()) {
            return Optional.empty();
        }
        String[] lines = reportText.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String head = lines[i].strip();
            String kind;
            if (head.equals("-- Entity being ticked --")) {
                kind = "entity";
            } else if (head.equals("-- Block entity being ticked --")) {
                kind = "block_entity";
            } else {
                continue;
            }
            int end = i + 1;
            while (end < lines.length) {
                String s = lines[end];
                if (s.startsWith("-- ") || s.startsWith("Stacktrace:")) {
                    break;
                }
                end++;
            }
            TickingSection found = kind.equals("entity") ? entity(lines, i + 1, end) : block(lines, i + 1, end);
            // A header with no details under it is a quoted line, not the section. Keep looking.
            if (!found.typeId().isEmpty()) {
                return Optional.of(found.withDimension(dimensionAfter(lines, end)));
            }
        }
        return Optional.empty();
    }

    TickingSection withDimension(String id) {
        return new TickingSection(kind, typeId, pos, isPlayer, playerName, id);
    }

    /** The first "Level dimension:" line after the section, kept only when it looks like a namespaced id. */
    private static String dimensionAfter(String[] lines, int from) {
        for (int i = from; i < lines.length; i++) {
            Matcher m = DIMENSION.matcher(lines[i]);
            if (m.find()) {
                String id = m.group(1).toLowerCase(java.util.Locale.ROOT);
                return DIMENSION_ID.matcher(id).matches() && id.length() <= 80 ? id : "";
            }
        }
        return "";
    }

    private static TickingSection block(String[] lines, int from, int to) {
        String type = "";
        String pos = "";
        for (int i = from; i < to; i++) {
            String s = lines[i].strip();
            if (type.isEmpty() && s.startsWith("Name:")) {
                String v = s.substring(5).strip();
                int cut = v.indexOf(" // ");
                type = (cut >= 0 ? v.substring(0, cut) : v).strip();
            } else if (pos.isEmpty() && s.startsWith("Block location:")) {
                Matcher m = BLOCK_POS.matcher(s);
                if (m.find()) {
                    pos = m.group(1) + ", " + m.group(2) + ", " + m.group(3);
                }
            }
        }
        return new TickingSection("block_entity", type, pos, false, "");
    }

    private static TickingSection entity(String[] lines, int from, int to) {
        String type = "";
        String pos = "";
        String name = "";
        for (int i = from; i < to; i++) {
            String s = lines[i].strip();
            if (type.isEmpty() && s.startsWith("Entity Type:")) {
                String v = s.substring(12).strip();
                int cut = v.indexOf(" (");
                type = (cut >= 0 ? v.substring(0, cut) : v).strip();
            } else if (pos.isEmpty() && s.startsWith("Entity's Exact location:")) {
                pos = whole(s.substring(s.indexOf(':') + 1));
            } else if (name.isEmpty() && s.startsWith("Entity Name:")) {
                name = s.substring(12).strip();
            }
        }
        boolean player = PLAYER.equals(type);
        return new TickingSection("entity", type, pos, player, player ? name : "");
    }

    /** Rounds each of three numbers down to a whole block. Empty when there are not three. */
    private static String whole(String text) {
        Matcher m = NUM.matcher(text);
        long[] v = new long[3];
        for (int i = 0; i < 3; i++) {
            if (!m.find()) {
                return "";
            }
            v[i] = (long) Math.floor(Double.parseDouble(m.group()));
        }
        return v[0] + ", " + v[1] + ", " + v[2];
    }
}
