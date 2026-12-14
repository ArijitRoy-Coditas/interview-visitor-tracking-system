package com.coditas.visitortracker.realtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class EventRingBufferTest {
    static RealtimeEvent ev(long id) { return new RealtimeEvent(id, "interview.updated", "{}", Audience.guardsAndAdmins()); }

    static List<Long> ids(List<RealtimeEvent> l) { return l.stream().map(RealtimeEvent::id).toList(); }

    @Test void replaysOnlyEventsAfterTheGivenId() {
        var b = new EventRingBuffer(10, 100);
        for (long i = 101; i <= 105; i++) b.add(ev(i));
        assertEquals(List.of(104L, 105L), ids(b.since(103).orElseThrow()));
    }

    @Test void upToDateClientGetsAnEmptyReplayNotAResync() {
        var b = new EventRingBuffer(10, 100);
        b.add(ev(101));
        assertEquals(List.of(), b.since(101).orElseThrow());
    }

    @Test void overflowedBufferForcesResync() {
        var b = new EventRingBuffer(3, 100);
        for (long i = 101; i <= 110; i++) b.add(ev(i)); // keeps 108..110
        assertTrue(b.since(100).isEmpty());
        assertTrue(b.since(106).isEmpty());          // 107 was dropped
        assertEquals(List.of(108L, 109L, 110L), ids(b.since(107).orElseThrow())); // nothing missed after 107
    }

    @Test void idFromBeforeARestartForcesResync() {
        var b = new EventRingBuffer(10, 5_000); // new process started its ids above the old ones
        assertTrue(b.since(4_321).isEmpty());
        b.add(ev(5_001));
        assertTrue(b.since(4_321).isEmpty());
    }

    @Test void idFromTheFutureForcesResync() {
        var b = new EventRingBuffer(10, 100);
        b.add(ev(101));
        assertTrue(b.since(999).isEmpty());
    }

    @Test void emptyBufferIsFineForAClientAtTheBase() {
        var b = new EventRingBuffer(10, 100);
        assertEquals(List.of(), b.since(100).orElseThrow());
        assertEquals(100, b.latestId());
    }
}
