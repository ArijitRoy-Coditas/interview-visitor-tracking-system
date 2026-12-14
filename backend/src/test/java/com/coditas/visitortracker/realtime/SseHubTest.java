package com.coditas.visitortracker.realtime;

import static org.junit.jupiter.api.Assertions.*;

import com.coditas.visitortracker.user.Role;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SseHubTest {
    static class Rec implements Sink {
        final List<Frame> frames = Collections.synchronizedList(new ArrayList<>());
        boolean closed, failOnSend;
        @Override public void send(Frame f) throws IOException {
            if (failOnSend) throw new IOException("broken pipe");
            frames.add(f);
        }
        @Override public void close() { closed = true; }
        List<String> names() { return frames.stream().filter(f -> f.comment() == null).map(Frame::name).toList(); }
        List<Long> ids() { return frames.stream().filter(f -> f.comment() == null).map(Frame::id).toList(); }
        long pings() { return frames.stream().filter(f -> "ping".equals(f.comment())).count(); }
    }

    final UUID guard = UUID.randomUUID(), adminId = UUID.randomUUID(), ivA = UUID.randomUUID(), ivB = UUID.randomUUID();

    SseHub hub() { return new SseHub(1_000, 1000, 5, 256, Runnable::run); }

    @Test void interviewerAOnlySeesHisOwnCandidates() {
        var h = hub();
        Rec g = new Rec(), a = new Rec(), b = new Rec(), adm = new Rec();
        h.subscribe(guard, Role.GUARD, "s1", g, null);
        h.subscribe(ivA, Role.INTERVIEWER, "s2", a, null);
        h.subscribe(ivB, Role.INTERVIEWER, "s3", b, null);
        h.subscribe(adminId, Role.ADMIN, "s4", adm, null);

        h.publish("interview.created", "{\"x\":1}", Audience.forInterview(ivA));
        h.publish("alert.opened", "{}", Audience.forInterview(ivB));

        assertEquals(List.of("interview.created", "alert.opened"), g.names());
        assertEquals(List.of("interview.created", "alert.opened"), adm.names());
        assertEquals(List.of("interview.created"), a.names());
        assertEquals(List.of("alert.opened"), b.names());
    }

    @Test void emailFailedGoesToAdminsOnlyWhenNotAboutAnInterview() {
        var h = hub();
        Rec g = new Rec(), adm = new Rec();
        h.subscribe(guard, Role.GUARD, "s1", g, null);
        h.subscribe(adminId, Role.ADMIN, "s2", adm, null);
        h.publish("email.failed", "{}", Audience.adminsOnly());
        assertEquals(List.of(), g.names());
        assertEquals(List.of("email.failed"), adm.names());
    }

    @Test void idsIncreaseAndTheFirstFrameIsAHeartbeatComment() {
        var h = hub();
        Rec g = new Rec();
        h.subscribe(guard, Role.GUARD, "s1", g, null);
        assertEquals(1, g.pings());
        h.publish("interview.updated", "{}", Audience.guardsAndAdmins());
        h.publish("interview.updated", "{}", Audience.guardsAndAdmins());
        List<Long> ids = g.ids();
        assertEquals(2, ids.size());
        assertTrue(ids.get(1) > ids.get(0));
    }

    @Test void reconnectReplaysMissedEventsFilteredByAudience() {
        var h = hub();
        var first = h.publish("interview.created", "{}", Audience.forInterview(ivA));
        h.publish("interview.updated", "{}", Audience.forInterview(ivB));
        h.publish("interview.updated", "{}", Audience.forInterview(ivA));

        Rec a = new Rec();
        h.subscribe(ivA, Role.INTERVIEWER, "s", a, first.id());
        assertEquals(List.of("interview.updated"), a.names()); // only A's event after `first`; B's never replayed
        assertEquals(1, a.ids().size());
    }

    @Test void unknownOrTooOldIdGetsResyncWithTheCurrentId() {
        var h = hub();
        h.publish("interview.created", "{}", Audience.guardsAndAdmins());
        Rec g = new Rec();
        h.subscribe(guard, Role.GUARD, "s", g, 5L); // before the base: e.g. id from before a server restart
        assertEquals(List.of("resync"), g.names());
        assertEquals(h.latestId(), g.ids().get(0));
    }

    @Test void bufferOverflowMeansResync() {
        var h = new SseHub(0, 3, 5, 256, Runnable::run);
        for (int i = 0; i < 10; i++) h.publish("interview.updated", "{}", Audience.guardsAndAdmins());
        Rec g = new Rec();
        h.subscribe(guard, Role.GUARD, "s", g, 2L);
        assertEquals(List.of("resync"), g.names());
    }

    @Test void sixthStreamOfAUserClosesTheOldest() {
        var h = hub();
        List<Rec> recs = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Rec r = new Rec();
            recs.add(r);
            h.subscribe(guard, Role.GUARD, "s" + i, r, null);
        }
        assertTrue(recs.get(0).closed);
        assertFalse(recs.get(1).closed);
        assertFalse(recs.get(5).closed);
        assertEquals(5, h.connections(guard));
    }

    @Test void otherUsersAreNotAffectedByTheStreamLimit() {
        var h = hub();
        Rec other = new Rec();
        h.subscribe(adminId, Role.ADMIN, "x", other, null);
        for (int i = 0; i < 7; i++) h.subscribe(guard, Role.GUARD, "s" + i, new Rec(), null);
        assertFalse(other.closed);
    }

    @Test void brokenSocketDropsOnlyThatSubscriber() {
        var h = hub();
        Rec bad = new Rec(), good = new Rec();
        h.subscribe(guard, Role.GUARD, "s1", bad, null);
        h.subscribe(adminId, Role.ADMIN, "s2", good, null);
        bad.failOnSend = true;
        h.publish("interview.updated", "{}", Audience.guardsAndAdmins());
        assertTrue(bad.closed);
        assertEquals(1, h.connections());
        assertEquals(List.of("interview.updated"), good.names());
    }

    @Test void slowClientWithAFullQueueIsDroppedAndNeverBlocksThePublisher() {
        List<Runnable> parked = new ArrayList<>();
        var h = new SseHub(0, 1000, 5, 4, parked::add); // the "network" never drains
        Rec slow = new Rec();
        h.subscribe(guard, Role.GUARD, "s", slow, null);
        for (int i = 0; i < 20; i++) h.publish("interview.updated", "{}", Audience.guardsAndAdmins()); // returns immediately
        assertTrue(slow.closed);
        assertEquals(0, h.connections());
    }

    @Test void closingASessionOrUserEndsTheirStreams() {
        var h = hub();
        Rec s1 = new Rec(), s2 = new Rec(), s3 = new Rec();
        h.subscribe(guard, Role.GUARD, "sess-1", s1, null);
        h.subscribe(guard, Role.GUARD, "sess-2", s2, null);
        h.subscribe(adminId, Role.ADMIN, "sess-3", s3, null);
        h.closeSession("sess-1");
        assertTrue(s1.closed);
        assertFalse(s2.closed);
        h.closeUser(guard);
        assertTrue(s2.closed);
        assertFalse(s3.closed);
        assertEquals(1, h.connections());
    }

    @Test void heartbeatReachesEveryone() {
        var h = hub();
        Rec a = new Rec(), b = new Rec();
        h.subscribe(guard, Role.GUARD, "s1", a, null);
        h.subscribe(ivA, Role.INTERVIEWER, "s2", b, null);
        h.heartbeat();
        assertEquals(2, a.pings());
        assertEquals(2, b.pings());
    }

    @Test void closedSubscriptionReceivesNothingMore() {
        var h = hub();
        Rec g = new Rec();
        var sub = h.subscribe(guard, Role.GUARD, "s", g, null);
        sub.close();
        h.publish("interview.updated", "{}", Audience.guardsAndAdmins());
        assertEquals(List.of(), g.names());
        assertTrue(g.closed);
    }

    @Test void streamsWhoseSessionNoLongerExistsAreClosed() {
        var h = hub();
        Rec alive = new Rec(), dead = new Rec(), dead2 = new Rec();
        h.subscribe(guard, Role.GUARD, "alive", alive, null);
        h.subscribe(adminId, Role.ADMIN, "gone", dead, null);
        h.subscribe(adminId, Role.ADMIN, "gone", dead2, null); // two tabs, same login
        h.closeDeadSessions("alive"::equals);
        assertFalse(alive.closed);
        assertTrue(dead.closed);
        assertTrue(dead2.closed);
    }
}
