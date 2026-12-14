package com.coditas.visitortracker.realtime;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.auth.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class SseController {
    private final SseHub hub;

    public SseController(SseHub hub) { this.hub = hub; }

    /** Cookie-authenticated live stream. What the browser receives is decided here from the logged-in user only. */
    @GetMapping(path = "/api/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                             HttpServletRequest req, HttpServletResponse res) {
        AuthUser user = CurrentUser.get().orElseThrow();
        res.setHeader("X-Accel-Buffering", "no"); // nginx: do not buffer the stream
        res.setHeader("Cache-Control", "no-cache, no-transform");
        HttpSession session = req.getSession(false);

        SseEmitter emitter = new SseEmitter(0L); // never times out; heartbeats keep proxies awake
        SseHub.Subscription sub = hub.subscribe(user.id(), user.role(), session == null ? null : session.getId(),
                new EmitterSink(emitter), parse(lastEventId));
        emitter.onCompletion(sub::close);
        emitter.onTimeout(sub::close);
        emitter.onError(e -> sub.close());
        return emitter;
    }

    /** A missing id = fresh connection; an unreadable one is treated as "unknown" and forces a resync. */
    static Long parse(String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) return null;
        try { return Long.parseLong(lastEventId.trim()); } catch (NumberFormatException e) { return -1L; }
    }

    private record EmitterSink(SseEmitter emitter) implements Sink {
        @Override public void send(Frame f) throws IOException {
            if (f.comment() != null) emitter.send(SseEmitter.event().comment(f.comment()));
            else emitter.send(SseEmitter.event().id(String.valueOf(f.id())).name(f.name()).data(f.data()));
        }
        @Override public void close() { emitter.complete(); }
    }
}
