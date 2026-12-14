package com.coditas.visitortracker.common.events;

import java.util.UUID;

public record EmailFailedEvent(UUID emailId, UUID interviewId, String emailType) {}
