package com.av.pixel.apple;

import com.av.pixel.credits.MoneyBench.TestClock;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpMethod.POST;

/** With a key made here. Apple is never asked. */
class AppleSignInTest {

    private static final KeyPair PAIR = pair();
    private static final String BODY = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(PAIR.getPrivate().getEncoded());
    private static final String PEM = "-----BEGIN PRIVATE KEY-----\n" + BODY + "\n-----END PRIVATE KEY-----\n";

    private final RestTemplate rest = new RestTemplate();
    private final MockRestServiceServer apple = MockRestServiceServer.createServer(rest);
    private final TestClock clock = new TestClock();
    private final AppleSignIn signIn = new AppleSignIn(rest, new AppleKey("TEAM", "KEY1", PEM), "our.app", clock);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private static KeyPair pair () {
        try {
            KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
            keys.initialize(new ECGenParameterSpec("secp256r1"));
            return keys.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @BeforeEach
    void setUp () {
        logs.start();
        ((Logger) LoggerFactory.getLogger(AppleSignIn.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger(AppleSignIn.class)).detachAppender(logs);
    }

    private static Jws<Claims> read (String token) {
        return Jwts.parser().verifyWith(PAIR.getPublic()).build().parseSignedClaims(token);
    }

    private static JsonNode part (String token, int part) throws Exception {
        return new ObjectMapper().readTree(Base64.getUrlDecoder().decode(token.split("\\.")[part]));
    }

    @Test
    void theKeySignsAsAppleWantsIt () throws Exception {
        String token = new AppleKey("TEAM", "KEY1", PEM).token("our.app", "https://appleid.apple.com", Duration.ofMinutes(5));
        read(token);
        assertEquals("ES256 KEY1", part(token, 0).path("alg").asText() + " " + part(token, 0).path("kid").asText());
        JsonNode claims = part(token, 1);
        assertEquals("TEAM our.app", claims.path("iss").asText() + " " + claims.path("sub").asText());
        assertTrue(claims.path("aud").isTextual(), "Apple wants a text, not a list");
        assertEquals("https://appleid.apple.com", claims.path("aud").asText());
        assertEquals(300, claims.path("exp").asLong() - claims.path("iat").asLong());

        JsonNode small = part(new AppleKey("TEAM", "KEY1", PEM).token(null, null, Duration.ofMinutes(5)), 1);
        assertFalse(small.has("sub") || small.has("aud"));
        assertFalse(part(new AppleKey("TEAM", "KEY1", PEM).token(null, null, null), 1).has("exp"));
    }

    @Test
    void theKeyCanStandInOneLineAndNeverShows () {
        read(new AppleKey("TEAM", "KEY1", PEM.replace("\n", "\\n")).token(null, null, Duration.ofMinutes(5)));
        String first = BODY.substring(0, 20);
        assertFalse(new AppleKey("TEAM", "KEY1", PEM).toString().contains(first));
        IllegalStateException broken = assertThrows(IllegalStateException.class, () -> new AppleKey("TEAM", "KEY1", first).token(null, null, Duration.ofMinutes(5)));
        assertFalse(broken.getMessage().contains(first));
        assertNull(broken.getCause());
        assertTrue(new AppleKey("TEAM", "KEY1", PEM).isReadable());
        assertFalse(new AppleKey("TEAM", "KEY1", first).isReadable());
        for (AppleKey key : List.of(new AppleKey("", "KEY1", PEM), new AppleKey("TEAM", null, PEM), new AppleKey("TEAM", "KEY1", " "))) {
            assertFalse(key.isThere());
        }
    }

    @Test
    void aCodeBecomesATokenThatIsRevoked () {
        apple.expect(requestTo("https://appleid.apple.com/auth/token")).andExpect(method(POST))
                .andExpect(request -> sent(request, Map.of("code", "c+1", "grant_type", "authorization_code")))
                .andRespond(withSuccess("{\"access_token\":\"a\",\"refresh_token\":\"r/1\"}", MediaType.APPLICATION_JSON));
        apple.expect(requestTo("https://appleid.apple.com/auth/revoke")).andExpect(method(POST))
                .andExpect(request -> sent(request, Map.of("token", "r/1", "token_type_hint", "refresh_token")))
                .andRespond(withSuccess());
        assertEquals("r/1", signIn.exchange("c+1"));
        assertTrue(signIn.revoke("r/1"));
        apple.verify();
        assertTrue(logs.list.isEmpty());
    }

    private static void sent (ClientHttpRequest request, Map<String, String> expected) {
        String body = ((MockClientHttpRequest) request).getBodyAsString(StandardCharsets.UTF_8);
        Map<String, String> form = UriComponentsBuilder.newInstance().query(body).build().getQueryParams().toSingleValueMap();
        expected.forEach((key, value) -> assertEquals(value, URLDecoder.decode(form.get(key), StandardCharsets.UTF_8), key));
        assertEquals("our.app", form.get("client_id"));
        assertEquals("our.app", read(form.get("client_secret")).getPayload().getSubject());
        assertTrue(request.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED));
    }

    @Test
    void whenAppleSaysNoNothingOfItIsWrittenDown () {
        apple.expect(requestTo("https://appleid.apple.com/auth/token")).andRespond(withBadRequest().body("{\"error\":\"secret-answer\"}"));
        apple.expect(requestTo("https://appleid.apple.com/auth/token")).andRespond(withSuccess("{\"access_token\":\"secret-answer\"}", MediaType.APPLICATION_JSON));
        apple.expect(requestTo("https://appleid.apple.com/auth/revoke")).andRespond(withServerError());
        assertNull(signIn.exchange("secret-code"));
        assertNull(signIn.exchange("secret-code"));
        assertFalse(signIn.revoke("secret-token"));
        assertEquals(4, logs.list.size());
        assertTrue(logs.list.stream().noneMatch(line -> line.getFormattedMessage().contains("secret")));
    }

    @Test
    void withoutSettingsWeAreToldOnceADay () {
        AppleSignIn without = new AppleSignIn(rest, new AppleKey("", "", ""), "our.app", clock);
        assertNull(without.exchange("c"));
        assertNull(without.exchange("c"));
        assertFalse(without.revoke("r"));
        assertEquals(1, logs.list.size());
        assertTrue(logs.list.getFirst().getFormattedMessage().startsWith("[CRITICAL]"));
        clock.move(Duration.ofDays(1));
        without.exchange("c");
        assertEquals(2, logs.list.size());
    }
}
