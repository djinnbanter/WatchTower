package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The find-class answer carries its own plain sentence, so the Desk shows the server's words and counts nothing. */
class ModRoutesFindMessageTest {

    /** `matches` rows named by jar; the same jar may appear more than once (several classes in one jar). */
    private static JsonObject result(int jars, int rows, int totalJars) {
        JsonObject out = new JsonObject();
        JsonArray arr = new JsonArray();
        for (int i = 0; i < rows; i++) {
            JsonObject m = new JsonObject();
            m.addProperty("jar", "mod-" + (i % Math.max(jars, 1)) + ".jar");
            arr.add(m);
        }
        out.add("matches", arr);
        out.addProperty("jar_count", totalJars);
        return out;
    }

    @Test
    void theBuildingAnswerCarriesAPlainSentence() {
        JsonObject answer = ModRoutes.indexBuildingAnswer();
        assertEquals("building", answer.get("state").getAsString());
        assertEquals("WatchTower is still reading the mod jars. Try again in a few seconds.",
                answer.get("message").getAsString());
    }

    @Test
    void findClassSendsMessage() {
        assertEquals("Found in 2 jars.", ModRoutes.findClassMessage(result(2, 2, 14)));
        assertEquals("Not found in 14 jars.", ModRoutes.findClassMessage(result(0, 0, 14)));
    }

    @Test
    void countsDistinctJarsNotRows() {
        assertEquals("Found in 1 jar.", ModRoutes.findClassMessage(result(1, 3, 14)));
        assertEquals("Found in 2 jars.", ModRoutes.findClassMessage(result(2, 5, 14)));
    }

    @Test
    void noJarsInstalledSaysThereIsNothingToSearch() {
        assertEquals("There are no mod jars to search.", ModRoutes.findClassMessage(result(0, 0, 0)));
        assertEquals("There are no mod jars to search.", ModRoutes.findClassMessage(new JsonObject()));
    }

    @Test
    void oneJarInstalledReadsInTheSingular() {
        assertEquals("Not found in 1 jar.", ModRoutes.findClassMessage(result(0, 0, 1)));
    }
}
