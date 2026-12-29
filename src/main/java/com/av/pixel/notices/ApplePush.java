package com.av.pixel.notices;

import com.av.pixel.apple.AppleKey;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Speaks to Apple's push service. The address of a phone is never written to the log. */
@Component
@Slf4j
public class ApplePush {

    static final String LIVE = "https://api.push.apple.com";
    static final String SANDBOX = "https://api.sandbox.push.apple.com";
    static final String ALERT = "alert";
    static final String LIVE_ACTIVITY = "liveactivity";

    private static final Duration CONNECT = Duration.ofSeconds(5);
    /** Together with connecting. Shorter than the lease of a message */
    private static final Duration TOTAL = Duration.ofSeconds(15);
    /** Apple takes a token for an hour, and does not want a new one more often than every 20 minutes. */
    static final Duration KEEP_TOKEN = Duration.ofMinutes(40);
    static final Duration NEW_TOKEN = Duration.ofMinutes(20);
    private static final Duration SAY_AGAIN = Duration.ofHours(1);
    private static final ObjectMapper JSON = new ObjectMapper();

    public enum Verdict {
        TAKEN,
        /** This phone is not there any more */
        GONE,
        /** Apple cannot do it now */
        LATER,
        NO_ANSWER,
        /** Apple does not accept our key. No phone can get anything */
        OUR_KEY,
        /** Apple will never take this message */
        REFUSED
    }

    /**
     * @param reason Apple's word for it, or null
     * @param since  with GONE: when the phone was gone, or null when Apple does not say
     */
    public record Answer (Verdict verdict, String reason, Date since) {
    }

    /**
     * @param lasts    so long Apple goes on trying when the phone is off
     * @param collapse a later message with the same one takes the place of the earlier. Or null
     */
    public record Letter (String type, int priority, Duration lasts, String collapse, Map<String, Object> body) {
    }

    private final AppleKey key;
    private final String topic;
    private final String host;
    private final Clock clock;
    private final boolean isOn;
    // Apple speaks nothing but HTTP/2 here
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(CONNECT).build();
    private final Map<String, Instant> said = new ConcurrentHashMap<>();
    private volatile String lastProblem;
    private String token;
    private Instant tokenMade;

    @Autowired
    public ApplePush (@Value("${apns.team:}") String team, @Value("${apns.key-id:}") String keyId, @Value("${apns.key:}") String pem,
                      @Value("${apns.topic:}") String topic, @Value("${apple.app-store.bundle-id}") String bundleId, @Value("${apns.host:}") String host) {
        this(new AppleKey(team, keyId, pem), StringUtils.defaultIfBlank(topic, bundleId), host, Clock.systemUTC());
    }

    ApplePush (AppleKey key, String topic, String host, Clock clock) {
        this.key = key;
        this.topic = topic;
        this.host = StringUtils.stripEnd(StringUtils.trimToNull(host), "/");
        this.clock = clock;
        this.isOn = key.isThere() && key.isReadable();
        if (key.isThere() && !isOn) {
            log.warn("The key for Apple's push service cannot be read, so no messages are sent");
        }
    }

    /** Whether there is a key. One that cannot be read is none, so the app does not promise what will never come. */
    public boolean isOn () {
        return isOn;
    }

    /** Apple's word for what was wrong last, or null when it took the last message. */
    public String lastProblem () {
        return lastProblem;
    }

    /** @param id the same for the same message to the same phone, or null */
    public Answer send (String phone, boolean isSandbox, Letter letter, String id) {
        String mine = token();
        Answer answer = ask(mine, request(mine, phone, isSandbox, letter, id));
        if (answer.verdict() == Verdict.TAKEN) {
            lastProblem = null;
        } else if (answer.verdict() != Verdict.GONE) {
            lastProblem = answer.reason();
        }
        return answer;
    }

    private HttpRequest request (String mine, String phone, boolean isSandbox, Letter letter, String id) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(address(isSandbox) + "/3/device/" + phone)).timeout(TOTAL)
                .header("authorization", "bearer " + mine)
                .header("apns-topic", LIVE_ACTIVITY.equals(letter.type()) ? topic + ".push-type.liveactivity" : topic)
                .header("apns-push-type", letter.type())
                .header("apns-priority", String.valueOf(letter.priority()))
                .header("apns-expiration", String.valueOf(clock.instant().plus(letter.lasts()).getEpochSecond()));
        if (letter.collapse() != null) {
            request.header("apns-collapse-id", letter.collapse());
        }
        if (id != null) {
            request.header("apns-id", id);
        }
        try {
            return request.POST(BodyPublishers.ofByteArray(JSON.writeValueAsBytes(letter.body()))).build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("the message cannot be written");
        }
    }

    String address (boolean isSandbox) {
        return host != null ? host : isSandbox ? SANDBOX : LIVE;
    }

    private Answer ask (String mine, HttpRequest request) {
        CompletableFuture<HttpResponse<String>> call = client.sendAsync(request, BodyHandlers.ofString());
        try {
            // The timeout of the request ends with the headers. This one covers all
            HttpResponse<String> response = call.get(TOTAL.toMillis(), TimeUnit.MILLISECONDS);
            return read(mine, response.statusCode(), response.body());
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException e) {
            // Its text can repeat the address of the phone
            call.cancel(true);
        }
        return new Answer(Verdict.NO_ANSWER, "NoAnswer", null);
    }

    private Answer read (String mine, int status, String body) {
        if (status == 200) {
            return new Answer(Verdict.TAKEN, null, null);
        }
        JsonNode json = json(body);
        String word = json.path("reason").asText();
        String reason = word.matches("[A-Za-z]{1,60}") ? word : "Http" + status;
        if (status == 410) {
            return new Answer(Verdict.GONE, reason, json.path("timestamp").isNumber() ? new Date(json.path("timestamp").asLong()) : null);
        }
        if (status == 400 && ("BadDeviceToken".equals(reason) || "DeviceTokenNotForTopic".equals(reason))) {
            return new Answer(Verdict.GONE, reason, null);
        }
        if (status == 403) {
            drop(mine);
            report("Apple does not accept our key for messages", reason);
            return new Answer(Verdict.OUR_KEY, reason, null);
        }
        if (status < 400 || status == 429 || status >= 500) {
            return new Answer(Verdict.LATER, reason, null);
        }
        report("Apple refuses a message", reason);
        return new Answer(Verdict.REFUSED, reason, null);
    }

    private static JsonNode json (String body) {
        try {
            JsonNode json = JSON.readTree(body);
            return json == null ? MissingNode.getInstance() : json;
        } catch (JsonProcessingException e) {
            return MissingNode.getInstance();
        }
    }

    private void report (String what, String reason) {
        Instant now = clock.instant();
        Instant before = said.get(reason);
        if (before == null || !now.isBefore(before.plus(SAY_AGAIN))) {
            said.put(reason, now);
            log.error("[CRITICAL] {}: {}", what, reason);
        }
    }

    /** Shared by all messages of this server. */
    private synchronized String token () {
        Instant now = clock.instant();
        if (token == null || !now.isBefore(tokenMade.plus(KEEP_TOKEN))) {
            token = key.token(null, null, null);
            tokenMade = now;
        }
        return token;
    }

    /** Only the one that Apple did not like, and not when it is so new that Apple would not like another one either. */
    private synchronized void drop (String refused) {
        if (refused.equals(token) && !clock.instant().isBefore(tokenMade.plus(NEW_TOKEN))) {
            token = null;
        }
    }
}
