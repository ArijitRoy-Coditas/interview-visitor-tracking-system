package com.coditas.visitortracker.realtime;

import com.coditas.visitortracker.auth.SessionEndedEvent;
import com.coditas.visitortracker.auth.SessionsRevokedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.session.events.AbstractSessionEvent;
import org.springframework.stereotype.Component;

/**
 * A stream must not outlive the login it was opened with (logout, expiry, deactivation, role change).
 * Immediate paths are the events below; {@link HeartbeatScheduler} additionally closes streams whose session is gone
 * (idle expiry), so nothing depends on a single mechanism.
 */
@Component
public class SessionClosedListener {
    private final SseHub hub;

    public SessionClosedListener(SseHub hub) { this.hub = hub; }

    @EventListener
    public void onSessionEnded(AbstractSessionEvent e) { hub.closeSession(e.getSessionId()); }

    @EventListener
    public void onLogout(SessionEndedEvent e) { hub.closeSession(e.sessionId()); }

    @EventListener
    public void onRevoked(SessionsRevokedEvent e) { hub.closeUser(e.userId()); }
}
