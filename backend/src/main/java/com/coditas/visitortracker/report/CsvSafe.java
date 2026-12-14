package com.coditas.visitortracker.report;

/** Neutralises CSV/spreadsheet formula injection. */
public final class CsvSafe {
    private CsvSafe() {}

    public static String cell(Object value) {
        if (value == null) return "";
        String s = String.valueOf(value);
        if (s.isEmpty()) return s;
        char c = s.charAt(0);
        if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') {
            return "'" + s;
        }
        return s;
    }
}
