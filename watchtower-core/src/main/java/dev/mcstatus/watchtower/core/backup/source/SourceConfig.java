package dev.mcstatus.watchtower.core.backup.source;

/**
 * One cloud backup source as the owner set it up. Only {@code accessKey} and {@code secretKey} are secrets: they
 * never leave the server in a route answer, a log line or a support pack.
 *
 * @param id       short stable name, {@code s3} for the S3 style source
 * @param provider kind of source, {@code s3} for anything that speaks the S3 list call
 * @param endpoint host of the service, with an optional port and no scheme, for example {@code s3.us-west-004.backblazeb2.com}
 */
public record SourceConfig(String id, String provider, String label, boolean enabled, String endpoint,
        String region, String bucket, String prefix, String accessKey, String secretKey) {

    /** True when everything a list call needs is filled in. */
    public boolean complete() {
        return !blank(endpoint) && !blank(bucket) && !blank(accessKey) && !blank(secretKey);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
