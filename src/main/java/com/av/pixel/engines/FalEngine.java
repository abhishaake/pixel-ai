package com.av.pixel.engines;

import com.av.pixel.engines.Engine.NotSent.Why;
import com.av.pixel.engines.EngineHttp.Answer;
import com.av.pixel.engines.EngineHttp.NotConnected;
import com.av.pixel.engines.EngineHttp.TooLarge;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Sends work to the queue of fal.ai, see https://fal.ai/docs/documentation/model-apis/inference/queue
 * What fal writes can repeat prompts and addresses. Only the codes below leave this class.
 */
@Component
@Slf4j
public class FalEngine implements Engine {

    public static final String PROVIDER = "fal";

    private static final int LARGEST_ANSWER = 2 * 1024 * 1024;
    private static final String REFUSED = "content_policy_violation";
    /** The code for an answer that says nothing we know */
    private static final String NONSENSE = "answer";
    private static final Set<String> RUNNING = Set.of("IN_QUEUE", "IN_PROGRESS");

    /** Words of fal that may appear in our log. Anything else becomes the HTTP status. */
    private static final Set<String> CODES = Set.of(REFUSED, "no_media_generated", "value_error", "input_value_error", "missing",
            "image_too_small", "image_too_large", "image_load_error", "file_download_error", "face_detection_error", "file_too_large",
            "greater_than", "greater_than_equal", "less_than", "less_than_equal", "multiple_of", "sequence_too_short", "sequence_too_long",
            "one_of", "feature_not_supported", "unsupported_image_format", "unsupported_video_format", "video_duration_too_long",
            "video_duration_too_short", "internal_server_error", "generation_timeout", "downstream_service_error",
            "downstream_service_unavailable", "request_timeout", "startup_timeout", "runner_scheduling_failure", "runner_connection_timeout",
            "runner_disconnected", "runner_connection_refused", "runner_connection_error", "runner_incomplete_response", "runner_server_error",
            "client_disconnected", "client_cancelled", "bad_request", "internal_error");

    private final ObjectMapper mapper = new ObjectMapper();
    private final String key;
    private final FalAddresses addresses;
    private final EngineHttp http;

    @Autowired
    public FalEngine (@Value("${engine.fal.key:}") String key,
                      @Value("${engine.fal.queue:https://queue.fal.run}") String queue,
                      @Value("${engine.fal.file-hosts:fal.media}") String fileHosts) {
        this(key, queue, fileHosts, new EngineHttp(EngineHttp.CONNECT, EngineHttp.TOTAL));
    }

    FalEngine (String key, String queue, String fileHosts, EngineHttp http) {
        this.key = StringUtils.trimToEmpty(key);
        if (!StringUtils.isAsciiPrintable(this.key)) {
            // The HTTP client would repeat the key in its error
            throw new IllegalArgumentException("engine.fal.key contains characters that cannot be sent");
        }
        this.addresses = new FalAddresses(queue, fileHosts);
        this.http = http;
    }

    @Override
    public String provider () {
        return PROVIDER;
    }

    @Override
    public boolean isOn () {
        return !key.isEmpty();
    }

    @Override
    public Sent send (Work work) throws NotSent {
        if (!isOn()) {
            throw new NotSent(Why.ACCOUNT, "no-key");
        }
        URI address = addresses.submit(work.endpoint(), work.callback());
        if (address == null) {
            throw new NotSent(Why.NEVER, "endpoint");
        }
        if (work.startWithin() == null || work.startWithin().toSeconds() < 1) {
            throw new NotSent(Why.NEVER, "start-within");
        }
        byte[] input;
        try {
            input = mapper.writeValueAsBytes(work.input());
        } catch (JsonProcessingException e) {
            throw new NotSent(Why.NEVER, "input");
        }
        HttpRequest request = request(address)
                .header("Content-Type", "application/json")
                .header("X-Fal-Request-Start-Timeout", String.valueOf(work.startWithin().toSeconds()))
                // They keep nothing in their history, and delete the result after an hour
                .header("X-Fal-Store-IO", "0")
                .header("X-Fal-Object-Lifecycle-Preference", "{\"expiration_duration_seconds\":3600}")
                // Nothing is made twice or by another model without us knowing it
                .header("X-Fal-No-Retry", "1")
                .header("x-app-fal-disable-fallback", "true")
                .POST(BodyPublishers.ofByteArray(input)).build();
        Answer answer;
        try {
            answer = http.call(request, LARGEST_ANSWER);
        } catch (NotConnected e) {
            throw new NotSent(Why.TRY_AGAIN, "connection");
        } catch (IOException e) {
            throw new NotSent(Why.UNKNOWN, "no-answer");
        }
        return read(answer);
    }

