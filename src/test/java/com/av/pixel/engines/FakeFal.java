package com.av.pixel.engines;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Behaves like the queue of fal on this computer and never costs anything. Tell it what to do with {@link #next} or
 * {@link #when}, then use {@link #url()} as engine.fal.queue and {@link #keysUrl()} as engine.fal.keys-url.
 */
public class FakeFal implements AutoCloseable {

    public enum Act {
        /** Finished at once */
        FINISH,
        /** Says in the queue, then in progress, for as many looks as {@link #slowLooks} says, or until {@link #finish} */
        SLOW,
        /** Never finishes. Cancelling works. */
        HANG,
        /** Never finishes by itself. After a cancel it finishes all the same. */
        IGNORE_CANCEL,
        /** The model refuses the content */
        REFUSE,
        /** The model breaks with 500 */
        BREAK,
        /** The model finishes without a file, answered as 422 */
        NO_MEDIA,
        /** Did not start in time */
        TOO_LATE,
        /** Finished, but the result is gone */
        LOSE,
        /** Finished, and the file answers with a redirect */
        REDIRECT,
        /** Takes the work and finishes it, but answers 502 */
        TAKE_BUT_502,
        /** Takes the work and finishes it, but the connection breaks before the answer */
        TAKE_BUT_CUT,
        /** Everything below does not take the work */
        BUSY_429, NO_MONEY_403, BAD_KEY_401, NO_MODEL_404, BAD_INPUT_422, REFUSE_AT_ONCE_422
    }

    public enum Hook { NONE, ONCE, TWICE, /** Only when the test calls {@link #sendHooks()} */ LATE }

    /** @param path without the query */
    public record Request (String method, String path, String query, Map<String, String> headers, byte[] body) {
        /** @param name in any case */
        public String header (String name) {
            return headers.get(name.toLowerCase());
        }
    }

    public static class Work {
        public final String id = UUID.randomUUID().toString();
        public final String endpoint;
        public final JsonNode input;
        public final String callback;
        public final Act act;
        private int looks;
        private boolean finished;
        private boolean cancelled;
        private boolean told;

        Work (String endpoint, JsonNode input, String callback, Act act) {
            this.endpoint = endpoint;
            this.input = input;
            this.callback = callback;
            this.act = act;
        }

        public synchronized boolean isFinished () {
            return finished;
        }

        public synchronized boolean isCancelled () {
            return cancelled;
        }
    }

    private record Rule (String text, Act act) {
    }

    private record Answer (int status, String body, Map<String, String> headers) {
        Answer (int status, String body) {
            this(status, body, Map.of());
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient client = HttpClient.newHttpClient();
    private final KeyPair keys;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<Integer> hookAnswers = new CopyOnWriteArrayList<>();
    private final Map<String, Work> works = new ConcurrentHashMap<>();
    private final List<Work> inOrder = new CopyOnWriteArrayList<>();
    private final Deque<Act> next = new ArrayDeque<>();
    private final List<Rule> rules = new CopyOnWriteArrayList<>();

    public volatile Hook hook = Hook.ONCE;
    public volatile String userId = "fake-user";
    public volatile int slowLooks = 2;
    /** While true, status, result, cancel and keys answer 503 */
    public volatile boolean down;
    /** Time for signatures */
    public volatile Clock clock = Clock.systemUTC();
    private volatile byte[] file = "a finished file".getBytes(StandardCharsets.UTF_8);
    private volatile String fileType = "video/mp4";

    public FakeFal () throws IOException {
        try {
            keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.start();
    }

    public String url () {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public String keysUrl () {
        return url() + "/.well-known/jwks.json";
    }

    /** For the next works, one each. Afterwards the rules count again. */
    public FakeFal next (Act... acts) {
        synchronized (next) {
            next.addAll(List.of(acts));
        }
        return this;
    }

    /** For every work whose endpoint or input (prompt, settings) contains this text. The first fitting rule counts. */
    public FakeFal when (String text, Act act) {
        rules.add(new Rule(text, act));
        return this;
    }

    /** The answer has the shape of a video or a picture, depending on the type. */
    public FakeFal file (byte[] file, String type) {
        this.file = file;
        this.fileType = type;
        return this;
    }

    /** Every request that arrived, in order. */
    public List<Request> requests () {
        return List.copyOf(requests);
    }

    public List<Request> submits () {
        return requests.stream().filter(request -> request.method().equals("POST")).toList();
    }

    /** All work it took, in order: what we would pay for. */
    public List<Work> works () {
        return List.copyOf(inOrder);
    }

    /** What our server answered to its messages. */
    public List<Integer> hookAnswers () {
        return List.copyOf(hookAnswers);
    }

    /** Ends a work that is slow or hangs. */
    public void finish (String requestId) {
        Work work = works.get(requestId);
        if (complete(work) && (hook == Hook.ONCE || hook == Hook.TWICE)) {
            threads.execute(() -> tell(work, hook == Hook.TWICE ? 2 : 1));
        }
    }

    /** Sends the message for everything that is finished and was not told yet. Returns when our server has answered. */
    public void sendHooks () {
        for (Work work : inOrder) {
            if (work.isFinished()) {
                tell(work, 1);
            }
        }
    }

    /** Headers of a signed message, for tests that call our controller themselves. */
    public Map<String, String> sign (String requestId, byte[] body) {
        String timestamp = String.valueOf(clock.millis() / 1000);
        try {
            String message = String.join("\n", requestId, userId, timestamp,
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(keys.getPrivate());
            signature.update(message.getBytes(StandardCharsets.UTF_8));
            return Map.of("X-Fal-Webhook-Request-Id", requestId, "X-Fal-Webhook-User-Id", userId,
                    "X-Fal-Webhook-Timestamp", timestamp, "X-Fal-Webhook-Signature", HexFormat.of().formatHex(signature.sign()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the message about this work says. */
    public byte[] hookBody (Work work) {
        Answer result = result(work);
        String body = "{\"request_id\":\"" + work.id + "\",\"gateway_request_id\":\"" + work.id + "\",\"status\":\""
                + (result.status() == 200 ? "OK" : "ERROR") + "\"" + (result.status() == 200 ? "" : ",\"error\":\"Invalid status code: " + result.status() + "\"")
                + ",\"payload\":" + result.body() + "}";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void close () {
        server.stop(0);
        threads.shutdownNow();
        client.shutdownNow();
    }

    private void handle (HttpExchange exchange) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), String.join(",", values)));
        URI uri = exchange.getRequestURI();
        Request request = new Request(exchange.getRequestMethod(), uri.getPath(), uri.getRawQuery(), headers,
                exchange.getRequestBody().readAllBytes());
        requests.add(request);
        if (request.path().startsWith("/files/")) {
            sendFile(exchange, request.path());
            return;
        }
        Answer answer = answer(request);
        if (answer == null) {
            exchange.close();
            return;
        }
        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        answer.headers().forEach(exchange.getResponseHeaders()::set);
        exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private void sendFile (HttpExchange exchange, String path) throws IOException {
        Work work = works.get(path.replaceAll("^/files/(real/)?|\\..*$", ""));
        if (work == null) {
            exchange.sendResponseHeaders(404, -1);
        } else if (work.act == Act.REDIRECT && !path.startsWith("/files/real/")) {
            exchange.getResponseHeaders().set("Location", url() + "/files/real/" + work.id);
            exchange.sendResponseHeaders(302, -1);
        } else {
            exchange.getResponseHeaders().set("Content-Type", fileType);
            exchange.sendResponseHeaders(200, file.length == 0 ? -1 : file.length);
            if (file.length > 0) {
                exchange.getResponseBody().write(file);
            }
        }
        exchange.close();
    }

    /** @return null to break the connection */
    private Answer answer (Request request) throws IOException {
        if (request.path().equals("/.well-known/jwks.json")) {
            if (down) {
                return new Answer(503, "");
            }
            byte[] encoded = keys.getPublic().getEncoded();
            byte[] raw = new byte[32];
            System.arraycopy(encoded, encoded.length - 32, raw, 0, 32);
            return new Answer(200, "{\"keys\":[{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"kid\":\"fake\",\"use\":\"sig\",\"x\":\""
                    + Base64.getUrlEncoder().encodeToString(raw) + "\"}]}");
        }
        String key = request.header("Authorization");
        if (key == null || !key.startsWith("Key ")) {
            return new Answer(401, "{\"detail\":\"Authentication is required\"}");
        }
        int at = request.path().indexOf("/requests/");
        if (at < 0) {
            return request.method().equals("POST") ? submit(request) : new Answer(405, "{\"detail\":\"Method Not Allowed\"}");
        }
        if (down) {
            return new Answer(503, "<html>upstream</html>");
        }
        String[] parts = request.path().substring(at + "/requests/".length()).split("/");
        Work work = works.get(parts[0]);
        if (work == null || !request.path().substring(0, at).equals("/" + app(work.endpoint))) {
            return new Answer(404, "{\"status\":\"NOT_FOUND\"}");
        }
        if (parts.length == 1) {
            return work.isFinished() ? result(work) : new Answer(400, "{\"detail\":\"Request is still in progress\",\"request_id\":\"" + work.id + "\"}");
        }
        return parts[1].equals("cancel") && request.method().equals("PUT") ? cancel(work) : status(work);
    }

    private Answer submit (Request request) throws IOException {
        String endpoint = request.path().substring(1);
        JsonNode input = MAPPER.readTree(request.body());
        Act act = choose(endpoint + " " + input);
        switch (act) {
            case BUSY_429 -> {
                return new Answer(429, "{\"detail\":\"Too many requests\"}");
            }
            case NO_MONEY_403 -> {
                return new Answer(403, "{\"detail\":\"User is locked. Reason: Exhausted balance.\"}");
            }
            case BAD_KEY_401 -> {
                return new Answer(401, "{\"detail\":\"No user found for Key ID and Secret\",\"type\":\"rejected_key\"}");
            }
            case NO_MODEL_404 -> {
                return new Answer(404, "{\"detail\":\"Application not found\"}");
            }
            case BAD_INPUT_422 -> {
                return new Answer(422, problem("missing", input));
            }
            case REFUSE_AT_ONCE_422 -> {
                return new Answer(422, problem("content_policy_violation", input));
            }
            default -> {
            }
        }
        String callback = request.query() == null || !request.query().startsWith("fal_webhook=") ? null
                : URLDecoder.decode(request.query().substring("fal_webhook=".length()), StandardCharsets.UTF_8);
        Work work = new Work(endpoint, input, callback, act);
        works.put(work.id, work);
        inOrder.add(work);
        if (act != Act.SLOW && act != Act.HANG && act != Act.IGNORE_CANCEL) {
            finish(work.id);
        }
        if (act == Act.TAKE_BUT_502) {
            return new Answer(502, "<html>Bad gateway</html>");
        }
        if (act == Act.TAKE_BUT_CUT) {
            return null;
        }
        String base = url() + "/" + app(endpoint) + "/requests/" + work.id;
        return new Answer(200, "{\"request_id\":\"" + work.id + "\",\"response_url\":\"" + base + "\",\"status_url\":\"" + base
                + "/status\",\"cancel_url\":\"" + base + "/cancel\",\"queue_position\":0}");
    }

    private Act choose (String text) {
        synchronized (next) {
            if (!next.isEmpty()) {
                return next.poll();
            }
        }
        return rules.stream().filter(rule -> text.contains(rule.text())).map(Rule::act).findFirst().orElse(Act.FINISH);
    }

    private Answer status (Work work) {
        int looks;
        synchronized (work) {
            looks = ++work.looks;
        }
        if (work.act == Act.SLOW && looks > slowLooks) {
            finish(work.id);
        }
        String start = "{\"request_id\":\"" + work.id + "\",\"status\":\"";
        if (!work.isFinished()) {
            return new Answer(202, start + (looks == 1 ? "IN_QUEUE\",\"queue_position\":1}" : "IN_PROGRESS\",\"logs\":[]}"));
        }
        Answer result = result(work);
        return new Answer(200, start + "COMPLETED\",\"logs\":[]" + (result.status() == 200 || result.status() == 404 ? ""
                : ",\"error\":\"Invalid status code: " + result.status() + "\"") + "}");
    }

    private Answer result (Work work) {
        if (work.isCancelled() && work.act != Act.IGNORE_CANCEL) {
            return new Answer(499, "{\"detail\":\"Request was cancelled\",\"error_type\":\"client_cancelled\"}");
        }
        return switch (work.act) {
            case REFUSE -> new Answer(422, problem("content_policy_violation", work.input));
            case NO_MEDIA -> new Answer(422, problem("no_media_generated", work.input));
            case BREAK -> new Answer(500, "{\"detail\":\"Internal error for " + work.id + "\",\"error_type\":\"runner_server_error\"}",
                    Map.of("X-Fal-Error-Type", "runner_server_error"));
            case TOO_LATE -> new Answer(504, "{\"detail\":\"Request timed out\",\"error_type\":\"startup_timeout\"}",
                    Map.of("X-Fal-Error-Type", "startup_timeout", "X-Fal-Request-Timeout-Type", "user"));
            case LOSE -> new Answer(404, "{\"detail\":\"Request not found\"}");
            default -> {
                boolean video = fileType.startsWith("video/");
                String address = "{\"url\":\"" + url() + "/files/" + work.id + (video ? ".mp4" : ".png") + "\"}";
                yield new Answer(200, video ? "{\"video\":" + address + "}" : "{\"images\":[" + address + "]}");
            }
        };
    }

    private Answer cancel (Work work) {
        boolean waited;
        synchronized (work) {
            if (work.finished) {
                return new Answer(400, "{\"status\":\"ALREADY_COMPLETED\"}");
            }
            work.cancelled = true;
            waited = work.looks < 2;
        }
        finish(work.id);
        return waited ? new Answer(200, "{\"status\":\"OK\"}") : new Answer(202, "{\"status\":\"CANCELLATION_REQUESTED\"}");
    }

    private boolean complete (Work work) {
        synchronized (work) {
            boolean first = !work.finished;
            work.finished = true;
            return first;
        }
    }

    private void tell (Work work, int times) {
        synchronized (work) {
            if (work.told || work.callback == null) {
                return;
            }
            work.told = true;
        }
        byte[] body = hookBody(work);
        for (int i = 0; i < times; i++) {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(work.callback)).header("Content-Type", "application/json");
            sign(work.id, body).forEach(request::header);
            try {
                hookAnswers.add(client.send(request.POST(BodyPublishers.ofByteArray(body)).build(), BodyHandlers.discarding()).statusCode());
            } catch (IOException e) {
                hookAnswers.add(0);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Like the real one, it repeats what the user wrote. */
    private static String problem (String type, JsonNode input) {
        return "{\"detail\":[{\"loc\":[\"body\",\"prompt\"],\"msg\":\"About: " + input.path("prompt").asText().replaceAll("[^A-Za-z0-9 ]", "")
                + "\",\"type\":\"" + type + "\",\"input\":" + input + "}]}";
    }

    private static String app (String endpoint) {
        String[] parts = endpoint.split("/");
        return parts[0] + "/" + parts[1];
    }
}
