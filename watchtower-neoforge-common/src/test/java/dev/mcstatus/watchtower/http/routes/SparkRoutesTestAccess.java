package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

/** Test door into the package-private Spark profile loader. */
public final class SparkRoutesTestAccess {

    private SparkRoutesTestAccess() {
    }

    public static JsonObject load(ReportConfig config, String sourcePath) throws java.io.IOException {
        return SparkRoutes.loadSparkProfile(null, config, sourcePath);
    }
}
