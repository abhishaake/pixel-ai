package com.av.pixel.engines;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/** Checks that a message comes from fal, see https://fal.ai/docs/documentation/model-apis/inference/webhooks */
@Component
@Slf4j
public class FalSignature {

    /** fal asks not to keep keys longer than a day. */
    private static final long KEEP_KEYS_MS = 24 * 60 * 60 * 1000L;
    /** So that made-up signatures cannot make us ask for keys all the time. */
    private static final long MIN_REFRESH_MS = 60 * 1000L;
    private static final long LEEWAY_SECONDS = 300;
    private static final int LARGEST_KEYS = 100 * 1024;
    private static final int KEY_BYTES = 32;
    private static final int SIGNATURE_HEX = 128;
    private static final Pattern SECONDS = Pattern.compile("[0-9]{1,12}");
    /** What stands before the raw key in the form Java reads */
    private static final byte[] KEY_START = HexFormat.of().parseHex("302a300506032b6570032100");

    private record Keys (List<PublicKey> list, long from) {
    }

    private final URI keysUrl;
    private final String userId;
    private final EngineHttp http;
    private final Clock clock;
    private final ReentrantLock loading = new ReentrantLock();

    private volatile Keys keys = new Keys(List.of(), 0);
    private Long lastTry;

    @Autowired
    public FalSignature (@Value("${engine.fal.keys-url:https://rest.fal.ai/.well-known/jwks.json}") String keysUrl,
                         @Value("${engine.fal.user-id:}") String userId,
                         @Value("${engine.fal.queue:https://queue.fal.run}") String queue) {
        this(keysUrl, userId, queue, Clock.systemUTC());
    }

    FalSignature (String keysUrl, String userId, String queue, Clock clock) {
        this.keysUrl = FalAddresses.uri(StringUtils.trim(keysUrl));
        boolean standIn = new FalAddresses(queue, "").isLocal() && FalAddresses.isLocal(this.keysUrl);
        if (!standIn && !FalAddresses.isHttps(this.keysUrl)) {
            throw new IllegalArgumentException("engine.fal.keys-url must be an https address");
        }
        this.userId = StringUtils.trimToNull(userId);
        // fal waits 15 seconds for us
        this.http = new EngineHttp(Duration.ofSeconds(3), Duration.ofSeconds(8));
        this.clock = clock;
    }

    /** @param body exactly as received. All other values are headers and may be null. */
    public boolean isGood (String requestId, String user, String timestamp, String signature, byte[] body) {
        if (requestId == null || user == null || timestamp == null || signature == null || !SECONDS.matcher(timestamp).matches()
                || Math.abs(clock.millis() / 1000 - Long.parseLong(timestamp)) > LEEWAY_SECONDS
                || userId != null && !userId.equals(user) || signature.length() != SIGNATURE_HEX) {
            return false;
        }
        byte[] signed;
        try {
            signed = HexFormat.of().parseHex(signature);
        } catch (IllegalArgumentException e) {
            return false;
        }
        byte[] message = String.join("\n", requestId, user, timestamp, sha256(body)).getBytes(StandardCharsets.UTF_8);
        Keys known = keys;
        if (isFresh(known) && isSigned(message, signed, known.list())) {
            return true;
        }
        // Perhaps they have a new key
        Keys loaded = load(known);
        return loaded != known && isSigned(message, signed, loaded.list());
    }

    private boolean isFresh (Keys keys) {
        return !keys.list().isEmpty() && clock.millis() - keys.from() < KEEP_KEYS_MS;
    }

    private Keys load (Keys known) {
        loading.lock();
        try {
            long now = clock.millis();
            if (keys == known && (lastTry == null || now - lastTry >= MIN_REFRESH_MS)) {
                lastTry = now;
                keys = new Keys(read(), now);
            }
        } catch (IOException | RuntimeException e) {
            log.error("Keys of the AI company could not be loaded: {}", e.getClass().getSimpleName());
        } finally {
            loading.unlock();
        }
        return keys;
    }

    private List<PublicKey> read () throws IOException {
        EngineHttp.Answer answer = http.call(HttpRequest.newBuilder(keysUrl).GET().build(), LARGEST_KEYS);
        if (answer.status() != 200) {
            throw new IOException("status");
        }
        List<PublicKey> found = new ArrayList<>();
        for (JsonNode key : new ObjectMapper().readTree(answer.body()).path("keys")) {
            if ("OKP".equals(key.path("kty").asText("OKP")) && "Ed25519".equals(key.path("crv").asText("Ed25519"))) {
                PublicKey usable = key(key.path("x").textValue());
                if (usable != null) {
                    found.add(usable);
                }
            }
        }
        if (found.isEmpty()) {
            throw new IOException("no keys");
        }
        return found;
    }

    /** @return null for a key we cannot use, so that it does not spoil the others */
    private static PublicKey key (String x) {
        try {
            byte[] raw = x == null ? new byte[0] : Base64.getUrlDecoder().decode(x);
            if (raw.length != KEY_BYTES) {
                return null;
            }
            byte[] encoded = new byte[KEY_START.length + KEY_BYTES];
            System.arraycopy(KEY_START, 0, encoded, 0, KEY_START.length);
            System.arraycopy(raw, 0, encoded, KEY_START.length, KEY_BYTES);
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return null;
        }
    }

    private static boolean isSigned (byte[] message, byte[] signature, List<PublicKey> keys) {
        for (PublicKey key : keys) {
            try {
                Signature check = Signature.getInstance("Ed25519");
                check.initVerify(key);
                check.update(message);
                if (check.verify(signature)) {
                    return true;
                }
            } catch (GeneralSecurityException e) {
                // Java throws for some wrong signatures. The next key may fit.
            }
        }
        return false;
    }

    private static String sha256 (byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
