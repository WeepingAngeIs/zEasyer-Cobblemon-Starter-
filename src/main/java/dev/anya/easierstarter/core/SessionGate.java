package dev.anya.easierstarter.core;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Server-owned nonces bind permissions, roster identity and connection lifetime. */
public final class SessionGate {
    public record Session(String id, String revision, boolean preview, long expiresAt) {}
    public enum Decision { ALLOW, NO_SESSION, WRONG_SESSION, PREVIEW_ONLY, EXPIRED, STALE }
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Clock clock;
    public SessionGate() { this(Clock.systemUTC()); }
    public SessionGate(Clock clock) { this.clock = clock; }
    public synchronized Session open(UUID player, String revision, boolean preview) {
        Session session = new Session(UUID.randomUUID().toString(), revision, preview, clock.millis() + 600_000);
        sessions.put(player, session); return session;
    }
    public synchronized Session get(UUID player) { return sessions.get(player); }
    public synchronized void close(UUID player) { sessions.remove(player); }
    public synchronized void clear() { sessions.clear(); }
    public synchronized Decision authorize(UUID player, String sessionId, String revision, String activeRevision) {
        Session session = sessions.get(player);
        if (session == null) return Decision.NO_SESSION;
        if (!session.id().equals(sessionId)) return Decision.WRONG_SESSION;
        if (session.preview()) return Decision.PREVIEW_ONLY;
        if (clock.millis() >= session.expiresAt()) return Decision.EXPIRED;
        if (!session.revision().equals(revision) || !revision.equals(activeRevision)) return Decision.STALE;
        return Decision.ALLOW;
    }
}
