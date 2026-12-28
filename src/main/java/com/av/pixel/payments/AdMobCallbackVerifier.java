package com.av.pixel.payments;

import com.av.pixel.config.RestTemplateConfig;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Checks Google's signature on "this person watched the whole ad" calls.
 * See https://developers.google.com/admob/android/ssv
 */
@Component
@Slf4j
public class AdMobCallbackVerifier {

    private static final String KEYS_URL = "https://www.gstatic.com/admob/reward/verifier-keys.json";
    private static final String SIGNATURE_PART = "&signature=";
    private static final String KEY_ID_PART = "&key_id=";
    /** Google asks not to keep keys longer than a day. */
    private static final long KEEP_KEYS_MS = 12 * 60 * 60 * 1000L;
    /** So that made-up key ids cannot make us call Google all the time. */
    private static final long MIN_REFRESH_MS = 60 * 1000L;

    private final RestTemplate restTemplate;
    private final Clock clock;

    private Map<Long, PublicKey> keys = Map.of();
    private long keysFrom;
    private long lastTry;

    @Autowired
    public AdMobCallbackVerifier (@Qualifier(RestTemplateConfig.QUICK) RestTemplate restTemplate) {
        this(restTemplate, Clock.systemUTC());
    }

    AdMobCallbackVerifier (RestTemplate restTemplate, Clock clock) {
        this.restTemplate = restTemplate;
        this.clock = clock;
    }

    /** Google's keys could not be loaded, so nothing can be said about this call. Google will send it again. */
    public static class KeysUnavailableException extends RuntimeException {
    }

    /**
     * @param rawQuery the part of the address after "?", exactly as received
     * @return the values Google signed, or empty when the signature is wrong. Anything outside the signed part is ignored.
     */
    public Optional<Map<String, String>> verify (String rawQuery) {
        int signatureAt = StringUtils.indexOf(rawQuery, SIGNATURE_PART);
        int keyIdAt = StringUtils.indexOf(rawQuery, KEY_ID_PART, Math.max(signatureAt, 0));
        if (signatureAt < 1 || keyIdAt < 0) {
            return Optional.empty();
        }
        String signed = rawQuery.substring(0, signatureAt);
        try {
            byte[] signature = Base64.getUrlDecoder().decode(decode(rawQuery.substring(signatureAt + SIGNATURE_PART.length(), keyIdAt)));
            PublicKey key = findKey(Long.parseLong(rawQuery.substring(keyIdAt + KEY_ID_PART.length())));
            if (key == null) {
                return Optional.empty();
            }
            // Google's sample checks the decoded text. The raw text is accepted too, because the page does not say which one is signed.
            // The values are read from the same text that was checked.
            String decoded = decode(signed);
            if (isSigned(decoded, signature, key)) {
                return read(decoded, UnaryOperator.identity());
            }
            return isSigned(signed, signature, key) ? read(signed, AdMobCallbackVerifier::decode) : Optional.empty();
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return Optional.empty();
        }
    }

    private static boolean isSigned (String text, byte[] signature, PublicKey key) throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(text.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(signature);
    }

    private static Optional<Map<String, String>> read (String text, UnaryOperator<String> decoder) {
        Map<String, String> values = new HashMap<>();
        for (String pair : text.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2 && values.put(decoder.apply(parts[0]), decoder.apply(parts[1])) != null) {
                return Optional.empty(); // the same name twice is never sent by Google
            }
        }
        return Optional.of(values);
    }

    private static String decode (String text) {
        return URLDecoder.decode(text, StandardCharsets.UTF_8);
    }

    private synchronized PublicKey findKey (long keyId) {
        long now = clock.millis();
        boolean fresh = !keys.isEmpty() && now - keysFrom < KEEP_KEYS_MS;
        if (fresh && keys.containsKey(keyId)) {
            return keys.get(keyId);
        }
        if (lastTry == 0 || now - lastTry >= MIN_REFRESH_MS) {
            lastTry = now;
            load(now);
            fresh = !keys.isEmpty() && now - keysFrom < KEEP_KEYS_MS;
        }
        if (!fresh) {
            throw new KeysUnavailableException();
        }
        return keys.get(keyId);
    }

    private void load (long now) {
        try {
            KeyList list = restTemplate.getForObject(KEYS_URL, KeyList.class);
            Map<Long, PublicKey> loaded = new HashMap<>();
            for (Key key : list.keys()) {
                loaded.put(key.keyId(), KeyFactory.getInstance("EC")
                        .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key.base64()))));
            }
            keys = loaded;
            keysFrom = now;
        } catch (Exception e) {
            log.error("AdMob keys could not be loaded: {}", e.getMessage());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KeyList(List<Key> keys) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Key(long keyId, String base64) {
    }
}
