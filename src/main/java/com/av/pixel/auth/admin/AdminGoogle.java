package com.av.pixel.auth.admin;

import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.exception.Error;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.jwk.source.RateLimitReachedException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.MalformedURLException;
import java.net.URI;
import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks Google's proof for the admin page. Stricter than {@link IdentityVerifier}, and with a client id of its own, so
 * a token that was made for the app opens nothing here.
 */
@Component
@Slf4j
public class AdminGoogle {

    static final int MOST_TRIES = 10;
    static final long WINDOW_MS = 60 * 60 * 1000L;
    private static final Set<String> ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    private static final String KEYS = "https://www.googleapis.com/oauth2/v3/certs";

    private final AdminPage page;
    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
    private final Clock clock;
    private final Map<String, Integer> tries = new HashMap<>();
    private long windowStart;

    @Autowired
    public AdminGoogle (AdminPage page) throws MalformedURLException {
        this(page, JWKSourceBuilder.create(URI.create(KEYS).toURL(), new DefaultResourceRetriever(3000, 5000, 100 * 1024))
                .retrying(true).outageTolerant(true).build(), Clock.systemUTC());
    }

    AdminGoogle (AdminPage page, JWKSource<SecurityContext> keys, Clock clock) {
        this.page = page;
        this.clock = clock;
        this.windowStart = clock.millis();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(new HashSet<>(Set.of(page.clientId())), null,
                new HashSet<>(Set.of("iss", "sub", "exp", "iat")), null));
    }

    /**
     * @param nonce   what this browser was given before, see {@link AdminSessions#start}
     * @param address where the request comes from, for the limit of wrong tries
     * @return the email, which is on the list
     */
    public String check (String idToken, String nonce, String address) {
        startTry(address);
        String email;
        try {
            email = email(idToken, nonce);
        } catch (KeySourceException e) {
            log.error("Google's keys for the admin page could not be fetched");
            notWrong(address);
            throw new Error(HttpStatus.SERVICE_UNAVAILABLE, "Google cannot be reached right now. Please try again");
        }
        notWrong(address);
        return email;
    }

    private String email (String idToken, String nonce) throws KeySourceException {
        if (page.isLocal() || page.clientId().isEmpty() || StringUtils.isBlank(idToken) || nonce == null) {
            throw refused("something is missing");
        }
        JWTClaimsSet claims;
        try {
            claims = processor.process(idToken, null);
        } catch (RateLimitReachedException e) {
            // Google is there. The token names a key that does not exist, and was asked for more often than we ask Google
            throw refused("unknown key");
        } catch (KeySourceException e) {
            throw e;
        } catch (Exception e) {
            throw refused(e.getClass().getSimpleName());
        }
        if (!ISSUERS.contains(claims.getIssuer()) || !List.of(page.clientId()).equals(claims.getAudience())) {
            throw refused("issuer or audience");
        }
        if (!nonce.equals(claims.getClaim("nonce"))) {
            throw refused("nonce");
        }
        String email = claims.getClaim("email") instanceof String text ? IdentityVerifier.normalise(text) : "";
        // Google gives accounts to people with an address at another company, and that company can hand the address to
        // somebody else. Google speaks only for its own addresses: Gmail, and Workspace, which has hd.
        boolean google = email.endsWith("@gmail.com") || claims.getClaim("hd") instanceof String domain && !domain.isBlank();
        if (!Boolean.TRUE.equals(claims.getClaim("email_verified")) || !google) {
            throw refused("the address is not proved");
        }
        if (!page.mayEnter(email)) {
            log.warn("Sign-in to the admin page refused: not on the list");
            throw new Error(HttpStatus.FORBIDDEN, "This Google account may not open the admin page");
        }
        return email;
    }

    private static Error refused (String why) {
        log.warn("Sign-in to the admin page refused: {}", why);
        return new Error(HttpStatus.FORBIDDEN, "We could not confirm this sign-in. Please try again");
    }

    /** Counted first and taken back when it was not wrong, so many at once cannot slip through. */
    private synchronized void startTry (String address) {
        if (clock.millis() - windowStart >= WINDOW_MS) {
            windowStart = clock.millis();
            tries.clear();
        }
        if (tries.getOrDefault(address, 0) >= MOST_TRIES) {
            throw new Error(HttpStatus.TOO_MANY_REQUESTS, "Too many tries. Please try again in an hour");
        }
        tries.merge(address, 1, Integer::sum);
    }

    private synchronized void notWrong (String address) {
        tries.computeIfPresent(address, (key, count) -> count > 1 ? count - 1 : null);
    }
}
