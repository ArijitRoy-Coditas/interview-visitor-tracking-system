package com.coditas.visitortracker.user;

import java.time.Instant;
import java.util.UUID;

public record UserRow(UUID id, String name, String email, String phone, Role role, String passwordHash, boolean active,
                      boolean mustChangePassword, int failedAttempts, Instant lockedUntil, Instant lastLoginAt,
                      Instant createdAt, long version) {
    public boolean lockedAt(Instant now) { return lockedUntil != null && lockedUntil.isAfter(now); }
}
