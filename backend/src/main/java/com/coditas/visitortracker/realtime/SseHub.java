package com.coditas.visitortracker.realtime;

import com.coditas.visitortracker.user.Role;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Registry of connected browsers + the event ring buffer.
 * Publishing never blocks on a browser: every subscriber has a small bounded queue drained by its own task.
 * A subscriber whose queue overflows (or whose socket fails) is dropped; its EventSource reconnects and resyncs.
 */
@Component
public class SseHub {
    private static final Logger log = LoggerFactory.getLogger(SseHub.class);
    public static final int BUFFER = 1000, MAX_STREAMS_PER_USER = 5, QUEUE = 256;

    private final EventRingBuffer buffer;
    private final AtomicLong ids;
    private final int maxPerUser;
    private final int queueSize;
    private final Executor executor;
    private final ExecutorService ownedExecutor;
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();

    @org.springframework.beans.factory.annotation.Autowired
    public SseHub(Clock clock) {
        this(clock.millis() * 1000, BUFFER, MAX_STREAMS_PER_USER, QUEUE, Executors.newVirtualThreadPerTaskExecutor());
    }

    private SseHub(long baseId, int bufferSize, int maxPerUser, int queueSize, ExecutorService owned) {
        this(baseId, bufferSize, maxPerUser, queueSize, (Executor) owned, owned);
    }

    /** Test constructor: caller chooses base id, sizes and the executor (e.g. {@code Runnable::run}). */
    SseHub(long baseId, int bufferSize, int maxPerUser, int queueSize, Executor executor) {
        this(baseId, bufferSize, maxPerUser, queueSize, executor, null);
    }

    private SseHub(long baseId, int bufferSize, int maxPerUser, int queueSize, Executor executor, ExecutorService owned) {
        this.ids = new AtomicLong(baseId);
        this.buffer = new EventRingBuffer(bufferSize, baseId);
        this.maxPerUser = maxPerUser;
        this.queueSize = queueSize;
        this.executor = executor;
        this.ownedExecutor = owned;
    }

    @PreDestroy
    void shutdown() {
        subscribers.forEach(Subscriber::close);
        if (ownedExecutor != null) ownedExecutor.shutdownNow();
    }

    /** Publish to everyone allowed to see it. Safe to call from any thread, never blocks on a slow browser. */
    public RealtimeEvent publish(String type, String data, Audience audience) {
        synchronized (this) {
            RealtimeEvent e = new RealtimeEvent(ids.incrementAndGet(), type, data, audience);
            buffer.add(e);
            Sink.Frame f = Sink.Frame.event(e.id(), e.type(), e.data());
            for (Subscriber s : subscribers) if (AudienceMatcher.matches(s.role, s.userId, audience)) s.offer(f);
            return e;
        }
    }

    /**
     * Registers a browser. If {@code lastEventId} is given, missed events it is allowed to see are queued first;
     * if the gap cannot be filled it gets a {@code resync} event instead. Returns the handle used to unregister.
     */
    public Subscription subscribe(UUID userId, Role role, String sessionId, Sink sink, Long lastEventId) {
        Subscriber s = new Subscriber(userId, role, sessionId, sink);
        synchronized (this) {
            List<Subscriber> mine = new ArrayList<>();
            for (Subscriber x : subscribers) if (x.userId.equals(userId)) mine.add(x);
            while (mine.size() >= maxPerUser) { // oldest first (list is in insertion order)
                Subscriber oldest = mine.remove(0);
                oldest.close();
            }
            s.offer(Sink.Frame.ping()); // first bytes: lets the browser fire "open" right away
            Optional<List<RealtimeEvent>> missed = lastEventId == null ? Optional.of(List.of()) : buffer.since(lastEventId);
            if (missed.isPresent()) {
                for (RealtimeEvent e : missed.get())
                    if (AudienceMatcher.matches(role, userId, e.audience())) s.offer(Sink.Frame.event(e.id(), e.type(), e.data()));
            } else {
                s.offer(Sink.Frame.event(buffer.latestId(), "resync", "{\"message\":\"You may have missed events. Reload the snapshot.\"}"));
            }
            subscribers.add(s);
        }
        return s::close;
    }

    /** Heartbeat comment line to every browser (keeps proxies from closing idle streams). */
    public void heartbeat() { for (Subscriber s : subscribers) s.offer(Sink.Frame.ping()); }

    public void closeUser(UUID userId) { subscribers.stream().filter(s -> s.userId.equals(userId)).forEach(Subscriber::close); }

    public void closeSession(String sessionId) {
        if (sessionId == null) return;
        subscribers.stream().filter(s -> sessionId.equals(s.sessionId)).forEach(Subscriber::close);
    }

    /** Closes every stream whose login session no longer exists (expired, deleted by any path). */
    public void closeDeadSessions(java.util.function.Predicate<String> sessionExists) {
        subscribers.stream().map(s -> s.sessionId).filter(java.util.Objects::nonNull).distinct()
                .filter(id -> !sessionExists.test(id)).forEach(this::closeSession);
    }

    public int connections() { return subscribers.size(); }

    public int connections(UUID userId) { return (int) subscribers.stream().filter(s -> s.userId.equals(userId)).count(); }

    public long latestId() { return buffer.latestId(); }

    @FunctionalInterface
    public interface Subscription { void close(); }

    private final class Subscriber {
        final UUID userId;
        final Role role;
        final String sessionId;
        final Sink sink;
        final BlockingQueue<Sink.Frame> queue = new ArrayBlockingQueue<>(queueSize);
        final AtomicBoolean draining = new AtomicBoolean();
        final AtomicBoolean closed = new AtomicBoolean();

        Subscriber(UUID userId, Role role, String sessionId, Sink sink) {
            this.userId = userId; this.role = role; this.sessionId = sessionId; this.sink = sink;
        }

        void offer(Sink.Frame f) {
            if (closed.get()) return;
            if (!queue.offer(f)) { // slow client: drop it, it will reconnect and resync
                log.warn("Dropping slow SSE subscriber of user {}", userId);
                close();
                return;
            }
            schedule();
        }

        void schedule() {
            if (draining.compareAndSet(false, true)) {
                try { executor.execute(this::drain); }
                catch (RuntimeException ex) { draining.set(false); close(); }
            }
        }

        void drain() {
            try {
                Sink.Frame f;
                while (!closed.get() && (f = queue.poll()) != null) sink.send(f);
            } catch (IOException | RuntimeException ex) {
                close();
            } finally {
                draining.set(false);
                if (!closed.get() && !queue.isEmpty()) schedule();
            }
        }

        void close() {
            if (closed.compareAndSet(false, true)) {
                subscribers.remove(this);
                queue.clear();
                try { sink.close(); } catch (RuntimeException ignored) { /* already gone */ }
            }
        }
    }
}
