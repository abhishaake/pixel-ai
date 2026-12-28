package com.av.pixel.auth.admin;

import com.av.pixel.exception.Error;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.JWKSetCacheRefreshEvaluator;
import com.nimbusds.jose.jwk.source.JWKSetSource;
import com.nimbusds.jose.jwk.source.JWKSetUnavailableException;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.av.pixel.auth.admin.AdminPageTest.GOOGLE;
import static com.av.pixel.auth.admin.AdminPageTest.LOCAL;
import static com.av.pixel.auth.admin.AdminPageTest.page;
import static com.av.pixel.auth.admin.GoogleStandIn.token;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminGoogleTest {

    private static final String NONCE = "abc";

    private AdminGoogle google;
    private int caller;

    @BeforeEach
    void setUp () {
        google = new AdminGoogle(page(GOOGLE), GoogleStandIn.keys(), Clock.systemUTC());
    }

    private void refused (String token, String nonce) {
        Error error = assertThrows(Error.class, () -> google.check(token, nonce, "caller-" + caller++));
        assertEquals(HttpStatus.FORBIDDEN, error.getHttpStatus());
    }

    private void refused (Consumer<JWTClaimsSet.Builder> change) throws Exception {
        refused(token(NONCE, change), NONCE);
    }

    @Test
    void letsInWhoIsOnTheList () throws Exception {
        assertEquals("owner@gmail.com", google.check(token(NONCE, c -> { }), NONCE, "a"));
        assertEquals("owner@gmail.com", google.check(token(NONCE, c -> c.issuer("accounts.google.com")), NONCE, "a"));
        assertEquals("second@example.com", google.check(token(NONCE, c -> c.claim("email", "second@example.com").claim("hd", "example.com")), NONCE, "a"));
    }

    @Test
    void refusesEverythingElse () throws Exception {
        refused(token(GoogleStandIn.STRANGER, NONCE, c -> { }), NONCE);
        refused(c -> c.audience("app-one"));
        refused(c -> c.audience(List.of("page-client", "app-one")));
        refused(c -> c.issuer("https://accounts.example.com"));
        refused(c -> c.expirationTime(new Date(System.currentTimeMillis() - 600_000)));
        refused(c -> c.expirationTime(null));
        refused(c -> c.claim("email_verified", false));
        refused(c -> c.claim("email_verified", null));
        refused(c -> c.claim("email", null));
        refused(c -> c.claim("email", "other@gmail.com"));
        refused(c -> c.claim("nonce", null));
        refused(token("other", c -> { }), NONCE);
        refused(token(NONCE, c -> { }), null);
        refused("not a token", NONCE);
        refused((String) null, NONCE);
    }

    /** The company of the address could have given it to somebody else since. */
    @Test
    void anAddressThatGoogleDoesNotRunProvesNothing () throws Exception {
        refused(c -> c.claim("email", "second@example.com"));
        refused(c -> c.claim("email", "second@example.com").claim("hd", ""));
        refused(c -> c.claim("email", "owner@gmail.com.example.com"));
    }

    @Test
    void googleOpensNothingWithLocalSignInOrWhileThePageIsOff () throws Exception {
        String token = token(NONCE, c -> { });
        google = new AdminGoogle(page(LOCAL, GOOGLE[0], GOOGLE[1], GOOGLE[2]), GoogleStandIn.keys(), Clock.systemUTC());
        refused(token, NONCE);
        google = new AdminGoogle(page(GOOGLE, "admin.page-url="), GoogleStandIn.keys(), Clock.systemUTC());
        refused(token, NONCE);
        google = new AdminGoogle(page(new String[0]), GoogleStandIn.keys(), Clock.systemUTC());
        refused(token, NONCE);
    }

    @Test
    void tenWrongTriesAnHour () throws Exception {
        AtomicInteger asked = new AtomicInteger();
        MovingClock clock = new MovingClock();
        var keys = GoogleStandIn.keys();
        google = new AdminGoogle(page(GOOGLE), (selector, context) -> {
            asked.incrementAndGet();
            return keys.get(selector, context);
        }, clock);
        String good = token(NONCE, c -> { }), bad = token(NONCE, c -> c.audience("app-one"));
        for (int i = 0; i < 20; i++) {
            google.check(good, NONCE, "a");
        }
        List<Callable<HttpStatus>> calls = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            calls.add(() -> assertThrows(Error.class, () -> google.check(bad, NONCE, "a")).getHttpStatus());
        }
        asked.set(0);
        try (var threads = Executors.newFixedThreadPool(8)) {
            int refused = 0;
            for (var answer : threads.invokeAll(calls)) {
                refused += answer.get() == HttpStatus.FORBIDDEN ? 1 : 0;
            }
            assertEquals(10, refused);
        }
        assertEquals(10, asked.get(), "after that Google's keys are not asked any more");
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, assertThrows(Error.class, () -> google.check(good, NONCE, "a")).getHttpStatus());
        google.check(good, NONCE, "b");
        clock.add(Duration.ofMinutes(61));
        google.check(good, NONCE, "a");
    }

    /** The real source of the keys speaks of an error too when it has them and none has this name. */
    @Test
    void aMadeUpNameOfAKeyIsAWrongTry () throws Exception {
        RSAKey unknown = new RSAKeyGenerator(2048).keyID("nobody").generate();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("nobody").build(), new JWTClaimsSet.Builder().subject("1").build());
        jwt.sign(new RSASSASigner(unknown));
        AtomicInteger asked = new AtomicInteger();
        var keys = JWKSourceBuilder.create((JWKSetSource<SecurityContext>) new JWKSetSource<SecurityContext>() {
            @Override
            public JWKSet getJWKSet (JWKSetCacheRefreshEvaluator refresh, long time, SecurityContext context) {
                asked.incrementAndGet();
                return new JWKSet(GoogleStandIn.KEY.toPublicJWK());
            }

            @Override
            public void close () {
            }
        }).retrying(true).outageTolerant(true).build();
        google = new AdminGoogle(page(GOOGLE), keys, Clock.systemUTC());
        for (int i = 0; i < 10; i++) {
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(Error.class, () -> google.check(jwt.serialize(), NONCE, "a")).getHttpStatus(), "try " + i);
        }
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, assertThrows(Error.class, () -> google.check(jwt.serialize(), NONCE, "a")).getHttpStatus());
        assertTrue(asked.get() > 0);
        assertEquals("owner@gmail.com", google.check(token(NONCE, c -> { }), NONCE, "b"));
    }

    @Test
    void anOutageIsNobodysFault () throws Exception {
        google = new AdminGoogle(page(GOOGLE), (selector, context) -> {
            throw new JWKSetUnavailableException("down");
        }, Clock.systemUTC());
        String token = token(NONCE, c -> { });
        for (int i = 0; i < 12; i++) {
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(Error.class, () -> google.check(token, NONCE, "a")).getHttpStatus());
        }
    }
}
