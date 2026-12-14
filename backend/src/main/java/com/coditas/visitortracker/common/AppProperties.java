package com.coditas.visitortracker.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Technical configuration (environment). Business settings live in the database (Module 02). */
@ConfigurationProperties("app")
public record AppProperties(
        @DefaultValue("http://localhost:5173") String baseUrl,
        @DefaultValue("1") double timeScale,
        @DefaultValue("30000") long reconcileIntervalMs,
        @DefaultValue("10000") long reconcileGraceMs,
        @DefaultValue("2000") long outboxPollMs,
        @DefaultValue(".data/photos") String photoDir,
        String encryptionKey,
        String ackTokenSecret,
        @DefaultValue Mail mail,
        @DefaultValue Bootstrap bootstrap) {

    public record Mail(@DefaultValue("true") boolean enabled, @DefaultValue("alerts@visitor-tracker.local") String from) {}

    public record Bootstrap(@DefaultValue("admin@example.com") String adminEmail,
                            @DefaultValue("ChangeMe-Admin-123") String adminPassword,
                            @DefaultValue("false") boolean seedDemo) {}
}
