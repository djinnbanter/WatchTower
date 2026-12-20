package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.http.ResponsePaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** D13 (AMP evidence): the server folder must not turn into "." in the folder picker's crumbs. */
class ResponsePathsBreadcrumbsTest {

    @AfterEach
    void clear() {
        ResponsePaths.clear();
    }

    @Test
    void crumbsStayAbsoluteWhileOtherPathsGoServerRelative() {
        Path server = Path.of("srv", "Minecraft02", "Minecraft").toAbsolutePath().normalize();
        ResponsePaths.bind(server);
        JsonObject json = new JsonObject();
        json.addProperty("path", server.resolve("backups").toString());
        JsonArray crumbs = new JsonArray();
        crumbs.add(server.toString());
        crumbs.add(server.resolve("backups").toString());
        json.add("breadcrumbs", crumbs);

        JsonObject out = ResponsePaths.forResponse(json);

        assertEquals("backups", out.get("path").getAsString());
        assertEquals(server.toString(), out.getAsJsonArray("breadcrumbs").get(0).getAsString());
        assertEquals(server.resolve("backups").toString(), out.getAsJsonArray("breadcrumbs").get(1).getAsString());
    }
}
