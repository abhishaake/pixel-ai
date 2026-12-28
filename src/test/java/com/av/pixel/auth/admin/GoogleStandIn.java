package com.av.pixel.auth.admin;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.util.Date;
import java.util.function.Consumer;

/** Signs tokens like Google, with a key of its own. */
final class GoogleStandIn {

    static final RSAKey KEY = key();
    static final RSAKey STRANGER = key();

    private GoogleStandIn () {
    }

    private static RSAKey key () {
        try {
            return new RSAKeyGenerator(2048).keyID("k1").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static JWKSource<SecurityContext> keys () {
        return new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK()));
    }

    static String token (String nonce, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        return token(KEY, nonce, change);
    }

    static String token (RSAKey key, String nonce, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer("https://accounts.google.com").audience("page-client").subject("1")
                .issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis() + 600_000))
                .claim("email", "Owner@gmail.com").claim("email_verified", true).claim("nonce", nonce);
        change.accept(claims);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
