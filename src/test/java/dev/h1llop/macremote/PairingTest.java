package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class PairingTest {
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-12T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(long seconds) { now = now.plusSeconds(seconds); }
    }
    @Test void exchangesSixDigitsForTokenOnlyOnce() {
        var pairing = new Pairing("private-token");
        String code = pairing.current().value();
        assertTrue(code.matches("[0-9]{6}"));
        assertEquals("private-token",pairing.connect(code));
        assertEquals(410,assertThrows(Pairing.Rejected.class,() -> pairing.connect(code)).status);
    }
    @Test void expiresAfterTenMinutes() {
        var clock = new TestClock(); var pairing = new Pairing("token",clock);
        String code = pairing.current().value(); clock.advance(600);
        assertEquals(410,assertThrows(Pairing.Rejected.class,() -> pairing.connect(code)).status);
    }
    @Test void locksAllPairingAttemptsAndRefreshDoesNotBypassCooldown() {
        var clock = new TestClock(); var pairing = new Pairing("token",clock);
        String code = pairing.current().value();
        for (int i=0;i<4;i++) assertEquals(400,assertThrows(Pairing.Rejected.class,() -> pairing.connect("wrong")).status);
        assertEquals(429,assertThrows(Pairing.Rejected.class,() -> pairing.connect("wrong")).status);
        assertEquals(429,assertThrows(Pairing.Rejected.class,() -> pairing.connect(code)).status);
        String next = pairing.renew().value();
        assertEquals(429,assertThrows(Pairing.Rejected.class,() -> pairing.connect(next)).status);
        clock.advance(60); assertEquals("token",pairing.connect(next));
    }
}
