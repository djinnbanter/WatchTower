package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FactsTest {

    private static Facts.Builder b() {
        return Facts.builder(FactCatalogue.builtin());
    }

    @Test
    void putAndGetRoundTrip() {
        Facts f = b().put("crash.summary", "boom").put("crash.watchdog_tick_ms", 1500).build();
        assertEquals("boom", f.get("crash.summary").orElseThrow());
        assertEquals(1500.0, ((Number) f.get("crash.watchdog_tick_ms").orElseThrow()).doubleValue());
        assertTrue(f.get("crash.exception").isEmpty());
    }

    @Test
    void unknownFactRejectedAndNamed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> b().put("nope", 1));
        assertTrue(e.getMessage().contains("unknown fact: nope"), e.getMessage());
    }

    @Test
    void wrongTypeRejectedAndNamed() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> b().put("crash.watchdog_tick_ms", "fast"));
        assertTrue(e.getMessage().contains("crash.watchdog_tick_ms"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> b().put("crash.summary", 5));
        assertThrows(IllegalArgumentException.class, () -> b().put("crash.caused_by", "x"));
    }

    @Test
    void nullRejected() {
        assertThrows(IllegalArgumentException.class, () -> b().put("crash.summary", null));
    }

    @Test
    void listIsCopiedAndUnmodifiable() {
        List<String> src = new ArrayList<>(List.of("a", "b"));
        Facts f = b().put("crash.caused_by", src).build();
        src.add("c");
        @SuppressWarnings("unchecked")
        List<Object> got = (List<Object>) f.get("crash.caused_by").orElseThrow();
        assertEquals(List.of("a", "b"), got);
        assertThrows(UnsupportedOperationException.class, () -> got.add("x"));
    }

    @Test
    void builderChangesAfterBuildDoNotLeak() {
        Facts.Builder bb = b().put("crash.summary", "one");
        Facts f = bb.build();
        bb.put("crash.summary", "two");
        assertEquals("one", f.get("crash.summary").orElseThrow());
    }

    @Test
    void scopeDefaultsAndSets() {
        assertNotNull(b().build().scope());
        Facts f = b().scope(new ServerScope("1.21.1", "neoforge")).build();
        assertEquals("1.21.1", f.scope().minecraftVersion());
        assertEquals("neoforge", f.scope().loader());
    }

    @Test
    void nestedListsAreDeepCopied() {
        List<String> inner = new ArrayList<>(List.of("a"));
        List<List<String>> outer = new ArrayList<>();
        outer.add(inner);
        Facts f = b().put("crash.caused_by", outer).build();
        inner.add("b");
        outer.add(List.of("z"));
        @SuppressWarnings("unchecked")
        List<Object> got = (List<Object>) f.get("crash.caused_by").orElseThrow();
        assertEquals(List.of(List.of("a")), got);
        @SuppressWarnings("unchecked")
        List<Object> gotInner = (List<Object>) got.get(0);
        assertThrows(UnsupportedOperationException.class, () -> gotInner.add("x"));
    }

    @Test
    void mapInListRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> b().put("crash.caused_by", List.of(java.util.Map.of("a", "b"))));
    }

    @Test
    void yesNoAcceptsBooleanOnly() {
        assertEquals(true, b().put("crash.is_oom", true).build().get("crash.is_oom").orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> b().put("crash.is_oom", "true"));
    }

    @Test
    void versionAcceptsStringOnly() {
        assertEquals("1.2.3", b().put("mod.version", "1.2.3").build().get("mod.version").orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> b().put("mod.version", 1.2));
    }

    @Test
    void numberAcceptsLongAndDouble() {
        Facts f = b().put("crash.watchdog_tick_ms", 5L).build();
        assertEquals(5L, f.get("crash.watchdog_tick_ms").orElseThrow());
        Facts g = b().put("crash.watchdog_tick_ms", 2.5).build();
        assertEquals(2.5, g.get("crash.watchdog_tick_ms").orElseThrow());
    }

    @Test
    void nanAndInfinityRejected() {
        assertThrows(IllegalArgumentException.class, () -> b().put("crash.watchdog_tick_ms", Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> b().put("crash.watchdog_tick_ms", Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> b().put("crash.watchdog_tick_ms", Float.NEGATIVE_INFINITY));
    }

    @Test
    void mutableNumberRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> b().put("crash.watchdog_tick_ms", new java.util.concurrent.atomic.AtomicInteger(1)));
    }
}
