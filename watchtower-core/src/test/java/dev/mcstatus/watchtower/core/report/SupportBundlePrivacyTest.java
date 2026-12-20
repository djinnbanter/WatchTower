package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.support.SupportBundlePackager;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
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
        SupportBundlePackager.BundleResult result = SupportBundlePackager.packageSupportBundle(
                new SupportBundlePackager.PackageRequest(
                        dir, "{}\n", "brief\n", null, null, null, java.util.List.of(), false,
                        SupportComposeOptions.quickDefaults(), null,
                        new com.google.gson.JsonArray(), new com.google.gson.JsonArray(), null, null, "files"));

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
