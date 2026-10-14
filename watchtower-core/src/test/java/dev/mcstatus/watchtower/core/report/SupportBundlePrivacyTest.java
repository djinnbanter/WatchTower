package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportBundlePrivacyTest {

    @TempDir
    Path dir;

    @Test
    void manifestSaysRedactedAndKeepsRedactionTrue() throws Exception {
        Path facts = dir.resolve("facts.json");
        Path brief = dir.resolve("brief.txt");
        Files.writeString(facts, "{}\n", StandardCharsets.UTF_8);
        Files.writeString(brief, "brief\n", StandardCharsets.UTF_8);

        SupportBundlePackager.BundleResult result =
                SupportBundlePackager.packageSupportBundle(dir, facts, brief);

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String manifestText = new String(
                    zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8);
            JsonObject manifest = JsonParser.parseString(manifestText).getAsJsonObject();
            assertEquals("redacted", manifest.get("privacy").getAsString());
            assertTrue(manifest.get("redaction").getAsBoolean());

            String readme = new String(
                    zip.getInputStream(zip.getEntry("README.txt")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertTrue(readme.contains(EvidencePrivacy.REDACTED.readmeParagraph()));
        }
    }
}
