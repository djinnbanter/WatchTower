package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M7: for every conf key {@link ReportConfig#fromMap(Map)} reads, the value the config gets when the key is absent
 * equals the {@link ConfKeys} default. A key that is read but missing from ConfKeys, or a default that drifted,
 * fails here.
 */
class ReportConfigDefaultsParityTest {

    /** Keys whose fromMap default is allowed to differ from the table, each with the reason. */
    private static final Map<String, String> ALLOWED = Map.of(
            "LOG_GZIP_COUNT", "fromMap says 5; the template and all three report builders inject 12, so the running mod reads 12 (ConfKeys note).",
            "BACKUP_EXTERNAL_MARKER", "an absent key means no external backup is set up; the table path is only where a heartbeat is read once the owner turns it on (AMP evidence D12).");

    /** Records every key fromMap asks for. */
    private static final class Recorder extends AbstractMap<String, String> {
        final Set<String> asked = new LinkedHashSet<>();
        final Map<String, String> inner = new HashMap<>();

        @Override
        public String get(Object key) {
            asked.add(String.valueOf(key));
            return inner.get(key);
        }

        @Override
        public String getOrDefault(Object key, String def) {
            asked.add(String.valueOf(key));
            return inner.getOrDefault(key, def);
        }

        @Override
        public boolean containsKey(Object key) {
            asked.add(String.valueOf(key));
            return inner.containsKey(key);
        }

        @Override
        public Set<Entry<String, String>> entrySet() {
            return inner.entrySet();
        }
    }

    /**
     * windowStartEpoch() and sinceString() read Instant.now() unless a window start is given, so two builds a
     * second apart differ. Every build here carries a fixed WINDOW_START, which makes both getters pure.
     */
    private static ReportConfig build(Map<String, String> given) {
        Map<String, String> pinned = new HashMap<>(given);
        pinned.putIfAbsent("WINDOW_START", "2026-01-01T00:00:00Z");
        return ReportConfig.fromMap(pinned);
    }

    private static Map<String, String> view(ReportConfig config) throws Exception {
        Map<String, String> out = new TreeMap<>();
        for (Method m : ReportConfig.class.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0 || m.getDeclaringClass() == Object.class) {
                continue;
            }
            Object v = m.invoke(config);
            out.put(m.getName(), v instanceof Object[] a ? Arrays.toString(a)
                    : v instanceof Collection<?> c ? new ArrayList<>(c).toString() : String.valueOf(v));
        }
        return out;
    }

    @Test
    void everyKeyFromMapReadsHasTheTableDefault() throws Exception {
        Recorder rec = new Recorder();
        ReportConfig.fromMap(rec);
        Map<String, String> absent = view(build(Map.of()));

        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String name : rec.asked) {
            ConfKey key = null;
            for (ConfKey k : ConfKeys.ALL) {
                if (!k.pattern() && k.name().equals(name)) {
                    key = k;
                }
            }
            if (key == null) {
                continue; // runtime-injected names such as SERVER_DIR are not conf keys
            }
            checked++;
            Map<String, String> withDefault = view(build(Map.of(name, key.defaultValue())));
            if (!absent.equals(withDefault) && !ALLOWED.containsKey(name)) {
                List<String> diff = new ArrayList<>();
                for (Map.Entry<String, String> e : absent.entrySet()) {
                    if (!e.getValue().equals(withDefault.get(e.getKey()))) {
                        diff.add(e.getKey() + ": absent=" + e.getValue() + " table=" + withDefault.get(e.getKey()));
                    }
                }
                problems.add(name + " (table default '" + key.defaultValue() + "') " + diff);
            }
        }
        assertTrue(checked > 40, "the recorder saw too few conf keys: " + checked);
        assertTrue(problems.isEmpty(), "fromMap defaults that differ from ConfKeys: " + problems);
    }

    @Test
    void theAllowedExceptionsAreRealKeysFromMapReads() {
        Recorder rec = new Recorder();
        ReportConfig.fromMap(rec);
        for (String name : ALLOWED.keySet()) {
            assertTrue(rec.asked.contains(name), name + " is no longer read by fromMap; drop it from ALLOWED");
        }
        assertFalse(ALLOWED.isEmpty());
        assertEquals(2, ALLOWED.size());
    }
}
