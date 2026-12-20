package dev.mcstatus.watchtower.core.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Comma lists in watchtower.conf. A comma inside double quotes does not split, so a Windows path with a comma
 * survives: {@code "D:\backups, old",E:\b} is two items. Items are trimmed and empty items are dropped.
 */
public final class ConfList {

    private ConfList() {
    }

    public static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        StringBuilder item = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"') {
                quoted = !quoted;
                item.append(c);
            } else if (c == ',' && !quoted) {
                add(out, item.toString());
                item.setLength(0);
            } else {
                item.append(c);
            }
        }
        add(out, item.toString());
        return out;
    }

    private static void add(List<String> out, String rawItem) {
        String s = rawItem.strip();
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            s = s.substring(1, s.length() - 1).strip();
        }
        if (!s.isEmpty()) {
            out.add(s);
        }
    }

    /**
     * Joins items for a conf line. An item with a comma is wrapped in double quotes. An item that holds a double
     * quote cannot be stored and is refused.
     */
    public static String join(Collection<String> items) {
        StringBuilder sb = new StringBuilder();
        if (items == null) {
            return "";
        }
        for (String raw : items) {
            if (raw == null) {
                continue;
            }
            String s = raw.strip();
            if (s.isEmpty()) {
                continue;
            }
            if (s.indexOf('"') >= 0) {
                throw new IllegalArgumentException("A list item cannot hold a double quote: " + s);
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            if (s.indexOf(',') >= 0) {
                sb.append('"').append(s).append('"');
            } else {
                sb.append(s);
            }
        }
        return sb.toString();
    }
}