    private Sent read (Answer answer) throws NotSent {
        int status = answer.status();
        JsonNode body = json(answer);
        if (status / 100 == 2) {
            Sent sent = new Sent(text(body, "request_id"), text(body, "status_url"), text(body, "response_url"), text(body, "cancel_url"));
            if (FalAddresses.isRequestId(sent.requestId()) && addresses.inQueue(sent.statusUrl()) != null
                    && addresses.inQueue(sent.resultUrl()) != null && addresses.inQueue(sent.cancelUrl()) != null) {
                return sent;
            }
            throw new NotSent(Why.UNKNOWN, NONSENSE);
        }
        String code = code(answer, body, null);
        if (status == 401 || status == 403) {
            log.error("[CRITICAL] The AI company does not accept our key or balance: {}", code);
            throw new NotSent(Why.ACCOUNT, code);
        }
        if (status == 429) {
            throw new NotSent(Why.TRY_AGAIN, code);
        }
        if (status == 422 && isRefused(body)) {
            throw new NotSent(Why.REFUSED, REFUSED);
        }
        throw new NotSent(status / 100 == 4 ? Why.NEVER : Why.UNKNOWN, code);
    }

    /** For a message that brought only the id, because the answer to {@link #send} was lost. Null when something is not written as it should be. */
    public Sent find (String endpoint, String requestId) {
        return addresses.of(endpoint, requestId);
    }

    @Override
    public Look look (Sent sent, String resultField) {
        URI status = addresses.inQueue(sent.statusUrl());
        URI result = addresses.inQueue(sent.resultUrl());
        if (status == null || result == null) {
            return new Look(State.GONE, null, "address", true);
        }
        try {
            Answer answer = http.call(request(status).GET().build(), LARGEST_ANSWER);
            if (answer.status() == 404) {
                return new Look(State.GONE, null, "http-404", true);
            }
            JsonNode state = json(answer);
            String word = text(state, "status");
            if (answer.status() / 100 == 2 && word != null && RUNNING.contains(word)) {
                return new Look(State.WAITING, null, null, true);
            }
            if (answer.status() != 200 || !"COMPLETED".equals(word)) {
                return waiting(answer, answer.status() == 200 ? NONSENSE : code(answer, state, null));
            }
            // It says COMPLETED for failures too, but only then it has an error
            boolean failed = state.hasNonNull("error") || state.hasNonNull("error_type");
            return result(http.call(request(result).GET().build(), LARGEST_ANSWER), failed, text(state, "error_type"), resultField);
        } catch (TooLarge e) {
            return new Look(State.BROKEN, null, "answer-size", true);
        } catch (IOException e) {
            return new Look(State.WAITING, null, "no-answer", true);
        }
    }

    private Look result (Answer answer, boolean failed, String failure, String resultField) {
        int status = answer.status();
        JsonNode body = json(answer);
        if (status == 200) {
            String file = file(body, resultField);
            if (file == null) {
                return new Look(State.BROKEN, null, "no-file", true);
            }
            if (addresses.file(file) == null) {
                log.error("[CRITICAL] The AI company put a result at an address that is not in our list of its hosts");
                return new Look(State.BROKEN, null, "file-address", true);
            }
            return new Look(State.FINISHED, file, null, true);
        }
        String code = code(answer, body, failure);
        // Only server errors are never billed
        boolean paid = status < 500;
        if (isRefused(body)) {
            return new Look(State.REFUSED, null, REFUSED, paid);
        }
        // An error of the model has marks. Without them the queue itself has trouble, and the result may still be there.
        boolean ofModel = failed || body.path("detail").isArray() || body.hasNonNull("error_type")
                || answer.headers().firstValue("X-Fal-Error-Type").isPresent();
        if (ofModel || status == 422 || status == 499) {
            return new Look(State.BROKEN, null, code, paid);
        }
        if (status == 404) {
            return new Look(State.GONE, null, code, true);
        }
        return waiting(answer, code);
    }

