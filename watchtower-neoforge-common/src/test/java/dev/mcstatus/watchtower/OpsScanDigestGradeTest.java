package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The weekly digest's grade is the stored status at the moment it is built: one grade per reader. */
class OpsScanDigestGradeTest {

    @TempDir
    Path dir;

    @Test
    void digestScorecardTakesTheStoredStatus() {
        JsonObject doc = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0},"
                + "\"status\":{\"status\":\"critical\",\"grade\":\"critical\",\"grade_word\":\"Critical\","
                + "\"reasons\":[{\"code\":\"x\",\"severity\":\"critical\",\"message\":\"m\",\"tab\":\"issues\"}]}}")
                .getAsJsonObject();
        JsonObject sc = OpsScanService.digestScorecard(null, doc, dir.resolve("none.json"),
                ReportConfig.fromMap(Map.of()));
        assertEquals("critical", sc.get("grade").getAsString());
        assertEquals("Critical", sc.get("grade_word").getAsString());
        assertEquals(1, sc.getAsJsonArray("grade_reasons").size());
    }

    @Test
    void withNoStoredStatusTheScorecardKeepsItsOwnGrade() {
        JsonObject doc = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();
        JsonObject sc = OpsScanService.digestScorecard(null, doc, dir.resolve("none.json"),
                ReportConfig.fromMap(Map.of()));
        assertEquals("degraded", sc.get("grade").getAsString());
    }
}
