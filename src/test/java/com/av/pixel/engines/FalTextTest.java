package com.av.pixel.engines;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.engines.TextModel.Said;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FalTextTest {

    private static final String WORDS = "a secret wish";
    private static final String GOOD = answer("Better words", "\"usage\":{\"cost\":0.00013}");

    private record Reply (int status, String body, int waitMillis) {
    }

    private record Asked (String method, String path, Map<String, String> headers, JsonNode body) {
        String model () {
            return body.path("model").asText();
        }
    }

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final List<Asked> asked = new CopyOnWriteArrayList<>();
    private final Deque<Reply> replies = new ArrayDeque<>();
    private HttpServer server;
    private FalText text;

    @BeforeEach
    void setUp () throws IOException {
        log.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(log);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, String.join(",", values)));
            asked.add(new Asked(exchange.getRequestMethod(), exchange.getRequestURI().toString(), headers, new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes())));
            Reply reply;
            synchronized (replies) {
                reply = replies.isEmpty() ? new Reply(200, GOOD, 0) : replies.poll();
            }
            try {
                Thread.sleep(reply.waitMillis());
            } catch (InterruptedException e) {
                return;
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        text = text("maker/usual, other/spare");
    }

    /** Whatever happened in a test, no words, answers, keys or addresses may be in the log. */
    @AfterEach
    void nothingPrivateWasLogged () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(log);
        server.stop(0);
        for (ILoggingEvent line : log.list) {
            for (String hidden : List.of(WORDS, "Better", "our rules", "http://", "test-key", "Exhausted")) {
                assertFalse(line.getFormattedMessage().contains(hidden) || line.getThrowableProxy() != null, line.getFormattedMessage());
            }
        }
    }

    private FalText text (String models) {
        return new FalText("test-key", "http://127.0.0.1:" + server.getAddress().getPort() + "/", models, List.of(Duration.ofMillis(1500), Duration.ofMillis(1500)));
    }

    private static String answer (String output, String more) {
        return "{\"output\":\"" + output + "\",\"reasoning\":null,\"error\":null,\"partial\":false," + more + "}";
    }

    private void next (int status, String body) {
        replies.add(new Reply(status, body, 0));
    }

    private Said ask () {
        return text.ask("our rules", WORDS, 400);
    }

    private long critical () {
        return log.list.stream().filter(line -> line.getFormattedMessage().startsWith("[CRITICAL]")).count();
    }

    @Test
    void sendsExactlyThis () throws Exception {
        assertEquals(new Said("Better words", 130), ask());
        assertEquals(1, asked.size());
        Asked one = asked.getFirst();
        assertEquals("POST /openrouter/router", one.method() + " " + one.path());
        assertEquals(new ObjectMapper().readTree("""
                {"model":"maker/usual","system_prompt":"our rules","prompt":"a secret wish","max_tokens":400,"reasoning":false,
                 "enable_safety_checker":true,"enable_web_search":false}"""), one.body());
        assertEquals(List.of("Key test-key", "application/json", "0", "1"), List.of(one.headers().get("Authorization"), one.headers().get("Content-Type"),
                one.headers().get("X-Fal-Store-IO"), one.headers().get("X-Fal-No-Retry")));
        assertTrue(log.list.isEmpty());
    }

    @Test
    void theCostIsRoundedUpAndHasAUsualValue () {
        for (Map.Entry<String, Long> cost : Map.of("\"usage\":{\"cost\":0.0001301}", 131L, "\"usage\":{\"cost\":1.3e-7}", 1L, "\"usage\":{\"cost\":0}", 0L,
                "\"usage\":{}", 1000L, "\"usage\":null", 1000L, "\"usage\":{\"cost\":\"free\"}", 1000L, "\"usage\":{\"cost\":-1}", 1000L).entrySet()) {
            next(200, answer("Better words", cost.getKey()));
            assertEquals(cost.getValue(), ask().micros(), cost.getKey());
        }
    }

    @Test
    void whatIsNoGoodAnswerGoesToTheSpareModelOnce () {
        for (String bad : List.of("{\"output\":\"Better half\",\"partial\":true}", "{\"output\":\"Better not\",\"error\":\"Better hidden\"}",
                "{\"output\":\"Better not\",\"error\":{\"code\":7}}", "{\"output\":\"  \"}", "{\"output\":null}", "{\"output\":[\"Better\"]}", "{}", "", "<html>Better</html>")) {
            asked.clear();
            next(200, bad);
            assertEquals("Better words", ask().text(), bad);
            assertEquals(List.of("maker/usual", "other/spare"), asked.stream().map(Asked::model).toList(), bad);

            asked.clear();
            next(200, bad);
            next(200, bad);
            assertNull(ask(), bad);
            assertEquals(2, asked.size(), "no third try");
        }
        assertEquals(0, critical());
    }

    @Test
    void anAnswerThatCannotBeUsedCostsToo () {
        next(200, "{\"output\":\"Better half\",\"partial\":true,\"usage\":{\"cost\":0.0002}}");
        assertEquals(330, ask().micros());
        next(200, "{\"output\":\"Better half\",\"partial\":true}");
        assertEquals(130, ask().micros());
        next(200, "{\"output\":\"\",\"usage\":{\"cost\":0.0002}}");
        next(200, "{\"output\":\"\",\"usage\":{\"cost\":0.0003}}");
        assertEquals(new Said(null, 500), ask());
    }

    @Test
    void onlyAProblemWithOurAccountIsCritical () {
        for (int status : new int[]{400, 404, 422, 429, 500, 503, 302}) {
            next(status, "{\"detail\":\"a secret wish\"}");
            assertEquals("Better words", ask().text());
        }
        assertEquals(0, critical());
        for (int status : new int[]{401, 402, 403}) {
            next(status, "{\"detail\":\"User is locked. Reason: Exhausted balance.\"}");
            next(status, "{\"detail\":\"User is locked. Reason: Exhausted balance.\"}");
            assertEquals(new Said(null, 0), ask(), "they refused it, so it cost nothing");
        }
        assertEquals(6, critical());
    }

    @Test
    void anAnswerThatTakesTooLongGoesToTheSpareModel () {
        replies.add(new Reply(200, GOOD, 3000));
        assertEquals("Better words", ask().text());
        assertEquals("other/spare", asked.getLast().model());
        replies.add(new Reply(200, GOOD, 3000));
        next(402, "");
        assertNull(ask(), "nobody knows what the first one cost");
        server.stop(0);
        assertEquals(new Said(null, 0), ask(), "it never arrived");
    }

    @Test
    void withoutAKeyOrAModelNothingIsSent () {
        assertEquals(new Said(null, 0), new FalText(" ", "http://127.0.0.1:" + server.getAddress().getPort(), "maker/usual", List.of(Duration.ofSeconds(1))).ask("a", WORDS, 1));
        assertEquals(new Said(null, 0), text("").ask("a", WORDS, 1));
        assertTrue(asked.isEmpty());
    }

    @Test
    void ourKeyGoesOnlyToAnHttpsAddress () {
        for (String address : List.of("http://fal.run", "", "fal.run", "ftp://fal.run", "http://localhost.example.com")) {
            assertThrows(IllegalArgumentException.class, () -> new FalText("k", address, "a"), address);
        }
        new FalText("k", "https://fal.run", "a");
        String message = assertThrows(IllegalArgumentException.class, () -> new FalText("k\ney", "https://fal.run", "a")).getMessage();
        assertFalse(message.contains("ey\"") || message.contains("k\n"));
    }
}
