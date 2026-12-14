package com.coditas.visitortracker.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Test clock: real time plus an adjustable offset, so it stays consistent with the database's now() until a test
 * deliberately moves it ({@link #advance}) or freezes it ({@link #freezeAt}).
 */
public class MutableClock extends Clock {
    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
    private final AtomicReference<Instant> frozen = new AtomicReference<>();

    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }

    @Override
    public Instant instant() {
        Instant f = frozen.get();
        return f != null ? f : Instant.now().plus(offset.get());
    }

    public void advance(Duration d) {
        Instant f = frozen.get();
        if (f != null) frozen.set(f.plus(d)); else offset.updateAndGet(o -> o.plus(d));
    }

    public void freezeAt(Instant at) { frozen.set(at); }

    public void reset() { frozen.set(null); offset.set(Duration.ZERO); }
}
