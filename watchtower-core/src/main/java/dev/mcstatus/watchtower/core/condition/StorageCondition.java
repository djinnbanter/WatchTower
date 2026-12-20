package dev.mcstatus.watchtower.core.condition;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/** Issues row for a storage import, export or open that fell back to another engine. */
public final class StorageCondition {

    public static final String KEY = "STORAGE_FALLBACK";

    private StorageCondition() {
    }

    public static Optional<IssuesLiveRecord> detect(Optional<String> notice) {
        if (notice == null || notice.isEmpty()) {
            return Optional.empty();
        }
        String message = notice.get();
        return Optional.of(IssuesLiveRecord.builder()
                .id(KEY)
                .key(KEY)
                .severity("warning")
                .message(message)
                .source(IssuesLiveSchema.SOURCE_OPS)
                .evidenceFingerprint("storage:" + sha256(message))
                .addEvidenceRef("storage:boot_notice")
                .addFixStep("Open the storage settings or watchtower.conf to see which engine is in use.")
                .build());
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
