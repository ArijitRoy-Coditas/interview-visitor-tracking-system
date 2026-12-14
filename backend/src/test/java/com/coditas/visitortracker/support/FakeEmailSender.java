package com.coditas.visitortracker.support;

import com.coditas.visitortracker.notification.EmailSender;
import com.coditas.visitortracker.notification.OutgoingEmail;
import com.coditas.visitortracker.notification.SendResult;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Records every send attempt; the outcome is scripted per test (default: always accepted). */
public class FakeEmailSender implements EmailSender {
    private final List<OutgoingEmail> attempts = new CopyOnWriteArrayList<>();
    private final List<OutgoingEmail> delivered = new CopyOnWriteArrayList<>();
    private final AtomicInteger counter = new AtomicInteger();
    private volatile Function<OutgoingEmail, SendResult> behaviour = e -> SendResult.ok("fake-" + counter.incrementAndGet());

    @Override
    public SendResult send(OutgoingEmail email) {
        attempts.add(email);
        SendResult r = behaviour.apply(email);
        if (r.ok()) delivered.add(email);
        return r;
    }

    public void behave(Function<OutgoingEmail, SendResult> b) { this.behaviour = b; }
    public void failTemporarily() { behave(e -> SendResult.temporary("421", "service not available")); }
    public void failPermanently() { behave(e -> SendResult.permanent("550", "mailbox unavailable")); }
    public List<OutgoingEmail> attempts() { return attempts; }
    public List<OutgoingEmail> delivered() { return delivered; }

    public void reset() {
        attempts.clear();
        delivered.clear();
        behaviour = e -> SendResult.ok("fake-" + counter.incrementAndGet());
    }
}
