package com.coditas.visitortracker.realtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The last N events, for {@code Last-Event-ID} replay. Ids are strictly increasing and start above {@code base}
 * (the id issued before the first event of this process), so a browser that remembers an id from before a server
 * restart is recognised and told to resync.
 */
public class EventRingBuffer {
    private final int capacity;
    private final long base;
    private final ArrayDeque<RealtimeEvent> events;

    public EventRingBuffer(int capacity, long base) {
        this.capacity = capacity;
        this.base = base;
        this.events = new ArrayDeque<>(capacity);
    }

    public synchronized void add(RealtimeEvent e) {
        if (events.size() == capacity) events.pollFirst();
        events.addLast(e);
    }

    public synchronized long latestId() { return events.isEmpty() ? base : events.peekLast().id(); }

    /**
     * Events after {@code lastId}. Empty Optional = the gap cannot be filled (too old, or from before a restart)
     * and the caller must send {@code resync}. An empty list = the client is up to date.
     */
    public synchronized Optional<List<RealtimeEvent>> since(long lastId) {
        if (lastId < base) return Optional.empty();
        if (events.isEmpty()) return lastId == base ? Optional.of(List.of()) : Optional.empty();
        long oldest = events.peekFirst().id();
        long latest = events.peekLast().id();
        if (lastId > latest) return Optional.empty();
        if (lastId < oldest - 1) return Optional.empty();
        List<RealtimeEvent> out = new ArrayList<>();
        for (RealtimeEvent e : events) if (e.id() > lastId) out.add(e);
        return Optional.of(out);
    }
}
