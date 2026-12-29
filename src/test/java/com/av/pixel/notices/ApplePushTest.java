package com.av.pixel.notices;

import com.av.pixel.apple.AppleKey;
import com.av.pixel.credits.MoneyBench.TestClock;
import com.av.pixel.notices.ApplePush.Letter;
import com.av.pixel.notices.ApplePush.Verdict;
import com.av.pixel.notices.NoticeBench.Apple;
import com.av.pixel.notices.NoticeBench.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplePushTest {

    private static final Letter LETTER = new Letter(ApplePush.ALERT, 10, Duration.ofHours(24), "c", Map.of("aps", Map.of()));

    private final Apple apple = new Apple();
    private final TestClock clock = new TestClock();
    private final ApplePush push = NoticeBench.push(apple, clock);

    @AfterEach
    void tearDown () {
        apple.close();
    }

    private Verdict send () {
        return push.send(NoticeBench.phone("phone"), false, LETTER, null).verdict();
    }

    /** What we said last about who we are */
    private String token () {
        return apple.got.getLast().header("authorization").substring("bearer ".length());
    }

    private static JsonNode part (String token, int part) throws IOException {
        return new ObjectMapper().readTree(Base64.getUrlDecoder().decode(token.split("\\.")[part]));
    }

    @Test
    void ourTokenIsAsAppleWantsIt () throws IOException {
        assertEquals(Verdict.TAKEN, send());
        String token = token();
        Jwts.parser().verifyWith(NoticeBench.KEYS.getPublic()).build().parseSignedClaims(token);
        assertEquals("ES256 KEYID", part(token, 0).path("alg").asText() + " " + part(token, 0).path("kid").asText());
        JsonNode claims = part(token, 1);
        assertEquals("TEAM", claims.path("iss").asText());
        assertEquals(Instant.now().getEpochSecond(), claims.path("iat").asLong(), 60);
        assertEquals(2, claims.size(), "no exp and nothing else: " + claims);
    }

    @Test
    void theSameTokenServesForFortyMinutes () {
        send();
        String first = token();
        clock.move(Duration.ofMinutes(39));
        send();
        assertEquals(first, token());
        clock.move(Duration.ofMinutes(1));
        send();
        assertNotEquals(first, token());
    }

    @Test
    void aRefusedTokenIsReplacedOnceInTwentyMinutes () {
        send();
        String first = token();
        apple.answers = request -> Reply.no(403, "ExpiredProviderToken");
        clock.move(Duration.ofMinutes(19));
        assertEquals(Verdict.OUR_KEY, send());
        assertEquals("ExpiredProviderToken", push.lastProblem());
        send();
        assertEquals(first, token(), "Apple does not want a new one yet");
        clock.move(Duration.ofMinutes(1));
        send();
        assertEquals(first, token());
        apple.answers = request -> Reply.OK;
        assertEquals(Verdict.TAKEN, send());
        assertNotEquals(first, token());
        assertNull(push.lastProblem());
    }

    @Test
    void whereItGoes () {
        ApplePush real = new ApplePush(NoticeBench.key(), NoticeBench.TOPIC, " ", Clock.systemUTC());
        assertEquals(List.of("https://api.push.apple.com", "https://api.sandbox.push.apple.com"), List.of(real.address(false), real.address(true)));
        assertEquals(apple.address(), push.address(true));
        push.send(NoticeBench.phone("phone"), false, new Letter(ApplePush.LIVE_ACTIVITY, 5, Duration.ofMinutes(10), null, Map.of()), null);
        assertEquals("our.app.push-type.liveactivity", apple.got.getLast().header("apns-topic"));
        assertFalse(apple.got.getLast().headers().containsKey("apns-collapse-id") || apple.got.getLast().headers().containsKey("apns-id"));
    }

    @Test
    void withoutAKeyThatWorksItIsOff () {
        assertTrue(push.isOn());
        assertFalse(NoticeBench.withoutKey().isOn());
        ApplePush broken = assertDoesNotThrow(() -> new ApplePush(new AppleKey("TEAM", "KEYID", "no key"), NoticeBench.TOPIC, "", clock));
        assertFalse(broken.isOn());
    }

    @Test
    void whenNobodyIsThere () {
        apple.close();
        assertEquals(Verdict.NO_ANSWER, send());
        assertEquals("NoAnswer", push.lastProblem());
    }
}
