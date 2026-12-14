package com.coditas.visitortracker.notification;

public record SendResult(boolean ok, boolean permanent, String code, String text, String messageId) {
    public static SendResult ok(String messageId) { return new SendResult(true, false, "OK", "accepted", messageId); }
    public static SendResult temporary(String code, String text) { return new SendResult(false, false, code, text, null); }
    public static SendResult permanent(String code, String text) { return new SendResult(false, true, code, text, null); }
}
