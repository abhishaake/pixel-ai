package com.av.pixel.apple;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import org.apache.commons.lang3.StringUtils;

import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

/**
 * A key from Apple's developer pages, with which our server says who it is.
 *
 * @param pem the text of the .p8 file. In a setting its line ends may be written as \n
 */
public record AppleKey (String team, String keyId, String pem) {

    public boolean isThere () {
        return StringUtils.isNoneBlank(team, keyId, pem);
    }

    /** False when the text is no key, so nothing could be signed with it. */
    public boolean isReadable () {
        try {
            privateKey();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /** @param subject and audience and lasts are left out when null */
    public String token (String subject, String audience, Duration lasts) {
        Instant now = Instant.now();
        JwtBuilder token = Jwts.builder().header().keyId(keyId).and()
                .issuer(team).issuedAt(Date.from(now));
        if (lasts != null) {
            token.expiration(Date.from(now.plus(lasts)));
        }
        if (subject != null) {
            token.subject(subject);
        }
        if (audience != null) {
            // Apple wants a text here. add() would write a list
            token.audience().single(audience);
        }
        return token.signWith(privateKey(), Jwts.SIG.ES256).compact();
    }

    private PrivateKey privateKey () {
        try {
            String body = pem.replaceAll("-----[A-Z ]+-----", "").replace("\\n", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        } catch (Exception e) {
            throw new IllegalStateException("The Apple key " + keyId + " cannot be read");
        }
    }

    @Override
    public String toString () {
        return "AppleKey[" + keyId + "]";
    }
}
