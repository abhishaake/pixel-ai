package com.av.pixel.engines;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FalSignatureTest {

    private static final byte[] BODY = "{\"request_id\":\"r1\"}".getBytes(StandardCharsets.UTF_8);
    private static final String ID = "X-Fal-Webhook-Request-Id";
    private static final String USER = "X-Fal-Webhook-User-Id";
    private static final String TIME = "X-Fal-Webhook-Timestamp";
    private static final String SIGNATURE = "X-Fal-Webhook-Signature";

    private static class HandClock extends Clock {
        private Instant now = Instant.parse("2026-12-28T10:00:00Z");

        void pass (Duration time) {
            now = now.plus(time);
        }

        @Override
        public Instant instant () {
            return now;
        }

        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }
    }

    private final HandClock clock = new HandClock();
    private FakeFal fal;
    private FalSignature signature;

    @BeforeEach
    void setUp () throws IOException {
        fal = new FakeFal();
        fal.clock = clock;
        signature = new FalSignature(fal.keysUrl(), "fake-user", fal.url(), clock);
    }

    @AfterEach
    void tearDown () {
        fal.close();
    }

    @Test
    void believesAMessageOfFal () {
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
    }

    @Test
    void refusesEveryChangeAndEveryMissingHeader () {
        Map<String, String> good = fal.sign("r1", BODY);
        assertTrue(isGood(good, BODY));
        assertFalse(isGood(good, "{\"request_id\":\"r2\"}".getBytes(StandardCharsets.UTF_8)));
        for (String header : List.of(ID, USER, TIME, SIGNATURE)) {
            assertFalse(isGood(with(good, header, null), BODY), header);
        }
        assertFalse(isGood(with(good, ID, "r2"), BODY));
        assertFalse(isGood(with(good, TIME, String.valueOf(Long.parseLong(good.get(TIME)) + 1)), BODY));
        for (String bad : List.of("", "zz".repeat(64), "00".repeat(64), "00".repeat(63), good.get(SIGNATURE) + "00")) {
            assertFalse(isGood(with(good, SIGNATURE, bad), BODY), bad);
        }
        for (String time : List.of("", "now", "-1", "9".repeat(30))) {
            assertFalse(isGood(with(good, TIME, time), BODY), time);
        }
    }

    @Test
    void refusesMessagesForAnotherCustomer () {
        fal.userId = "somebody-else";
        assertFalse(isGood(fal.sign("r1", BODY), BODY));
        assertTrue(good(new FalSignature(fal.keysUrl(), " ", fal.url(), clock), fal.sign("r1", BODY), BODY), "not compared when we have no user id");
    }

    @Test
    void refusesOldMessagesAndMessagesFromTheFuture () {
        Map<String, String> message = fal.sign("r1", BODY);
        clock.pass(Duration.ofSeconds(300));
        assertTrue(isGood(message, BODY));
        clock.pass(Duration.ofSeconds(1));
        assertFalse(isGood(message, BODY));
        clock.pass(Duration.ofSeconds(-602));
        assertFalse(isGood(message, BODY));
    }

    @Test
    void keepsTheKeysForADay () {
        isGood(fal.sign("r1", BODY), BODY);
        clock.pass(Duration.ofHours(23));
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
        assertEquals(1, fal.requests().size());
        clock.pass(Duration.ofHours(1));
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
        assertEquals(2, fal.requests().size());
    }

    @Test
    void doesNotTrustKeysThatAreOlderThanADay () {
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
        fal.close();
        clock.pass(Duration.ofHours(23));
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
        clock.pass(Duration.ofHours(1));
        assertFalse(isGood(fal.sign("r1", BODY), BODY));
    }

    @Test
    void asksForNewKeysAtMostOnceAMinute () throws IOException {
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
        try (FakeFal other = new FakeFal()) {
            other.clock = clock;
            for (int i = 0; i < 5; i++) {
                assertFalse(isGood(other.sign("r1", BODY), BODY));
            }
            assertEquals(1, fal.requests().size());
            clock.pass(Duration.ofSeconds(60));
            for (int i = 0; i < 5; i++) {
                assertFalse(isGood(other.sign("r1", BODY), BODY));
            }
            assertEquals(2, fal.requests().size());
            assertTrue(isGood(fal.sign("r1", BODY), BODY), "wrong messages do not disturb good ones");
        }
    }

    @Test
    void refusesWhileThereAreNoKeysAndRecovers () {
        fal.down = true;
        assertFalse(isGood(fal.sign("r1", BODY), BODY));
        fal.down = false;
        assertFalse(isGood(fal.sign("r1", BODY), BODY), "not asked again straight away");
        assertEquals(1, fal.requests().size());
        clock.pass(Duration.ofMinutes(1));
        assertTrue(isGood(fal.sign("r1", BODY), BODY));
    }

    @Test
    void keysComeOnlyOverHttpsUnlessTheQueueIsAStandIn () {
        new FalSignature("https://rest.fal.ai/.well-known/jwks.json", "", "https://queue.fal.run", clock);
        for (String bad : new String[]{fal.keysUrl(), "http://rest.fal.ai/keys", "", null}) {
            assertThrows(IllegalArgumentException.class, () -> new FalSignature(bad, "", "https://queue.fal.run", clock), bad);
        }
    }

    private boolean isGood (Map<String, String> headers, byte[] body) {
        return good(signature, headers, body);
    }

    private static boolean good (FalSignature signature, Map<String, String> headers, byte[] body) {
        return signature.isGood(headers.get(ID), headers.get(USER), headers.get(TIME), headers.get(SIGNATURE), body);
    }

    private static Map<String, String> with (Map<String, String> headers, String name, String value) {
        Map<String, String> changed = new HashMap<>(headers);
        changed.put(name, value);
        return changed;
    }
}
