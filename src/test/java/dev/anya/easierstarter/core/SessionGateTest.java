package dev.anya.easierstarter.core;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static dev.anya.easierstarter.core.SessionGate.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

class SessionGateTest {
    @Test void validSessionRequiresExactNonceAndCurrentRevision() {
        SessionGate gate = new SessionGate();
        UUID player = UUID.randomUUID();
        assertEquals(NO_SESSION, gate.authorize(player, "unknown", "rev-a", "rev-a"));
        SessionGate.Session session = gate.open(player, "rev-a", false);
        assertSame(session, gate.get(player));
        assertEquals(ALLOW, gate.authorize(player, session.id(), "rev-a", "rev-a"));
        assertEquals(WRONG_SESSION, gate.authorize(player, "incorrect", "rev-a", "rev-a"));
        assertEquals(STALE, gate.authorize(player, session.id(), "rev-b", "rev-a"));
        assertEquals(STALE, gate.authorize(player, session.id(), "rev-a", "rev-b"));
        assertEquals(STALE, gate.authorize(player, session.id(), "rev-b", "rev-b"));
    }

    @Test void anotherPlayerCannotReuseNonceEvenForTheSameRoster() {
        SessionGate gate = new SessionGate();
        UUID owner = UUID.randomUUID(), stranger = UUID.randomUUID();
        SessionGate.Session ownerSession = gate.open(owner, "revision", false);
        assertEquals(NO_SESSION, gate.authorize(stranger, ownerSession.id(), "revision", "revision"));
        SessionGate.Session strangerSession = gate.open(stranger, "revision", false);
        assertNotEquals(ownerSession.id(), strangerSession.id());
        assertEquals(WRONG_SESSION, gate.authorize(stranger, ownerSession.id(), "revision", "revision"));
        assertEquals(ALLOW, gate.authorize(owner, ownerSession.id(), "revision", "revision"));
    }

    @Test void previewSessionCannotAuthorizeAnyGrant() {
        SessionGate gate = new SessionGate();
        UUID admin = UUID.randomUUID();
        SessionGate.Session preview = gate.open(admin, "candidate-revision", true);
        assertTrue(preview.preview());
        assertEquals(PREVIEW_ONLY, gate.authorize(admin, preview.id(), "candidate-revision", "candidate-revision"));
        assertEquals(PREVIEW_ONLY, gate.authorize(admin, preview.id(), "candidate-revision", "active-revision"));
    }

    @Test void expiryRejectsExactlyAtTenMinuteBoundary() {
        MutableClock clock = new MutableClock(1_000);
        SessionGate gate = new SessionGate(clock);
        UUID player = UUID.randomUUID();
        SessionGate.Session session = gate.open(player, "revision", false);
        assertEquals(601_000, session.expiresAt());
        clock.advance(599_999);
        assertEquals(ALLOW, gate.authorize(player, session.id(), "revision", "revision"));
        clock.advance(1);
        assertEquals(EXPIRED, gate.authorize(player, session.id(), "revision", "revision"));
        clock.advance(1);
        assertEquals(EXPIRED, gate.authorize(player, session.id(), "revision", "revision"));
    }

    @Test void disconnectAndReconnectInvalidatePreviouslyIssuedNonce() {
        SessionGate gate = new SessionGate();
        UUID player = UUID.randomUUID();
        SessionGate.Session old = gate.open(player, "revision", false);
        gate.close(player);
        assertNull(gate.get(player));
        assertEquals(NO_SESSION, gate.authorize(player, old.id(), "revision", "revision"));
        SessionGate.Session reconnected = gate.open(player, "revision", false);
        assertNotEquals(old.id(), reconnected.id());
        assertEquals(WRONG_SESSION, gate.authorize(player, old.id(), "revision", "revision"));
        assertEquals(ALLOW, gate.authorize(player, reconnected.id(), "revision", "revision"));
    }

    @Test void reopeningScreenReplacesOldNonceAndPreviewReplacesGrantSession() {
        SessionGate gate = new SessionGate();
        UUID player = UUID.randomUUID();
        SessionGate.Session first = gate.open(player, "revision", false);
        SessionGate.Session reopened = gate.open(player, "revision", false);
        assertEquals(WRONG_SESSION, gate.authorize(player, first.id(), "revision", "revision"));
        assertEquals(ALLOW, gate.authorize(player, reopened.id(), "revision", "revision"));
        SessionGate.Session preview = gate.open(player, "revision", true);
        assertEquals(WRONG_SESSION, gate.authorize(player, reopened.id(), "revision", "revision"));
        assertEquals(PREVIEW_ONLY, gate.authorize(player, preview.id(), "revision", "revision"));
    }

    @Test void clearingSessionsRevokesEveryOutstandingScreen() {
        SessionGate gate = new SessionGate();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        SessionGate.Session a = gate.open(first, "revision", false);
        SessionGate.Session b = gate.open(second, "revision", true);
        gate.clear();
        assertEquals(NO_SESSION, gate.authorize(first, a.id(), "revision", "revision"));
        assertEquals(NO_SESSION, gate.authorize(second, b.id(), "revision", "revision"));
        assertNull(gate.get(first));
        assertNull(gate.get(second));
    }

    @Test void processRestartRetainsNoReusableSessionTokens() {
        UUID player = UUID.randomUUID();
        SessionGate.Session old = new SessionGate().open(player, "revision", false);
        SessionGate newProcess = new SessionGate();
        assertEquals(NO_SESSION, newProcess.authorize(player, old.id(), "revision", "revision"));
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong now;
        private final ZoneId zone;
        private MutableClock(long initial) { this(new AtomicLong(initial), ZoneOffset.UTC); }
        private MutableClock(AtomicLong now, ZoneId zone) { this.now = now; this.zone = zone; }
        void advance(long millis) { now.addAndGet(millis); }
        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(now, zone); }
        @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        @Override public long millis() { return now.get(); }
    }
}
