package com.coditas.visitortracker.realtime;

import static org.junit.jupiter.api.Assertions.*;

import com.coditas.visitortracker.common.events.AlertEvent;
import com.coditas.visitortracker.common.events.InterviewEvent;
import org.junit.jupiter.api.Test;

class RealtimeMappingTest {
    @Test void everyInterviewEventTypeHasAStreamName() {
        for (var t : InterviewEvent.Type.values()) assertTrue(RealtimePublisher.interviewEventName(t).startsWith("interview."));
        assertEquals("interview.created", RealtimePublisher.interviewEventName(InterviewEvent.Type.CHECKED_IN));
        assertEquals("interview.terminated", RealtimePublisher.interviewEventName(InterviewEvent.Type.TERMINATED));
        assertEquals("interview.exited", RealtimePublisher.interviewEventName(InterviewEvent.Type.EXITED));
        assertEquals("interview.updated", RealtimePublisher.interviewEventName(InterviewEvent.Type.EXTENDED));
    }

    @Test void everyAlertEventTypeHasAStreamName() {
        assertEquals("alert.opened", RealtimePublisher.alertEventName(AlertEvent.Type.OPENED));
        assertEquals("alert.reminder", RealtimePublisher.alertEventName(AlertEvent.Type.REMINDER));
        assertEquals("alert.escalated", RealtimePublisher.alertEventName(AlertEvent.Type.ESCALATED));
        assertEquals("alert.exhausted", RealtimePublisher.alertEventName(AlertEvent.Type.EXHAUSTED));
        assertEquals("alert.acknowledged", RealtimePublisher.alertEventName(AlertEvent.Type.ACKNOWLEDGED));
    }

    @Test void lastEventIdParsing() {
        assertNull(SseController.parse(null));
        assertNull(SseController.parse(" "));
        assertEquals(42L, SseController.parse("42"));
        assertEquals(-1L, SseController.parse("garbage")); // forces a resync
    }
}
