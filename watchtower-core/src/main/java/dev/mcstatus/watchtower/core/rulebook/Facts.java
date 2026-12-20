package dev.mcstatus.watchtower.core.rulebook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable bag of fact values for one run. Value types by fact type:
 * TEXT and VERSION: String. NUMBER: finite Integer, Long, Short, Byte, Float, Double, BigInteger or BigDecimal, stored as given.
 * LIST: a List of String, Boolean, plain Number or nested List, deep-copied unmodifiable (Maps rejected). YES_NO: Boolean.
 */
public final class Facts {

    private final Map<String, Object> values;
    private final ServerScope scope;
    private final Set<String> own;

    private Facts(Map<String, Object> values, ServerScope scope, Set<String> own) {
        this.values = Collections.unmodifiableMap(values);
        this.scope = scope;
        this.own = Collections.unmodifiableSet(own);
    }

    public static Builder builder(FactCatalogue catalogue) {
        return new Builder(catalogue);
    }

    /** A builder that starts from these values and scope. Its puts are checked against the given catalogue. */
    public Builder toBuilder(FactCatalogue catalogue) {
        Builder b = new Builder(catalogue);
        b.values.putAll(values);
        b.scope = scope;
        b.copied = true;
        return b;
    }

    public Optional<Object> get(String name) {
        return Optional.ofNullable(values.get(name));
    }

    /**
     * The names this bag put itself. A bag from {@link #builder} owns everything in it. A bag from
     * {@link #toBuilder} owns only what was put after the copy, so a copied fact is not an own one.
     */
    public Set<String> own() {
        return own;
    }

    public ServerScope scope() {
        return scope;
    }

    public static final class Builder {
        private final FactCatalogue catalogue;
        private final Map<String, Object> values = new HashMap<>();
        private ServerScope scope = new ServerScope("", "");
        private boolean copied;
        private final Set<String> put = new HashSet<>();

        private Builder(FactCatalogue catalogue) {
            this.catalogue = catalogue;
        }

        /** The catalogue this builder checks names and types against. */
        public FactCatalogue catalogue() {
            return catalogue;
        }

        public Builder put(String name, Object value) {
            FactCatalogue.FactDef def = catalogue.get(name).orElseThrow(
                    () -> new IllegalArgumentException(FactCatalogue.UNKNOWN_FACT + name));
            if (value == null) {
                throw new IllegalArgumentException("fact " + name + " cannot be null");
            }
            values.put(name, check(def, value));
            put.add(name);
            return this;
        }

        public Builder scope(ServerScope s) {
            this.scope = s == null ? new ServerScope("", "") : s;
            return this;
        }

        public Facts build() {
            return new Facts(new HashMap<>(values), scope, new HashSet<>(copied ? put : values.keySet()));
        }

        private static boolean isPlainNumber(Object v) {
            return v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte
                    || v instanceof Float || v instanceof Double
                    || v instanceof java.math.BigInteger || v instanceof java.math.BigDecimal;
        }

        /** Nested lists are copied too. Maps and other mutable objects are rejected. */
        private static List<Object> deepCopy(String fact, List<?> src) {
            List<Object> out = new ArrayList<>(src.size());
            for (Object o : src) {
                if (o instanceof List<?> inner) {
                    out.add(deepCopy(fact, inner));
                } else if (o == null || o instanceof String || o instanceof Boolean || isPlainNumber(o)) {
                    out.add(o);
                } else {
                    throw new IllegalArgumentException("fact " + fact + " list item has unsupported type "
                            + o.getClass().getSimpleName());
                }
            }
            return Collections.unmodifiableList(out);
        }

        private static Object check(FactCatalogue.FactDef def, Object v) {
            boolean ok;
            switch (def.type()) {
                case TEXT, VERSION -> ok = v instanceof String;
                case NUMBER -> ok = isPlainNumber(v) && Double.isFinite(((Number) v).doubleValue());
                case YES_NO -> ok = v instanceof Boolean;
                case LIST -> {
                    if (v instanceof List<?> l) {
                        return deepCopy(def.name(), l);
                    }
                    ok = false;
                }
                default -> ok = false;
            }
            if (!ok) {
                throw new IllegalArgumentException("fact " + def.name() + " is " + def.type()
                        + " but got " + v.getClass().getSimpleName());
            }
            return v;
        }
    }
}
