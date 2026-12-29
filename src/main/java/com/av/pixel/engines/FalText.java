package com.av.pixel.engines;

import com.av.pixel.engines.EngineHttp.Answer;
import com.av.pixel.engines.EngineHttp.NotConnected;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Text models through fal.ai, see https://fal.ai/models/openrouter/router
 * It answers at once and not through the queue. Neither the words nor the answers get into our log.
 */
@Component
@Slf4j
public class FalText implements TextModel {

    public static final String ENDPOINT = "openrouter/router";
    private static final int LARGEST_ANSWER = 256 * 1024;
    /** When fal does not say what it cost */
    private static final long USUAL_MICROS = 1000;
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    /** Both together end before the app gives up. */
    private static final List<Duration> LIMITS = List.of(Duration.ofSeconds(20), Duration.ofSeconds(10));

    private final ObjectMapper mapper = new ObjectMapper();
    private final String key;
    private final URI address;
    private final List<String> models;
    private final List<Duration> limits;
    private final EngineHttp http;

    @Autowired
    public FalText (@Value("${engine.fal.key:}") String key, @Value("${engine.fal.run:https://fal.run}") String run,
                    @Value("${engine.fal.text-models:}") String models) {
        this(key, run, models, LIMITS);
    }

    /** @param models the usual one, then the spare one. @param limits for each of them */
    FalText (String key, String run, String models, List<Duration> limits) {
        this.key = StringUtils.trimToEmpty(key);
        if (!StringUtils.isAsciiPrintable(this.key)) {
            // The HTTP client would repeat the key in its error
            throw new IllegalArgumentException("engine.fal.key contains characters that cannot be sent");
        }
        this.address = FalAddresses.uri(StringUtils.stripEnd(StringUtils.trimToEmpty(run), "/") + "/" + ENDPOINT);
        if (!FalAddresses.isHttps(address) && !FalAddresses.isLocal(address)) {
            throw new IllegalArgumentException("engine.fal.run must be an https address");
        }
        this.models = Arrays.stream(StringUtils.defaultString(models).split(",")).map(String::trim).filter(model -> !model.isEmpty()).toList();
        this.limits = limits;
        this.http = new EngineHttp(EngineHttp.CONNECT, EngineHttp.TOTAL);
    }

    @Override
    public Said ask (String system, String words, int maxTokens) {
        if (key.isEmpty()) {
            return new Said(null, 0);
        }
        long before = 0;
        boolean isKnown = true;
        for (int i = 0; i < Math.min(models.size(), limits.size()); i++) {
            JsonNode answer;
            try {
                answer = ask(models.get(i), system, words, maxTokens, limits.get(i));
            } catch (NotPaid e) {
                continue;
            }
            if (answer == null) {
                isKnown = false;
                continue;
            }
            String text = answer.path("output").asText("");
            // An answer that we cannot use may cost something too
            if (isGood(answer) && !text.isBlank()) {
                return new Said(text, before + micros(answer, USUAL_MICROS));
            }
            long cost = micros(answer, -1);
            isKnown &= cost >= 0;
            before += Math.max(0, cost);
            log.warn("The text model {} gave no usable answer", models.get(i));
        }
        return isKnown ? new Said(null, before) : null;
    }

    /** It was refused before it began, so it cost nothing. */
    private static class NotPaid extends Exception {
    }

    private static boolean isGood (JsonNode answer) {
        JsonNode error = answer.path("error");
        boolean failed = !error.isMissingNode() && !error.isNull() && !(error.isTextual() && error.asText().isBlank());
        return !failed && !answer.path("partial").asBoolean() && answer.path("output").isTextual();
    }

    /** @return null when there is no answer with status 200 */
    private JsonNode ask (String model, String system, String words, int maxTokens, Duration limit) throws NotPaid {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("system_prompt", system);
        body.put("prompt", words);
        body.put("max_tokens", maxTokens);
        body.put("reasoning", false);
        body.put("enable_safety_checker", true);
        body.put("enable_web_search", false);
        try {
            HttpRequest request = HttpRequest.newBuilder(address).header("Authorization", "Key " + key).header("Content-Type", "application/json")
                    // They keep nothing in their history, and nothing is made twice without us knowing it
                    .header("X-Fal-Store-IO", "0").header("X-Fal-No-Retry", "1")
                    .POST(BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body))).build();
            Answer answer = http.call(request, LARGEST_ANSWER, limit);
            if (answer.status() == 200) {
                return mapper.readTree(answer.body());
            }
            if (List.of(401, 402, 403).contains(answer.status())) {
                log.error("[CRITICAL] The AI company does not accept our key or balance for text: http-{}", answer.status());
                throw new NotPaid();
            }
            log.warn("The text model {} did not answer: http-{}", model, answer.status());
        } catch (NotConnected e) {
            log.warn("The text model {} could not be reached", model);
            throw new NotPaid();
        } catch (IOException e) {
            // Only the kind of error. Its text could repeat what somebody wrote
            log.warn("The text model {} did not answer: {}", model, e.getClass().getSimpleName());
        }
        return null;
    }

    private static long micros (JsonNode answer, long otherwise) {
        JsonNode cost = answer.path("usage").path("cost");
        if (!cost.isNumber() || cost.decimalValue().signum() < 0) {
            return otherwise;
        }
        return cost.decimalValue().multiply(MILLION).setScale(0, RoundingMode.CEILING).longValue();
    }
}
