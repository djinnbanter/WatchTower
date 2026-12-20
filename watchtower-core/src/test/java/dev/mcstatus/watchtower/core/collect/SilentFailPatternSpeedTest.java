package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** T9b C: no silent-fail shape reads a long line of repeats of its own opening words more than a bounded number of times. */
class SilentFailPatternSpeedTest {

    private static final List<String> OPENINGS = List.of(
            "Couldn't parse data file ",
            "[KubeJS Server/] ",
            "[CraftTweaker] ",
            "/ERROR] [KubeJS/] ",
            "Couldn't parse data file x ResourceKey[");

    private static final long K = 1_000;

    /** Counts every charAt the matcher makes, so the bound does not depend on the clock. */
    private static final class CountingText implements CharSequence {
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

    @Test
    void aLongLineOfRepeatedOpeningsCostsABoundedNumberOfReads() {
        for (LogDetectionLists.SilentFail sig : LogDetectionLists.silentFails()) {
            for (String opening : OPENINGS) {
                String line = opening.repeat(20_000 / opening.length());
                CountingText text = new CountingText(line);
                sig.trigger().matcher(text).find();
                assertTrue(text.calls < K * line.length(),
                        sig.kind() + " made " + text.calls + " reads on repeats of [" + opening + "]");
            }
        }
    }
}
