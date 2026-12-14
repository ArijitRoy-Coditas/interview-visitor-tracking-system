package com.coditas.visitortracker.privacy;

import com.coditas.visitortracker.photo.ObjectStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * FR-PR-3: a photo object that no candidate row points to (a check-in that failed after the photo was stored and whose cleanup
 * failed too, or a purge that crashed after the DB step) is deleted once it is older than 24 hours. The age rule protects a
 * check-in that is in progress right now: its photo is stored before its row is committed.
 * An object whose age the store cannot tell is never deleted.
 */
@Component
public class OrphanPhotoSweeper {
    private static final Logger log = LoggerFactory.getLogger(OrphanPhotoSweeper.class);
    static final Duration MIN_AGE = Duration.ofHours(24);
    private static final String PREFIX = "photos/";

    private final ObjectStore store;
    private final JdbcClient jdbc;
    private final Clock clock;

    public OrphanPhotoSweeper(ObjectStore store, JdbcClient jdbc, Clock clock) {
        this.store = store; this.jdbc = jdbc; this.clock = clock;
    }

    /** Keys that are orphans and old enough to delete. */
    public List<String> findOrphans() {
        Set<String> referenced = new HashSet<>(jdbc.sql("SELECT photo_key FROM candidates WHERE photo_key IS NOT NULL").query(String.class).list());
        Instant oldest = clock.instant().minus(MIN_AGE);
        return store.listEntries().stream()
                .filter(e -> e.key().startsWith(PREFIX))
                .filter(e -> !referenced.contains(e.key()))
                .filter(e -> e.lastModified() != null && e.lastModified().isBefore(oldest))
                .map(ObjectStore.Entry::key)
                .toList();
    }

    /** Deletes the orphans; returns how many were removed. */
    public int sweep() {
        int n = 0;
        for (String key : findOrphans()) {
            try { store.delete(key); n++; } catch (RuntimeException e) { log.warn("Could not delete orphan photo object {}", key); }
        }
        if (n > 0) log.info("Orphan photo sweeper removed {} object(s)", n);
        return n;
    }
}
