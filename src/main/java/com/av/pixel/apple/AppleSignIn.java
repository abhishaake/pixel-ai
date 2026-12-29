package com.av.pixel.apple;

import com.av.pixel.config.RestTemplateConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

/** Ends "Sign in with Apple" at Apple when somebody deletes the account. Apple demands that of every app. */
@Component
@Slf4j
public class AppleSignIn {

    private static final String APPLE = "https://appleid.apple.com";
    private static final Duration LASTS = Duration.ofMinutes(5);

    private final RestTemplate restTemplate;
    private final AppleKey key;
    private final String clientId;
    private final Clock clock;
    private final AtomicReference<LocalDate> missingSaid = new AtomicReference<>();

    @Autowired
    public AppleSignIn (@Qualifier(RestTemplateConfig.QUICK) RestTemplate restTemplate, @Value("${apple.signin.team:}") String team,
                        @Value("${apple.signin.key-id:}") String keyId, @Value("${apple.signin.key:}") String pem,
                        @Value("${apple.signin.client-id:}") String clientId, @Value("${apple.app-store.bundle-id}") String bundleId) {
        this(restTemplate, new AppleKey(team, keyId, pem), StringUtils.defaultIfBlank(clientId, bundleId), Clock.systemUTC());
    }

    AppleSignIn (RestTemplate restTemplate, AppleKey key, String clientId, Clock clock) {
        this.restTemplate = restTemplate;
        this.key = key;
        this.clientId = clientId;
        this.clock = clock;
    }

    /**
     * @param code from the phone. It works once and only for 5 minutes.
     * @return what {@link #revoke} needs, or null when Apple cannot be told
     */
    public String exchange (String code) {
        if (!key.isThere()) {
            LocalDate today = LocalDate.now(clock);
            if (!today.equals(missingSaid.getAndSet(today))) {
                log.error("[CRITICAL] The settings apple.signin are missing. Apple is not told that people deleted their accounts");
            }
            return null;
        }
        JsonNode answer = post("/auth/token", "code", code, "grant_type", "authorization_code");
        String token = answer == null ? null : answer.path("refresh_token").textValue();
        if (token == null) {
            log.error("[CRITICAL] Apple did not accept the code of somebody who deleted the account");
        }
        return token;
    }

    /** @return false when it has to be tried again */
    public boolean revoke (String refreshToken) {
        return key.isThere() && post("/auth/revoke", "token", refreshToken, "token_type_hint", "refresh_token") != null;
    }

    /** @return null when it did not work */
    private JsonNode post (String path, String... fields) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("client_id", clientId);
            form.add("client_secret", key.token(clientId, APPLE, LASTS));
            for (int i = 0; i < fields.length; i += 2) {
                form.add(fields[i], fields[i + 1]);
            }
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            JsonNode answer = restTemplate.postForObject(APPLE + path, new HttpEntity<>(form, headers), JsonNode.class);
            // Revoking answers with nothing
            return answer == null ? MissingNode.getInstance() : answer;
        } catch (RuntimeException e) {
            // Only the kind: the text repeats Apple's answer
            log.error("Apple could not be asked at {}: {}", path, e.getClass().getSimpleName());
            return null;
        }
    }
}
