package dev.mcstatus.watchtower.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One flag parser for every command. A command declares its flags (name, whether it takes a value, one help line);
 * anything else is a usage error. {@code --help} and {@code -h} are always accepted.
 */
final class CliArgs {

    private final String command;
    private final Map<String, Flag> flags;
    private final List<String> positionalNames;

    private CliArgs(String command, Map<String, Flag> flags, List<String> positionalNames) {
        this.command = command;
        this.flags = flags;
        this.positionalNames = positionalNames;
    }

    static Builder spec(String command) {
        return new Builder(command);
    }

    String command() {
        return command;
    }

    /** One line per flag, for the usage text. */
    String flagHelp() {
        StringBuilder sb = new StringBuilder();
        for (Flag f : flags.values()) {
            sb.append("  ").append(f.name()).append(f.takesValue() ? " <value>" : "").append("  ")
                    .append(f.help()).append(System.lineSeparator());
        }
        return sb.toString();
    }

    /**
     * Parses the arguments that come after the command words. Throws {@link CliUsageException} for an unknown flag,
     * a flag that needs a value and has none, or a stray argument the command has no slot for. On {@code --help}
     * it stops and returns a {@link Parsed} whose {@link Parsed#help()} is true.
     */
    Parsed parse(String[] args) {
        Map<String, String> values = new LinkedHashMap<>();
        List<String> positionals = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--help".equals(arg) || "-h".equals(arg)) {
                return new Parsed(true, values, positionals);
            }
            if (arg.startsWith("-") && arg.length() > 1) {
                Flag flag = flags.get(arg);
                if (flag == null) {
                    throw new CliUsageException("Unknown flag: " + arg);
                }
                if (flag.takesValue()) {
                    if (i + 1 >= args.length) {
                        throw new CliUsageException(arg + " needs a value.");
                    }
                    values.put(arg, args[++i]);
                } else {
                    values.put(arg, "");
                }
            } else if (positionals.size() < positionalNames.size()) {
                positionals.add(arg);
            } else {
                throw new CliUsageException("Unexpected argument: " + arg);
            }
        }
        return new Parsed(false, values, positionals);
    }

    private record Flag(String name, boolean takesValue, String help) {
    }

    static final class Builder {
        private final String command;
        private final Map<String, Flag> flags = new LinkedHashMap<>();
        private final List<String> positionals = new ArrayList<>();

        private Builder(String command) {
            this.command = command;
        }

        Builder flag(String name, boolean takesValue, String help) {
            flags.put(name, new Flag(name, takesValue, help));
            return this;
        }

        /** Allows one more bare argument, such as the class name for {@code forensics find-class}. */
        Builder positional(String name) {
            positionals.add(name);
            return this;
        }

        CliArgs build() {
            return new CliArgs(command, new LinkedHashMap<>(flags), List.copyOf(positionals));
        }
    }

    static final class Parsed {
        private final boolean help;
        private final Map<String, String> values;
        private final List<String> positionals;

        private Parsed(boolean help, Map<String, String> values, List<String> positionals) {
            this.help = help;
            this.values = values;
            this.positionals = positionals;
        }

        boolean help() {
            return help;
        }

        boolean has(String flag) {
            return values.containsKey(flag);
        }

        /** The value given for {@code flag}, or null when it was not given. */
        String value(String flag) {
            return values.get(flag);
        }

        /** The value as a whole number, or null when the flag was not given. */
        Integer integer(String flag) {
            String raw = values.get(flag);
            if (raw == null) {
                return null;
            }
            try {
                return Integer.parseInt(raw.strip());
            } catch (NumberFormatException e) {
                throw new CliUsageException(flag + " must be a whole number.");
            }
        }

        /** As {@link #integer(String)}, and the number must lie between {@code min} and {@code max}. */
        Integer integer(String flag, int min, int max) {
            Integer n = integer(flag);
            if (n != null && (n < min || n > max)) {
                throw new CliUsageException(flag + " must be between " + min + " and " + max + ".");
            }
            return n;
        }

        List<String> positionals() {
            return positionals;
        }
    }
}
