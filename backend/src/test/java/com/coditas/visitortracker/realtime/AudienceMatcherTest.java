package com.coditas.visitortracker.realtime;

import static org.junit.jupiter.api.Assertions.*;

import com.coditas.visitortracker.user.Role;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AudienceMatcherTest {
    final UUID mine = UUID.randomUUID(), other = UUID.randomUUID();

    @Test void interviewEventsReachGuardAdminAndOnlyTheAssignedInterviewer() {
        Audience a = Audience.forInterview(mine);
        assertTrue(AudienceMatcher.matches(Role.GUARD, UUID.randomUUID(), a));
        assertTrue(AudienceMatcher.matches(Role.ADMIN, UUID.randomUUID(), a));
        assertTrue(AudienceMatcher.matches(Role.INTERVIEWER, mine, a));
        assertFalse(AudienceMatcher.matches(Role.INTERVIEWER, other, a));
    }

    @Test void adminOnlyEventsAreHiddenFromGuardsAndInterviewers() {
        Audience a = Audience.adminsOnly();
        assertTrue(AudienceMatcher.matches(Role.ADMIN, mine, a));
        assertFalse(AudienceMatcher.matches(Role.GUARD, mine, a));
        assertFalse(AudienceMatcher.matches(Role.INTERVIEWER, mine, a));
    }

    @Test void guardsAndAdminsEventsAreNeverSentToInterviewers() {
        Audience a = Audience.guardsAndAdmins();
        assertTrue(AudienceMatcher.matches(Role.GUARD, mine, a));
        assertFalse(AudienceMatcher.matches(Role.INTERVIEWER, mine, a));
    }

    @Test void interviewerNeverMatchesAnAudienceWithoutAnOwner() {
        assertFalse(AudienceMatcher.matches(Role.INTERVIEWER, mine, new Audience(true, true, null)));
    }
}