    private static Look waiting (Answer answer, String code) {
        if (answer.status() == 401 || answer.status() == 403) {
            log.error("[CRITICAL] The AI company does not let us look at our work: {}", code);
        }
        return new Look(State.WAITING, null, code, true);
    }

    @Override
    public Cancelled cancel (Sent sent) {
        URI address = addresses.inQueue(sent.cancelUrl());
        if (address == null) {
            return Cancelled.YES;
        }
        try {
            return switch (http.call(request(address).PUT(BodyPublishers.noBody()).build(), LARGEST_ANSWER).status()) {
                case 200, 202, 404 -> Cancelled.YES;
                // Its answer for work that was already finished
                case 400 -> Cancelled.TOO_LATE;
                default -> Cancelled.UNKNOWN;
            };
        } catch (IOException e) {
            return Cancelled.UNKNOWN;
        }
    }

    @Override
    public byte[] download (String file, int atMostBytes) {
        URI address = addresses.file(file);
        if (address == null) {
            throw new DownloadFailed("file-address", false);
        }
        try {
            // Without our key: this is another server, and the file is public
            Answer answer = http.call(HttpRequest.newBuilder(address).GET().build(), atMostBytes);
            if (answer.status() != 200) {
                boolean again = answer.status() >= 500 || answer.status() == 429 || answer.status() == 408;
                throw new DownloadFailed("http-" + answer.status(), again);
            }
            if (answer.body().length == 0) {
                throw new DownloadFailed("empty", true);
            }
            return answer.body();
        } catch (TooLarge e) {
            throw new DownloadFailed("too-large", false);
        } catch (IOException e) {
            throw new DownloadFailed("no-answer", true);
        }
    }

    private HttpRequest.Builder request (URI address) {
        return HttpRequest.newBuilder(address).header("Authorization", "Key " + key);
    }

    private JsonNode json (Answer answer) {
        try {
            JsonNode json = mapper.readTree(answer.body());
            return json == null ? MissingNode.getInstance() : json;
        } catch (IOException e) {
            return MissingNode.getInstance();
        }
    }

    private static String text (JsonNode body, String name) {
        return body.path(name).textValue();
    }

    private static boolean isRefused (JsonNode body) {
        for (JsonNode problem : body.path("detail")) {
            if (REFUSED.equals(text(problem, "type"))) {
                return true;
            }
        }
        return false;
    }

    private static String code (Answer answer, JsonNode body, String failure) {
        for (String word : new String[]{text(body.path("detail").path(0), "type"), text(body, "error_type"),
                answer.headers().firstValue("X-Fal-Error-Type").orElse(null), failure}) {
            if (word != null && CODES.contains(word)) {
                return word;
            }
        }
        return "http-" + answer.status();
    }

    /** @param field such as video.url or images[0].url. Empty: the usual places. */
    private static String file (JsonNode body, String field) {
        for (String place : StringUtils.isBlank(field) ? List.of("video", "images", "image") : List.of(field)) {
            JsonNode found = body;
            for (String part : place.split("[.\\[\\]]+")) {
                found = found.isArray() && StringUtils.isNumeric(part) && part.length() < 4 ? found.path(Integer.parseInt(part)) : found.path(part);
            }
            found = found.isArray() ? found.path(0) : found;
            String address = found.isObject() ? text(found, "url") : found.textValue();
            if (address != null) {
                return address;
            }
        }
        return null;
    }
}
