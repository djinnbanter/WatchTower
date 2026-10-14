package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;

public enum EvidencePrivacy {
    REDACTED(
            "redacted",
            "Privacy: text artifacts are redacted (secrets, IPs, UUIDs). Spark profiles are binary and unredacted."),
    RAW(
            "raw",
            "Privacy: these files were not scrubbed. They can contain player addresses. A support pack from the dashboard is the one to share.");

    private final String wire;
    private final String readmeParagraph;

    EvidencePrivacy(String wire, String readmeParagraph) {
        this.wire = wire;
        this.readmeParagraph = readmeParagraph;
    }

    public String wire() {
        return wire;
    }

    public String readmeParagraph() {
        return readmeParagraph;
    }

    public void write(JsonObject manifest) {
        manifest.addProperty("privacy", wire);
    }
}
