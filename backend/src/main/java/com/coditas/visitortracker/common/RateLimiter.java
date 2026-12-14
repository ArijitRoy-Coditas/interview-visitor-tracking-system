package com.coditas.visitortracker.common;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Tiny in-memory sliding-window limiter (single instance). Used for login and the public acknowledge endpoints. */
@Component
public class RateLimiter {
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public RateLimiter(Clock clock) { this.clock = clock; }

    public void check(String key, int max, long windowMs) {
        long now = clock.millis();
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > windowMs) q.pollFirst();
            if (q.size() >= max) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests. Please wait a moment.");
            }
            q.addLast(now);
        }
        if (hits.size() > 20_000) hits.clear(); // crude memory guard
    }
}
