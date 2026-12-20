package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The list of facts a rule may read. Built-in copy lives in resources rulebook/facts.json. */
public final class FactCatalogue {

    /** Message prefix for anything that names a fact the catalogue does not have. */
    public static final String UNKNOWN_FACT = "unknown fact: ";

    private static final String RESOURCE = "/rulebook/facts.json";
    private static volatile FactCatalogue builtin;

    /**
     * unit is "" when the catalogue shows no unit. {@code planned} means no producer sets this fact yet: a
     * published rule may not read it, and a local rule that does is skipped and shown as waiting for data.
     * It is not the same flag as {@code drComputable}, which says the DR viewer can compute the fact.
     */
    public record FactDef(String name, FactType type, String unit, boolean drComputable, boolean planned) {}

    private final Map<String, FactDef> byName;

    private FactCatalogue(Map<String, FactDef> byName) {
        this.byName = Map.copyOf(byName);
    }

    /** A catalogue of exactly these facts. A later entry with the same name replaces an earlier one. */
    public static FactCatalogue of(java.util.Collection<FactDef> defs) {
        Map<String, FactDef> m = new LinkedHashMap<>();
        defs.forEach(d -> m.put(d.name(), d));
        return new FactCatalogue(m);
    }

    /**
     * This catalogue with every fact of {@code later} added. Where both name a fact, {@code later} wins except
     * for {@code planned}, which this jar owns: only the jar knows whether a producer exists.
     */
    public FactCatalogue overlay(FactCatalogue later) {
        Map<String, FactDef> m = new LinkedHashMap<>(byName);
        for (FactDef d : later.byName.values()) {
            FactDef had = m.get(d.name());
            m.put(d.name(), had == null ? d
                    : new FactDef(d.name(), d.type(), d.unit(), d.drComputable(), had.planned()));
        }
        return new FactCatalogue(m);
    }

    /** The facts, in catalogue order. */
    public java.util.Collection<FactDef> all() {
        return byName.values();
    }

    public static FactCatalogue builtin() {
        FactCatalogue c = builtin;
        if (c == null) {
            synchronized (FactCatalogue.class) {
                c = builtin;
                if (c == null) {
                    c = load();
                    builtin = c;
                }
            }
        }
        return c;
    }

    private static FactCatalogue load() {
        try (InputStream in = FactCatalogue.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonArray arr = JsonParser.parseReader(r).getAsJsonObject().getAsJsonArray("facts");
                Map<String, FactDef> m = new LinkedHashMap<>();
                for (JsonElement e : arr) {
                    JsonObject o = e.getAsJsonObject();
                    String name = o.get("name").getAsString();
                    FactDef d = new FactDef(name, FactType.valueOf(o.get("type").getAsString()),
                            o.has("unit") ? o.get("unit").getAsString() : "",
                            o.has("drComputable") && o.get("drComputable").getAsBoolean(),
                            o.has("planned") && o.get("planned").getAsBoolean());
                    if (m.put(name, d) != null) {
                        throw new IllegalStateException("duplicate fact in facts.json: " + name);
                    }
                }
                return new FactCatalogue(m);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + RESOURCE, e);
        }
    }

    /** First name in {@code names} that is planned (no producer yet), or empty. Names the catalogue lacks are not planned. */
    public Optional<String> firstPlanned(java.util.Collection<String> names) {
        for (String n : names) {
            FactDef d = n == null ? null : byName.get(n);
            if (d != null && d.planned()) {
                return Optional.of(n);
            }
        }
        return Optional.empty();
    }

    public Optional<FactDef> get(String name) {
        return Optional.ofNullable(name == null ? null : byName.get(name));
    }

    /** All fact names, for "Did you mean" suggestions. */
    public java.util.Set<String> names() {
        return byName.keySet();
    }

    public int size() {
        return byName.size();
    }
}
