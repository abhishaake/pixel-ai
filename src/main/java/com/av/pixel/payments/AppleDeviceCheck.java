package com.av.pixel.payments;

import com.av.pixel.apple.AppleKey;
import com.av.pixel.content.ContentJson;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** See https://developer.apple.com/documentation/devicecheck/accessing-and-modifying-per-device-data */
@Slf4j
class AppleDeviceCheck implements DeviceCheck {

    static final String LIVE = "https://api.devicecheck.apple.com/v1/";
    /** For apps started from Xcode. Their tokens are unknown to the other address. */
    static final String TEST = "https://api.development.devicecheck.apple.com/v1/";

    private static final Duration KEY_LASTS = Duration.ofMinutes(10);

    private final RestTemplate restTemplate;
    private final AppleKey key;
    private final String address;
    private final boolean isWanted;

    AppleDeviceCheck (RestTemplate restTemplate, AppleKey key, String address, boolean isWanted) {
        this.restTemplate = restTemplate;
        this.key = key;
        this.address = address;
        this.isWanted = isWanted;
    }

    private record Bits (boolean first, boolean second) {
    }

    @Override
    public boolean isOn () {
        return isWanted && key.isThere();
    }

    @Override
    public Bit ask (String token) {
        Bits bits = read(token);
        if (bits == null) {
            return Bit.UNKNOWN;
        }
        return bits.first() ? Bit.USED : Bit.NEW;
    }

    @Override
    public boolean mark (String token) {
        Bits bits = read(token);
        if (bits == null) {
            return false;
        }
        // The second bit goes back as it was
        return bits.first() || write(token, new Bits(true, bits.second()));
    }

    @Override
    public Bit askFriend (String token) {
        Bits bits = read(token);
        if (bits == null) {
            return Bit.UNKNOWN;
        }
        return bits.second() ? Bit.USED : Bit.NEW;
    }

    @Override
    public boolean markFriend (String token) {
        Bits bits = read(token);
        if (bits == null) {
            return false;
        }
        // The first bit goes back as it was
        return bits.second() || write(token, new Bits(bits.first(), true));
    }

    private boolean write (String token, Bits bits) {
        return call("update_two_bits", token, Map.of("bit0", bits.first(), "bit1", bits.second())) != null;
    }

    private Bits read (String token) {
        String answer = call("query_two_bits", token, Map.of());
        if (StringUtils.isBlank(answer)) {
            return null;
        }
        if (!answer.strip().startsWith("{")) {
            // Apple says in words that nothing was ever written for this phone
            return new Bits(false, false);
        }
        try {
            JsonNode bits = ContentJson.read(answer);
            return bits.path("bit0").isBoolean() ? new Bits(bits.get("bit0").asBoolean(), bits.path("bit1").asBoolean()) : null;
        } catch (RuntimeException e) {
            log.error("Apple's answer about a phone could not be read");
            return null;
        }
    }

    /** @return the text of the answer, or null when Apple did not do it */
    private String call (String what, String token, Map<String, Object> more) {
        Map<String, Object> body = new LinkedHashMap<>(more);
        body.put("device_token", token);
        body.put("transaction_id", UUID.randomUUID().toString());
        body.put("timestamp", System.currentTimeMillis());
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(key.token(null, null, KEY_LASTS));
            ResponseEntity<String> answer = restTemplate.postForEntity(address + what, new HttpEntity<>(body, headers), String.class);
            return answer.getStatusCode() == HttpStatus.OK ? StringUtils.defaultString(answer.getBody()) : null;
        } catch (HttpStatusCodeException e) {
            boolean isKey = e.getStatusCode() == HttpStatus.UNAUTHORIZED || e.getStatusCode() == HttpStatus.FORBIDDEN;
            log.error("{}Apple refused {}: {}", isKey ? "[CRITICAL] " : "", what, e.getStatusCode().value());
        } catch (RuntimeException e) {
            log.error("Apple could not be asked, {}: {}", what, e.getClass().getSimpleName());
        }
        return null;
    }
}
