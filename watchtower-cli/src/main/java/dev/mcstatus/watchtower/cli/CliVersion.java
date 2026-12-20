package dev.mcstatus.watchtower.cli;

/** The version of this CLI jar, read from its manifest. Empty when run from classes (tests, an IDE). */
final class CliVersion {
    private CliVersion() {
    }

    static String current() {
        String v = CliVersion.class.getPackage().getImplementationVersion();
        return v == null ? "" : v.strip();
    }
}
