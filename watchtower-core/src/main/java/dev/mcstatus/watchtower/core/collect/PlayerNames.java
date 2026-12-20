package dev.mcstatus.watchtower.core.collect;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one place a log line gives up its player name. A name is what the game printed for the player, never the
 * log level ("INFO") or the class that wrote the line ("net.minecraft.server...Impl").
 */
public final class PlayerNames {

    /** A Minecraft name: up to 16 of letters, digits, underscore. Bedrock (Floodgate/Geyser) names start with a dot. */
    private static final Pattern NAME = Pattern.compile("^\\.?[A-Za-z0-9_]{1,16}$");
    /** A package prefix such as {@code com.example}: lower-case segments only. */
    private static final Pattern PACKAGE_PREFIX = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final Pattern GAME_PROFILE_NAME = Pattern.compile("\\bname=([^,\\]\\s]+)[,\\]]");
    private static final Pattern BEFORE_LOST = Pattern.compile(
            "^(\\S+)(?:\\s+\\([^)]*\\))?\\s+lost connection:", Pattern.CASE_INSENSITIVE);
    private static final Pattern BEFORE_COMMAND = Pattern.compile(
            "^(\\S+)\\s+issued server command:", Pattern.CASE_INSENSITIVE);

    private PlayerNames() {
    }

    /** Player of a "lost connection" line, or "" when the line names none. */
    public static String beforeLostConnection(String line) {
        String msg = message(line);
        // A login that is not finished yet prints the profile object: pull the name out of it.
        int lost = msg.toLowerCase(java.util.Locale.ROOT).indexOf("lost connection:");
        if (lost > 0) {
            Matcher gp = GAME_PROFILE_NAME.matcher(msg.substring(0, lost));
            if (gp.find()) {
                String fromProfile = clean(gp.group(1));
                if (!fromProfile.isEmpty()) {
                    return fromProfile;
                }
            }
        }
        Matcher m = BEFORE_LOST.matcher(msg);
        return m.find() ? clean(m.group(1)) : "";
    }

    /** Player of an "issued server command" line, or "" when the line names none. */
    public static String beforeIssuedCommand(String line) {
        Matcher m = BEFORE_COMMAND.matcher(message(line));
        return m.find() ? clean(m.group(1)) : "";
    }

    /** The text after the log header ("[time] [thread/LEVEL] [logger/]: "), or the whole line when there is none. */
    static String message(String line) {
        if (line == null) {
            return "";
        }
        String s = line.strip();
        if (!s.isEmpty() && s.charAt(0) == '﻿') {
            s = s.substring(1).strip();
        }
        int idx = s.indexOf("]: ");
        return idx >= 0 ? s.substring(idx + 3).strip() : s;
    }

    /**
     * A token that is a player name, or "". A package-qualified name ("com.example.Steve") loses its package;
     * what is left must still look like a name, so a bare class name is turned away.
     */
    static String clean(String token) {
        if (token == null) {
            return "";
        }
        String t = token.strip();
        int dot = t.lastIndexOf('.');
        if (dot > 0) {
            if (!PACKAGE_PREFIX.matcher(t.substring(0, dot)).matches()) {
                return "";
            }
            t = t.substring(dot + 1);
        }
        return NAME.matcher(t).matches() ? t : "";
    }
}
