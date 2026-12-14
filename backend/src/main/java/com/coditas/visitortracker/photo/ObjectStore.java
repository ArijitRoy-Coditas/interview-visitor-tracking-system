package com.coditas.visitortracker.photo;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Where photo bytes live. Local disk for development; an S3-compatible adapter can implement the same interface. */
public interface ObjectStore {
    void put(String key, byte[] bytes);
    Optional<byte[]> get(String key);
    void delete(String key);
    List<String> listKeys();

    /** An object with its last-modified time ({@code null} = unknown). */
    record Entry(String key, Instant lastModified) {}

    /**
     * Keys with their age, for the orphan sweeper. The default knows no ages, and the sweeper never deletes an object
     * whose age is unknown, so a store that does not override this is simply never swept.
     */
    default List<Entry> listEntries() { return listKeys().stream().map(k -> new Entry(k, null)).toList(); }
}
