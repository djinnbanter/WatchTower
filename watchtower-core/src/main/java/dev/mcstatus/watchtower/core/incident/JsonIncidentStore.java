package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Persists incidents through {@link IncidentWriter} and {@link IncidentReader}. */
public final class JsonIncidentStore implements IncidentStore {

    private final Path incidentsDir;

    public JsonIncidentStore(Path incidentsDir) {
        this.incidentsDir = Objects.requireNonNull(incidentsDir, "incidentsDir");
    }

    @Override
    public String write(JsonObject incident, int maxFiles) throws IOException {
        IncidentWriter.write(incidentsDir, incident, maxFiles);
        return incident.get("id").getAsString();
    }

    @Override
    public List<JsonObject> listSummaries(int limit) throws IOException {
        return IncidentReader.listSummaries(incidentsDir, limit);
    }

    @Override
    public JsonObject load(String id) throws IOException {
        return IncidentReader.loadById(incidentsDir, id);
    }

    @Override
    public void trim(int maxFiles) throws IOException {
        IncidentWriter.trimOld(incidentsDir, maxFiles);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }
}
