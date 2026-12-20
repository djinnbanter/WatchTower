package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.Status;
import dev.mcstatus.watchtower.core.status.StatusInputs;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusProjection;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The weekly digest takes its grade from the scorecard. The scorecard must reach the same grade as the live status
 * for the same documents, so the Overview grade and the digest card cannot disagree about the same server.
 */
class ScorecardDigestAgreementTest {

    private static final Path NO_ROLLUPS = Path.of("nonexistent-rollups.json");

    private static String liveGrade(JsonObject ops, JsonObject facts) {
        Status s = StatusProjection.of(StatusInputs.from(ops, facts, new StatusLimits(50.0, 5), Instant.EPOCH));
        return s.grade();
    }

    private static String digestGrade(JsonObject ops, JsonObject facts) {
        return ScorecardBuilder.build(ops, NO_ROLLUPS, 19.5, 50.0, 5).get("grade").getAsString();
    }

    @Test
    void aReportHealthWordInTheOpsCacheDoesNotMoveEitherGrade() {
        // Old reports are not part of the grade (21 Nov): a leftover report_health word is data only.
        JsonObject ops = JsonParser.parseString("{\"report_health\":\"critical\",\"crashes\":{\"unreviewed\":0},"
                + "\"scorecard\":{\"low_tps_minutes_24h\":0,\"sample_minutes_24h\":30}}").getAsJsonObject();
        JsonObject facts = JsonParser.parseString("{\"health\":{\"status\":\"critical\"}}").getAsJsonObject();
        assertEquals("healthy", liveGrade(ops, null));
        assertEquals("healthy", liveGrade(ops, facts));
        // The digest reads the rollup file (none here, so no history), the live grade reads the stored block.
        // Either way the report word makes no difference, with facts or without.
        assertEquals(digestGrade(ops, null), digestGrade(ops, facts));
        JsonObject calm = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();
        assertEquals(digestGrade(calm, null), digestGrade(calm, facts));
    }

    @Test
    void sameGradeAsTheLiveStatusForCommonShapes() {
        String[] opsDocs = {
                "{\"crashes\":{\"unreviewed\":0}}",
                "{\"crashes\":{\"unreviewed\":2}}",
                "{\"report_health\":\"warning\",\"crashes\":{\"unreviewed\":0}}",
                "{\"issues_live\":[{\"id\":\"issue.backup.not-found\",\"severity\":\"warning\",\"status\":\"open\"}],"
                        + "\"crashes\":{\"unreviewed\":0}}",
        };
        for (String doc : opsDocs) {
            JsonObject ops = JsonParser.parseString(doc).getAsJsonObject();
            assertEquals(liveGrade(ops, null), digestGrade(ops, null), doc);
        }
    }
}
