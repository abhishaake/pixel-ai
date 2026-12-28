package com.av.pixel.auth.identity;

import com.av.pixel.config.RestTemplateConfig;
import com.av.pixel.exception.Error;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.net.MalformedURLException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Confirms who is signing in by checking proof issued by Apple or Google.
 */
@Component
@Slf4j
public class IdentityVerifier {

    private static final String APPLE_ISSUER = "https://appleid.apple.com";
    private static final String APPLE_KEYS = "https://appleid.apple.com/auth/keys";
    private static final Set<String> GOOGLE_ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    private static final String GOOGLE_KEYS = "https://www.googleapis.com/oauth2/v3/certs";
    private static final String GOOGLE_TOKEN_INFO = "https://oauth2.googleapis.com/tokeninfo";

    private final RestTemplate restTemplate;
    private final String googleProjectPrefix;
    private final DefaultJWTProcessor<SecurityContext> appleProcessor;
    private final DefaultJWTProcessor<SecurityContext> googleProcessor;

    @Autowired
    public IdentityVerifier (@Qualifier(RestTemplateConfig.QUICK) RestTemplate restTemplate,
                             @Value("${apple.app-store.bundle-id}") String appleBundleId,
                             @Value("${google.sign-in.client-ids}") List<String> googleClientIds,
                             @Value("${google.sign-in.project-number}") String googleProjectNumber) throws MalformedURLException {
        this(restTemplate, appleBundleId, googleClientIds, googleProjectNumber, remoteKeys(APPLE_KEYS), remoteKeys(GOOGLE_KEYS));
    }

    IdentityVerifier (RestTemplate restTemplate, String appleBundleId, List<String> googleClientIds,
                      String googleProjectNumber, JWKSource<SecurityContext> appleKeys, JWKSource<SecurityContext> googleKeys) {
        this.restTemplate = restTemplate;
        if (StringUtils.isAnyBlank(appleBundleId, googleProjectNumber) || googleClientIds.isEmpty()) {
            throw new IllegalStateException("Sign-in settings are missing");
        }
        this.googleProjectPrefix = googleProjectNumber + "-";
        this.appleProcessor = processor(appleKeys, Set.of(appleBundleId));
        this.googleProcessor = processor(googleKeys, Set.copyOf(googleClientIds));
    }

    /**
     * @param nonce the random text the app made for this sign-in. Apple's token has its SHA-256, so a token that somebody
     *              copied does not help without it.
     */
    public VerifiedIdentity verifyApple (String identityToken, String nonce) {
        JWTClaimsSet claims = check(appleProcessor, identityToken);
        if (!APPLE_ISSUER.equals(claims.getIssuer()) || !nonceMatches(claims, nonce)) {
            throw refused();
        }
        return identity(VerifiedIdentity.Provider.APPLE, claims);
    }

    /** @param nonce null when the app could not give Google one */
    public VerifiedIdentity verifyGoogle (String idToken, String nonce) {
        JWTClaimsSet claims = check(googleProcessor, idToken);
        if (!GOOGLE_ISSUERS.contains(claims.getIssuer()) || nonce != null && !nonceMatches(claims, nonce)) {
            throw refused();
        }
        return identity(VerifiedIdentity.Provider.GOOGLE, claims);
    }

    /**
     * For app versions before 8.0, which send Google's access token. Google must confirm that the token was made
     * for an app in our own Google project. Otherwise a token from any other app would open the account.
     */
    public VerifiedIdentity verifyGoogleAccessToken (String accessToken) {
        if (StringUtils.isBlank(accessToken)) {
            throw refused();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("access_token", accessToken);

        GoogleTokenInfo info;
        try {
            info = restTemplate.postForObject(GOOGLE_TOKEN_INFO, new HttpEntity<>(form, headers), GoogleTokenInfo.class);
        } catch (HttpClientErrorException e) {
            throw refused();
        } catch (RestClientException e) {
            log.error("Google could not be reached to check a sign-in: {}", e.getClass().getSimpleName());
            throw unavailable();
        }
        if (info == null || info.audience() == null || !info.audience().startsWith(googleProjectPrefix) || !Boolean.parseBoolean(info.emailVerified())
                || StringUtils.isAnyBlank(info.subject(), info.email())) {
            throw refused();
        }
        return new VerifiedIdentity(VerifiedIdentity.Provider.GOOGLE, info.subject(), normalise(info.email()), null);
    }

    public static String normalise (String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    private JWTClaimsSet check (DefaultJWTProcessor<SecurityContext> processor, String token) {
        if (StringUtils.isBlank(token)) {
            throw refused();
        }
        try {
            return processor.process(token, null);
        } catch (KeySourceException e) {
            log.error("Sign-in keys could not be fetched: {}", e.getMessage());
            throw unavailable();
        } catch (Exception e) {
            log.warn("Sign-in proof refused: {}", e.getMessage());
            throw refused();
        }
    }

    private VerifiedIdentity identity (VerifiedIdentity.Provider provider, JWTClaimsSet claims) {
        String email = null;
        // An address counts only when the provider says it checked it. Apple sends this as text or as true/false.
        if (Boolean.parseBoolean(String.valueOf(claims.getClaim("email_verified")))) {
            email = normalise((String) claims.getClaim("email"));
        }
        Object name = claims.getClaim("name");
        return new VerifiedIdentity(provider, claims.getSubject(), email, name instanceof String text ? text : null);
    }

    private static boolean nonceMatches (JWTClaimsSet claims, String nonce) {
        return nonce != null && sha256(nonce).equals(claims.getClaim("nonce"));
    }

    private static String sha256 (String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DefaultJWTProcessor<SecurityContext> processor (JWKSource<SecurityContext> keys, Set<String> audience) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(new HashSet<>(audience), null,
                new HashSet<>(Set.of("iss", "sub", "exp", "iat")), null));
        return processor;
    }

    private static JWKSource<SecurityContext> remoteKeys (String url) throws MalformedURLException {
        return JWKSourceBuilder.create(URI.create(url).toURL(), new DefaultResourceRetriever(3000, 5000, 100 * 1024))
                .retrying(true)
                .outageTolerant(true)
                .build();
    }

    private static Error refused () {
        return new Error(HttpStatus.FORBIDDEN, "We could not confirm this sign-in. Please update the app and try again");
    }

    private static Error unavailable () {
        return new Error(HttpStatus.SERVICE_UNAVAILABLE, "Sign-in is not available right now. Please try again");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GoogleTokenInfo(@JsonProperty("aud") String audience,
                           @JsonProperty("sub") String subject,
                           @JsonProperty("email") String email,
                           @JsonProperty("email_verified") String emailVerified) {
    }
}
