package com.av.pixel.auth.identity;

import com.av.pixel.exception.Error;
import com.av.pixel.helper.UserTokenHelper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSetUnavailableException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class IdentityVerifierTest {

    private static final String NONCE = "n1";

    private static RSAKey providerKey;
    private static RSAKey strangerKey;

    private MockRestServiceServer google;
    private IdentityVerifier verifier;

    @BeforeAll
    static void keys () throws Exception {
        providerKey = new RSAKeyGenerator(2048).keyID("k1").generate();
        strangerKey = new RSAKeyGenerator(2048).keyID("k1").generate();
    }

    @BeforeEach
    void setUp () {
        RestTemplate restTemplate = new RestTemplate();
        google = MockRestServiceServer.createServer(restTemplate);
        ImmutableJWKSet<SecurityContext> keys = new ImmutableJWKSet<>(new JWKSet(providerKey.toPublicJWK()));
        verifier = new IdentityVerifier(restTemplate, "our.app", List.of("our-client"), "123", keys, keys);
    }

    @Test
    void acceptsAppleProofForOurApp () throws Exception {
        VerifiedIdentity identity = verifier.verifyApple(apple(providerKey, c -> { }), NONCE);
        assertEquals(new VerifiedIdentity(VerifiedIdentity.Provider.APPLE, "person-1", "a@b.com", null), identity);
    }

    @Test
    void refusesFalseAppleProof () throws Exception {
        refused(apple(strangerKey, c -> { }));
        refused(apple(providerKey, c -> c.audience("another.app")));
        refused(apple(providerKey, c -> c.issuer("https://example.com")));
        refused(apple(providerKey, c -> c.expirationTime(new Date(System.currentTimeMillis() - 600_000))));
        refused(apple(providerKey, c -> c.subject(null)));
        refused(new PlainJWT(claims(c -> { })).serialize());
        refused("not a token");
        refused(null);
    }

    @Test
    void checksTheNonce () throws Exception {
        String token = apple(providerKey, c -> { });
        assertEquals("person-1", verifier.verifyApple(token, NONCE).subject());
        assertThrows(Error.class, () -> verifier.verifyApple(token, "n2"));
        assertThrows(Error.class, () -> verifier.verifyApple(token, null));
        // What stands in a copied token can be read by everybody
        assertThrows(Error.class, () -> verifier.verifyApple(token, UserTokenHelper.hash(NONCE)));
        String without = apple(providerKey, c -> c.claim("nonce", null));
        assertThrows(Error.class, () -> verifier.verifyApple(without, NONCE));
        assertThrows(Error.class, () -> verifier.verifyApple(without, null));
    }

    @Test
    void ignoresAnEmailTheProviderDidNotCheck () throws Exception {
        assertNull(verifier.verifyApple(apple(providerKey, c -> c.claim("email_verified", false)), NONCE).email());
        assertNull(verifier.verifyApple(apple(providerKey, c -> c.claim("email_verified", null)), NONCE).email());
    }

    @Test
    void anAppleTokenIsNotAGoogleToken () throws Exception {
        String token = apple(providerKey, c -> c.audience("our-client"));
        assertThrows(Error.class, () -> verifier.verifyGoogle(token, null));
        String good = apple(providerKey, c -> c.audience("our-client").issuer("https://accounts.google.com"));
        assertEquals(VerifiedIdentity.Provider.GOOGLE, verifier.verifyGoogle(good, null).provider());
    }

    /** The app cannot give Google one. If a later app can, it counts. */
    @Test
    void googleMayComeWithoutANonceButNotWithAWrongOne () throws Exception {
        String token = apple(providerKey, c -> c.audience("our-client").issuer("https://accounts.google.com"));
        assertEquals("person-1", verifier.verifyGoogle(token, NONCE).subject());
        assertThrows(Error.class, () -> verifier.verifyGoogle(token, "n2"));
    }

    @Test
    void acceptsAnOldGoogleTokenOnlyFromOurProject () {
        googleSays("{\"aud\":\"123-abc.apps\",\"sub\":\"g1\",\"email\":\"A@B.com\",\"email_verified\":\"true\"}");
        assertEquals("a@b.com", verifier.verifyGoogleAccessToken("t").email());

        google.reset();
        googleSays("{\"aud\":\"999-abc.apps\",\"sub\":\"g1\",\"email\":\"a@b.com\",\"email_verified\":\"true\"}");
        assertThrows(Error.class, () -> verifier.verifyGoogleAccessToken("t"));

        google.reset();
        googleSays("{\"aud\":\"123-abc.apps\",\"sub\":\"g1\",\"email\":\"a@b.com\",\"email_verified\":\"false\"}");
        assertThrows(Error.class, () -> verifier.verifyGoogleAccessToken("t"));
    }

    @Test
    void tellsAWrongTokenFromAGoogleOutage () {
        google.expect(requestTo("https://oauth2.googleapis.com/tokeninfo")).andRespond(withBadRequest());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(Error.class, () -> verifier.verifyGoogleAccessToken("t")).getHttpStatus());
        google.reset();
        google.expect(requestTo("https://oauth2.googleapis.com/tokeninfo")).andRespond(withServerError());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(Error.class, () -> verifier.verifyGoogleAccessToken("t")).getHttpStatus());
    }

    @Test
    void anOutageAtAppleDoesNotTellPeopleToUpdate () throws Exception {
        JWKSource<SecurityContext> down = (selector, context) -> {
            throw new JWKSetUnavailableException("down");
        };
        IdentityVerifier broken = new IdentityVerifier(new RestTemplate(), "our.app", List.of("c"), "1", down, down);
        String token = apple(providerKey, c -> { });
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(Error.class, () -> broken.verifyApple(token, NONCE)).getHttpStatus());
    }

    private void googleSays (String json) {
        google.expect(requestTo("https://oauth2.googleapis.com/tokeninfo")).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void refused (String token) {
        Error error = assertThrows(Error.class, () -> verifier.verifyApple(token, NONCE));
        assertEquals(HttpStatus.FORBIDDEN, error.getHttpStatus());
    }

    private static JWTClaimsSet claims (Consumer<JWTClaimsSet.Builder> change) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer("https://appleid.apple.com").audience("our.app").subject("person-1")
                .issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis() + 600_000))
                .claim("email", "A@b.com").claim("email_verified", "true").claim("nonce", UserTokenHelper.hash(NONCE));
        change.accept(claims);
        return claims.build();
    }

    private static String apple (RSAKey key, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), claims(change));
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
