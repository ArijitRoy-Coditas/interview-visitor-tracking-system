package com.coditas.visitortracker.auth;

import java.util.UUID;

/** Every login session of this user was ended (deactivated, role changed, password reset). */
public record SessionsRevokedEvent(UUID userId) {}
