package com.coditas.visitortracker.common;

import java.time.Duration;

public final class Texts {
    private Texts() {}

    public static String clean(String s) { return s == null ? null : s.trim(); }

    /** 125 s -> "2m 05s"; 3700 s -> "1h 01m". */
    public static String duration(Duration d) {
        long s = Math.max(0, d.getSeconds());
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return "%dh %02dm".formatted(h, m);
        return "%dm %02ds".formatted(m, sec);
    }

    public static String firstName(String full) {
        if (full == null) return "";
        String t = full.trim();
        int i = t.indexOf(' ');
        return i < 0 ? t : t.substring(0, i);
    }
}
