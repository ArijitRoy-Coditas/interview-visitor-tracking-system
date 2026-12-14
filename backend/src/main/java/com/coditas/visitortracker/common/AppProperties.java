package com.coditas.visitortracker.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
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
        @DefaultValue Bootstrap bootstrap,
        @DefaultValue Storage storage) {

    /** Keeps the pre-S3 constructor shape for callers (tests) that do not care about storage. */
    public AppProperties(String baseUrl, double timeScale, long reconcileIntervalMs, long reconcileGraceMs, long outboxPollMs,
                         String photoDir, String encryptionKey, String ackTokenSecret, Mail mail, Bootstrap bootstrap) {
        this(baseUrl, timeScale, reconcileIntervalMs, reconcileGraceMs, outboxPollMs, photoDir, encryptionKey, ackTokenSecret,
                mail, bootstrap, new Storage("local", new S3(null, "us-east-1", null, false, null, null)));
    }

    @ConstructorBinding
    public AppProperties {}

    public record Mail(@DefaultValue("true") boolean enabled, @DefaultValue("alerts@visitor-tracker.local") String from) {}

    public record Bootstrap(@DefaultValue("admin@example.com") String adminEmail,
                            @DefaultValue("ChangeMe-Admin-123") String adminPassword,
                            @DefaultValue("false") boolean seedDemo) {}

    /** Where candidate photos live: {@code local} (disk, default) or {@code s3} (AWS S3 / MinIO / any S3-compatible store). */
    public record Storage(@DefaultValue("local") String type, @DefaultValue S3 s3) {}

    /**
     * @param bucket          required when type=s3
     * @param endpoint        optional endpoint override (MinIO: http://minio:9000); empty = real AWS
     * @param pathStyleAccess true for MinIO and most self-hosted stores
     * @param accessKey       optional; together with secretKey. When empty the default AWS credentials chain is used
     */
    public record S3(String bucket, @DefaultValue("us-east-1") String region, String endpoint,
                     @DefaultValue("false") boolean pathStyleAccess, String accessKey, String secretKey) {}
}
