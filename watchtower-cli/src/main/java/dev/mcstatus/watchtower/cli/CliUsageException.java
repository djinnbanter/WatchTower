package dev.mcstatus.watchtower.cli;

/** A bad flag, value or path. The CLI prints the message and exits with the usage code. */
final class CliUsageException extends RuntimeException {

    CliUsageException(String message) {
        super(message);
    }
}
