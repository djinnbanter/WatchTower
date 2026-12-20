package dev.mcstatus.watchtower.cli;

import java.util.ArrayList;
import java.util.List;

/** Plain-text table: each column as wide as its longest cell, two spaces between columns, a rule under the header. */
final class CliTable {
    private CliTable() {
    }

    static List<String> render(String indent, List<String> headers, List<List<String>> rows) {
        int cols = headers.size();
        int[] width = new int[cols];
        for (int c = 0; c < cols; c++) {
            width[c] = headers.get(c).length();
        }
        for (List<String> row : rows) {
            for (int c = 0; c < cols; c++) {
                width[c] = Math.max(width[c], cell(row, c).length());
            }
        }
        List<String> out = new ArrayList<>();
        out.add(line(indent, headers, width));
        StringBuilder rule = new StringBuilder(indent);
        for (int c = 0; c < cols; c++) {
            if (c > 0) {
                rule.append("  ");
            }
            rule.append("-".repeat(width[c]));
        }
        out.add(rule.toString());
        for (List<String> row : rows) {
            out.add(line(indent, row, width));
        }
        return out;
    }

    private static String cell(List<String> row, int c) {
        if (c >= row.size() || row.get(c) == null || row.get(c).isBlank()) {
            return "-";
        }
        return row.get(c);
    }

    private static String line(String indent, List<String> row, int[] width) {
        StringBuilder sb = new StringBuilder(indent);
        for (int c = 0; c < width.length; c++) {
            String v = cell(row, c);
            if (c > 0) {
                sb.append("  ");
            }
            sb.append(v);
            if (c < width.length - 1) {
                sb.append(" ".repeat(width[c] - v.length()));
            }
        }
        return sb.toString();
    }
}
