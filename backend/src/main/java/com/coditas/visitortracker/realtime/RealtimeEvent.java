package com.coditas.visitortracker.realtime;

/** One event on the stream. {@code data} is already serialised JSON (done once, not once per browser). */
public record RealtimeEvent(long id, String type, String data, Audience audience) {}
