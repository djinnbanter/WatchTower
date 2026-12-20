package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The 11 insight rules are named exactly like the cards they raise (rulebook/text/insight.yaml). */
class InsightTitlesTest {

    /** Rule id to the text id of the card title the Java writes. */
    private static final Map<String, String> CARD_TITLE = new LinkedHashMap<>();

    static {
        CARD_TITLE.put("insight.lag.sticky", "text.insight.sticky_title");
        CARD_TITLE.put("insight.hours.busy", "text.insight.busy_hours_title");
        CARD_TITLE.put("insight.hours.quiet", "text.insight.quiet_hours_title");
        CARD_TITLE.put("insight.lag.outlier-idle", "text.insight.outlier_idle_title");
        CARD_TITLE.put("insight.lag.player-correlation", "text.insight.player_correlation_title");
        CARD_TITLE.put("insight.lag.outliers-up", "text.insight.outliers_up_title");
        // The card says "up" or "down" by direction. A rule has one name: the first.
        CARD_TITLE.put("insight.lag.mspt-trend", "text.insight.mspt_trend_title_up");
        CARD_TITLE.put("insight.lag.idle", "text.insight.idle_lag_title");
        CARD_TITLE.put("insight.lag.sticky-sessions", "text.insight.sticky_sessions_title");
        CARD_TITLE.put("insight.hours.busy-mspt", "text.insight.busy_hour_mspt_title");
        CARD_TITLE.put("insight.lag.disk-io", "text.insight.disk_title");
    }

    @Test
    void ruleTitleEqualsCardTitle() {
        Rulebook book = RulebookService.builtinBook();
        long insightRules = book.rules().stream().filter(r -> r.id().startsWith("insight.")).count();
        assertEquals(CARD_TITLE.size(), insightRules, "every insight rule is pinned here");
        for (Map.Entry<String, String> e : CARD_TITLE.entrySet()) {
            Rule rule = book.rules().stream().filter(r -> r.id().equals(e.getKey())).findFirst().orElse(null);
            assertNotNull(rule, e.getKey());
            String card = book.text().get(e.getValue());
            assertNotNull(card, e.getValue());
            // A rule title cannot hold a {placeholder} no fact backs, so the busy-hours "({window})" tail is left off.
            String want = card.replace(" ({window})", "");
            assertTrue(!want.contains("{"), e.getValue() + " still has a placeholder");
            assertEquals(want, rule.title(), e.getKey());
        }
    }
}
