package com.coditas.visitortracker.realtime;

import java.io.IOException;

/** Where frames go for one browser. Production: an SseEmitter; tests: a list. */
public interface Sink {
    /** One SSE frame. {@code comment} frames (heartbeat) have no id/name/data. */
    record Frame(Long id, String name, String data, String comment) {
        public static Frame event(long id, String name, String data) { return new Frame(id, name, data, null); }
        public static Frame ping() { return new Frame(null, null, null, "ping"); }
    }

    void send(Frame frame) throws IOException;

    void close();
}
