package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** T9b C: the mixin config word pattern is bounded, so one very long line costs a bounded number of reads. */
class MixinJsonTokenBoundTest {

    /** Counts every charAt the matcher makes, so the bound does not depend on the clock. */
    static final class CountingText implements CharSequence {
        final String text;
        long calls;

        CountingText(String text) {
            this.text = text;
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int i) {
            calls++;
            return text.charAt(i);
        }

        @Override
        public CharSequence subSequence(int s, int e) {
            return text.subSequence(s, e);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final String LONG_LINE = ".a".repeat(5_000);
    private static final long K = 1_000;

    @SuppressWarnings("unchecked")
    private static List<String> extract(String line) throws Exception {
        Method m = CrashClassifier.class.getDeclaredMethod("extractMixinConfigs", String.class);
        m.setAccessible(true);
        return (List<String>) m.invoke(null, line);
    }

    private static Pattern production() throws Exception {
        Field f = CrashClassifier.class.getDeclaredField("MIXIN_JSON_TOKEN");
        f.setAccessible(true);
        return (Pattern) f.get(null);
    }

    @Test
    void aLongLineOfDottedWordsCostsABoundedNumberOfReads() throws Exception {
        CountingText text = new CountingText(LONG_LINE);
        production().matcher(text).find();
        assertTrue(text.calls < K * LONG_LINE.length(), text.calls + " reads for " + LONG_LINE.length() + " chars");
        extract(LONG_LINE); // the production entry point still returns
    }

    @Test
    void theOldUnboundedPatternWouldBreakTheSameBound() {
        Pattern old = Pattern.compile("\\b(?![\\w.\\-]*refmap)[\\w.\\-]+\\.json\\b", Pattern.CASE_INSENSITIVE);
        CountingText text = new CountingText(LONG_LINE);
        old.matcher(text).find();
        assertTrue(text.calls >= K * LONG_LINE.length(), "the counter must see the old quadratic cost: " + text.calls);
    }

    @Test
    void realConfigNamesStillMatch() throws Exception {
        assertEquals(List.of("create.mixins.json", "sodium-common.mixins.json"),
                extract("Error initialising mixin config create.mixins.json and sodium-common.mixins.json (create.refmap.json)"));
    }
}
