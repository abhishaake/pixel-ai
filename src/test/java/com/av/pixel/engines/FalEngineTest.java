package com.av.pixel.engines;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.engines.Engine.Cancelled;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.NotSent;
import com.av.pixel.engines.Engine.NotSent.Why;
import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.engines.Engine.Work;
import com.av.pixel.engines.FakeFal.Act;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FalEngineTest {

    private static final String PROMPT = "a secret wish";
    private static final String ENDPOINT = "acme/painter/v2/image-to-video";
    private static final String CALLBACK = "https://our.server/api/v2/callbacks/fal/am9i/s3cr3t?a=b&c=d";

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final List<HttpServer> servers = new ArrayList<>();
    private FakeFal fal;
    private FalEngine engine;

    @BeforeEach
    void setUp () throws IOException {
        log.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(log);
        fal = new FakeFal();
        fal.hook = FakeFal.Hook.NONE;
        engine = engine(fal.url());
    }

    /** Whatever happened in a test, nothing private may be in the log. */
    @AfterEach
    void nothingPrivateWasLogged () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(log);
        fal.close();
        servers.forEach(server -> server.stop(0));
        for (ILoggingEvent line : log.list) {
            String text = line.getFormattedMessage() + (line.getThrowableProxy() == null ? "" : line.getThrowableProxy().getMessage());
            for (String hidden : List.of(PROMPT, "http://", "https://", "s3cr3t", "test-key", "acme", "Exhausted")) {
                assertFalse(text.contains(hidden), text);
            }
        }
    }

    @Test
    void sendsTheWorkWithAllHeadersThatProtectMoneyAndPrivacy () throws Exception {
        Sent sent = engine.send(work(CALLBACK));

        FakeFal.Request request = fal.submits().getFirst();
        assertEquals("/" + ENDPOINT, request.path());
        assertEquals("fal_webhook=https%3A%2F%2Four.server%2Fapi%2Fv2%2Fcallbacks%2Ffal%2Fam9i%2Fs3cr3t%3Fa%3Db%26c%3Dd", request.query());
        assertEquals(Map.of("prompt", PROMPT, "duration", 5), new ObjectMapper().readValue(request.body(), Map.class));
        assertEquals("Key test-key", request.header("Authorization"));
        assertEquals("application/json", request.header("Content-Type"));
        assertEquals("0", request.header("X-Fal-Store-IO"));
        assertEquals("{\"expiration_duration_seconds\":3600}", request.header("X-Fal-Object-Lifecycle-Preference"));
        assertEquals("1", request.header("X-Fal-No-Retry"));
        assertEquals("true", request.header("x-app-fal-disable-fallback"));
        assertEquals("240", request.header("X-Fal-Request-Start-Timeout"));

        assertEquals(fal.works().getFirst().id, sent.requestId());
        assertEquals(fal.url() + "/acme/painter/requests/" + sent.requestId(), sent.resultUrl());
    }

    @Test
    void sendsNoCallbackWhenThereIsNone () throws Exception {
        engine.send(work(null));
        assertNull(fal.submits().getFirst().query());
    }

    @Test
    void everyAnswerToASubmitHasItsOwnMeaning () {
        for (Map.Entry<Act, Why> expected : Map.of(Act.BUSY_429, Why.TRY_AGAIN, Act.NO_MONEY_403, Why.ACCOUNT, Act.BAD_KEY_401, Why.ACCOUNT,
                Act.NO_MODEL_404, Why.NEVER, Act.BAD_INPUT_422, Why.NEVER, Act.REFUSE_AT_ONCE_422, Why.REFUSED,
                Act.TAKE_BUT_502, Why.UNKNOWN, Act.TAKE_BUT_CUT, Why.UNKNOWN).entrySet()) {
            int before = fal.submits().size();
            fal.next(expected.getKey());
            NotSent problem = notSent(engine, work(null));
            assertEquals(expected.getValue(), problem.why(), expected.getKey().name());
            assertTrue(problem.getMessage().matches("[a-z0-9_-]+") && problem.getCause() == null, problem.getMessage());
            assertEquals(before + 1, fal.submits().size(), "sent once, never repeated by itself: " + expected.getKey());
        }
        assertEquals(2, fal.works().size());
    }

    @Test
    void keyAndBalanceProblemsAreCritical () {
        fal.next(Act.NO_MONEY_403);
        notSent(engine, work(null));
        assertTrue(log.list.stream().anyMatch(line -> line.getFormattedMessage().startsWith("[CRITICAL]")));
    }

    @Test
    void nobodyListeningMeansSurelyNotSent () throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        assertEquals(Why.TRY_AGAIN, notSent(engine("http://127.0.0.1:" + port), work(null)).why());
    }

    @Test
    void noAnswerInTimeMeansNobodyKnows () {
        String silent = server(exchange -> sleep());
        assertEquals(Why.UNKNOWN, notSent(engine(silent), work(null)).why());
    }

    @Test
    void theTimeLimitAlsoCountsForASlowBody () {
        String dripping = server(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            for (int i = 0; i < 100; i++) {
                exchange.getResponseBody().write(' ');
                exchange.getResponseBody().flush();
                Thread.sleep(50);
            }
        });
        long start = System.nanoTime();
        assertEquals(Why.UNKNOWN, notSent(engine(dripping), work(null)).why());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 3_000);
        assertThrows(DownloadFailed.class, () -> engine(dripping).download(dripping + "/file", 1_000));
    }

    @Test
    void realCallsEndWithinFortySeconds () {
        assertTrue(EngineHttp.TOTAL.compareTo(Duration.ofSeconds(40)) <= 0);
        assertEquals(Duration.ofSeconds(5), EngineHttp.CONNECT);
    }

    @Test
    void addressesOutsideTheQueueAreNotUsed () {
        for (String elsewhere : List.of("https://evil.example/x", "http://127.0.0.1:1/x", "")) {
            String strange = server(exchange -> answer(exchange, 200, "{\"request_id\":\"r1\",\"status_url\":\"" + elsewhere
                    + "\",\"response_url\":\"" + elsewhere + "\",\"cancel_url\":\"" + elsewhere + "\"}"));
            assertEquals(Why.UNKNOWN, notSent(engine(strange), work(null)).why());
        }
        // Our key must not follow such an address later either
        Sent foreign = new Sent("r1", fal.url() + ".evil.example/s", fal.url() + "9/r", fal.url() + "@evil.example/c");
        assertEquals(State.GONE, engine.look(foreign, null).state());
        assertEquals(Cancelled.YES, engine.cancel(foreign));
        assertEquals(State.GONE, engine.look(new Sent("r1", null, null, null), null).state());
        assertEquals(List.of(), fal.requests());
    }

    @Test
    void workThatCannotBeWrittenIsNotSent () {
        for (String endpoint : new String[]{null, "", "painter", "acme/../admin", "acme/painter?x=1", "/acme/painter", "acme//painter", "acme/pain ter"}) {
            assertEquals(Why.NEVER, notSent(engine, new Work(endpoint, Map.of(), null, Duration.ofMinutes(4))).why(), endpoint);
        }
        assertEquals(Why.NEVER, notSent(engine, new Work(ENDPOINT, Map.of("x", new Object()), null, Duration.ofMinutes(4))).why());
        assertEquals(Why.NEVER, notSent(engine, new Work(ENDPOINT, Map.of(), null, null)).why());
        assertEquals(List.of(), fal.requests());
    }

    @Test
    void waitsUntilItIsFinishedAndThenReadsTheFile () throws Exception {
        fal.next(Act.SLOW);
        Sent sent = engine.send(work(null));
        assertEquals(State.WAITING, engine.look(sent, null).state());
        assertEquals(State.WAITING, engine.look(sent, null).state());
        Look look = engine.look(sent, null);
        assertEquals(new Look(State.FINISHED, fal.url() + "/files/" + sent.requestId() + ".mp4", null, true), look);
        assertArrayEquals("a finished file".getBytes(StandardCharsets.UTF_8), engine.download(look.file(), 15));
        FakeFal.Request download = fal.requests().getLast();
        assertNull(download.header("Authorization"), "the file server must not get our key");
    }

    @Test
    void failuresOfAModelAreToldApart () throws Exception {
        assertEquals(new Look(State.REFUSED, null, "content_policy_violation", true), lookAfter(Act.REFUSE));
        assertEquals(new Look(State.BROKEN, null, "no_media_generated", true), lookAfter(Act.NO_MEDIA));
        assertEquals(new Look(State.BROKEN, null, "runner_server_error", false), lookAfter(Act.BREAK));
        assertEquals(new Look(State.BROKEN, null, "startup_timeout", false), lookAfter(Act.TOO_LATE));
        assertEquals(new Look(State.GONE, null, "http-404", true), lookAfter(Act.LOSE));
    }

    @Test
    void aWorkItDoesNotKnowIsGone () throws Exception {
        Sent sent = engine.send(work(null));
        String other = sent.requestId().substring(1) + "0";
        assertEquals(State.GONE, engine.look(engine.find(ENDPOINT, other), null).state());
    }

    @Test
    void troubleOfTheQueueIsNotAFailureOfTheWork () throws Exception {
        Sent sent = engine.send(work(null));
        fal.down = true;
        assertEquals(State.WAITING, engine.look(sent, null).state());
        fal.down = false;
        assertEquals(State.FINISHED, engine.look(sent, null).state());
        fal.close();
        assertEquals(State.WAITING, engine.look(sent, null).state());
    }

    @Test
    void anErrorOfTheResultAddressCountsOnlyWhenTheModelMadeIt () {
        String completed = "{\"status\":\"COMPLETED\"}";
        String failed = "{\"status\":\"COMPLETED\",\"error\":\"x\",\"error_type\":\"runner_disconnected\"}";
        assertEquals(new Look(State.WAITING, null, "http-502", true), lookAt(completed, 502, "<html>"));
        assertEquals(new Look(State.WAITING, null, "http-500", true), lookAt(completed, 500, "{\"detail\":\"text\"}"));
        assertEquals(new Look(State.BROKEN, null, "runner_disconnected", false), lookAt(failed, 503, "<html>"));
        assertEquals(new Look(State.BROKEN, null, "downstream_service_error", false),
                lookAt(completed, 500, "{\"detail\":[{\"type\":\"downstream_service_error\"}]}"));
        assertEquals(new Look(State.WAITING, null, "http-400", true), lookAt(completed, 400, "{\"detail\":\"Request is still in progress\"}"));
        assertEquals(new Look(State.BROKEN, null, "bad_request", true), lookAt(completed, 400, "{\"detail\":\"x\",\"error_type\":\"bad_request\"}"));
        assertEquals(new Look(State.BROKEN, null, "http-422", true), lookAt(completed, 422, "{\"detail\":\"only text\"}"));
        assertEquals(new Look(State.WAITING, null, "http-403", true), lookAt(completed, 403, "{\"detail\":\"locked\"}"));
        assertEquals(new Look(State.WAITING, null, "http-302", true), lookAt(completed, 302, ""));
    }

    /** Really being made has no code. Then the owner is only told about the other. */
    @Test
    void aLookThatSaysNothingWeKnowIsNotTheSameAsBeingMade () {
        assertEquals(new Look(State.WAITING, null, null, true), lookAt("{\"status\":\"IN_QUEUE\",\"queue_position\":3}", 200, ""));
        assertEquals(new Look(State.WAITING, null, null, true), lookAt("{\"status\":\"IN_PROGRESS\"}", 200, ""));
        for (String nonsense : List.of("<html>", "", "[]", "7", "{}", "{\"status\":7}", "{\"status\":\"SOON\"}")) {
            assertEquals(new Look(State.WAITING, null, "answer", true), lookAt(nonsense, 200, ""), nonsense);
        }
    }

    @Test
    void wordsOfFalNeverBecomeACode () {
        Look look = lookAt("{\"status\":\"COMPLETED\"}", 422, "{\"detail\":[{\"type\":\"" + PROMPT + "\",\"msg\":\"" + PROMPT + "\"}]}");
        assertEquals(new Look(State.BROKEN, null, "http-422", true), look);
        assertEquals("http-400", notSent(engine(server(exchange -> answer(exchange, 400, "{\"error_type\":\"secret\"}"))), work(null)).getMessage());
    }

    @Test
    void findsTheFileInAllShapes () {
        String file = "http://localhost:1/f";
        for (Map.Entry<String, String> answer : Map.of("{\"video\":{\"url\":\"FILE\"}}", "", "{\"images\":[{\"url\":\"FILE\"}]}", "",
                "{\"image\":{\"url\":\"FILE\"}}", "", "{\"out\":{\"clips\":[{\"x\":1},{\"link\":\"FILE\"}]}}", "out.clips[1].link",
                "{\"images\":[],\"result\":{\"url\":\"FILE\"}}", "result", "{\"files\":[\"FILE\"]}", "files[0]").entrySet()) {
            Look look = lookAt("{\"status\":\"COMPLETED\"}", 200, answer.getKey().replace("FILE", file), answer.getValue());
            assertEquals(new Look(State.FINISHED, file, null, true), look, answer.getKey());
        }
        for (String nothing : List.of("{}", "{\"images\":[]}", "{\"video\":null}", "not json", "")) {
            assertEquals(new Look(State.BROKEN, null, "no-file", true), lookAt("{\"status\":\"COMPLETED\"}", 200, nothing), nothing);
        }
        assertEquals(new Look(State.BROKEN, null, "file-address", true),
                lookAt("{\"status\":\"COMPLETED\"}", 200, "{\"video\":{\"url\":\"https://evil.example/f\"}}"));
    }

    @Test
    void cancelSaysWhetherTheResultIsThere () throws Exception {
        fal.next(Act.HANG, Act.HANG, Act.FINISH, Act.IGNORE_CANCEL);
        Sent waiting = engine.send(work(null));
        assertEquals(Cancelled.YES, engine.cancel(waiting));
        assertEquals("PUT", fal.requests().getLast().method());
        assertEquals(new Look(State.BROKEN, null, "client_cancelled", true), engine.look(waiting, null));

        Sent running = engine.send(work(null));
        engine.look(running, null);
        engine.look(running, null);
        assertEquals(Cancelled.YES, engine.cancel(running));
        assertTrue(fal.works().get(1).isCancelled());

        Sent finished = engine.send(work(null));
        assertEquals(Cancelled.TOO_LATE, engine.cancel(finished));
        assertEquals(State.FINISHED, engine.look(finished, null).state());

        Sent stubborn = engine.send(work(null));
        assertEquals(Cancelled.YES, engine.cancel(stubborn));
        assertEquals(State.FINISHED, engine.look(stubborn, null).state());

        fal.close();
        assertEquals(Cancelled.UNKNOWN, engine.cancel(finished), "no answer says nothing");
    }

    @Test
    void troubleDuringACancelIsNotACancel () throws Exception {
        AtomicInteger status = new AtomicInteger();
        HttpServer queue = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        queue.createContext("/", exchange -> {
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        queue.start();
        try {
            String url = "http://127.0.0.1:" + queue.getAddress().getPort();
            FalEngine there = new FalEngine("stand-in", url, "fal.media");
            Sent sent = new Sent("r1", url + "/status", url, url + "/cancel");
            Map.of(200, Cancelled.YES, 202, Cancelled.YES, 404, Cancelled.YES, 400, Cancelled.TOO_LATE, 401, Cancelled.UNKNOWN, 403, Cancelled.UNKNOWN,
                    429, Cancelled.UNKNOWN, 500, Cancelled.UNKNOWN, 503, Cancelled.UNKNOWN).forEach((code, expected) -> {
                        status.set(code);
                        assertEquals(expected, there.cancel(sent), "http " + code);
                    });
        } finally {
            queue.stop(0);
        }
    }

    @Test
    void doesNotFollowARedirectOfTheFile () throws Exception {
        fal.next(Act.REDIRECT);
        Look look = engine.look(engine.send(work(null)), null);
        DownloadFailed problem = assertThrows(DownloadFailed.class, () -> engine.download(look.file(), 1_000));
        assertEquals("http-302", problem.getMessage());
        assertFalse(problem.isWorthTryingAgain());
        assertFalse(fal.requests().getLast().path().startsWith("/files/real/"));
    }

    @Test
    void readsNoMoreThanAllowed () throws Exception {
        Look look = engine.look(engine.send(work(null)), null);
        DownloadFailed problem = assertThrows(DownloadFailed.class, () -> engine.download(look.file(), 14));
        assertEquals("too-large", problem.getMessage());
        assertFalse(problem.isWorthTryingAgain());

        String endless = server(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            byte[] part = new byte[64 * 1024];
            while (true) {
                exchange.getResponseBody().write(part);
            }
        });
        assertEquals("too-large", assertThrows(DownloadFailed.class, () -> engine(endless).download(endless + "/f", 1_000_000)).getMessage());
    }

    @Test
    void badDownloadsSayWhetherToTryAgain () throws Exception {
        String broken = server(exchange -> answer(exchange, Integer.parseInt(exchange.getRequestURI().getPath().substring(1)), ""));
        for (Map.Entry<String, Boolean> expected : Map.of("/503", true, "/429", true, "/200", true, "/404", false, "/403", false).entrySet()) {
            DownloadFailed problem = assertThrows(DownloadFailed.class, () -> engine(broken).download(broken + expected.getKey(), 10));
            assertEquals(expected.getValue(), problem.isWorthTryingAgain(), expected.getKey());
            assertNull(problem.getCause());
        }
    }

    @Test
    void onlyFilesOfFalOverHttps () {
        FalAddresses real = new FalAddresses("https://queue.fal.run", "fal.media, files.example");
        for (String good : List.of("https://fal.media/f.mp4", "https://v3b.fal.media/files/a/b.mp4?x=1", "https://V3.FAL.MEDIA:443/a", "https://a.files.example/a")) {
            assertNotNull(real.file(good), good);
        }
        for (String bad : new String[]{null, "", "file:///etc/passwd", "http://fal.media/f", "https://evilfal.media/f", "https://fal.media.evil.example/f",
                "https://fal.media@evil.example/f", "https://me:x@fal.media/f", "https://fal.media:8443/f", "http://localhost/f", "http://127.0.0.1/f",
                "https://169.254.169.254/latest", "data:video/mp4;base64,AAAA", "https://fal media/f"}) {
            assertNull(real.file(bad), bad);
        }
        assertThrows(DownloadFailed.class, () -> new FalEngine("k", "https://queue.fal.run", "fal.media").download(fal.url() + "/files/x", 10));
        assertEquals(List.of(), fal.requests());
        assertNull(new FalAddresses("https://queue.fal.run", " ,").file("https://anything.example/f"));
    }

    @Test
    void theQueueNeedsHttpsUnlessItIsAStandInOnThisComputer () {
        assertTrue(new FalAddresses("http://localhost:8830/", "").isLocal());
        assertFalse(new FalAddresses("https://queue.fal.run", "").isLocal());
        for (String bad : new String[]{null, "", "http://queue.fal.run", "http://localhost.evil.example", "http://localhost@evil.example", "queue.fal.run"}) {
            assertThrows(IllegalArgumentException.class, () -> new FalAddresses(bad, "fal.media"), bad);
        }
    }

    @Test
    void addressesCanBeMadeFromTheIdOfALostAnswer () throws Exception {
        fal.next(Act.TAKE_BUT_502);
        notSent(engine, work(null));
        Sent found = engine.find(ENDPOINT, fal.works().getFirst().id);
        assertEquals(State.FINISHED, engine.look(found, null).state());
        assertEquals(Cancelled.TOO_LATE, engine.cancel(found));
        assertEquals(fal.url() + "/workflows/me/flow/requests/r1", engine.find("workflows/me/flow", "r1").resultUrl());
        assertNull(engine.find(ENDPOINT, "../../x"));
        assertNull(engine.find(ENDPOINT, null));
        assertNull(engine.find("painter", "r1"));
    }

    @Test
    void isOffWithoutAKeyAndNeverRepeatsABadOne () {
        FalEngine off = new FalEngine(" ", fal.url(), "");
        assertFalse(off.isOn());
        assertEquals(Why.ACCOUNT, notSent(off, work(null)).why());
        assertEquals(List.of(), fal.requests());
        IllegalArgumentException problem = assertThrows(IllegalArgumentException.class, () -> new FalEngine("abc\ndef", fal.url(), ""));
        assertFalse(problem.getMessage().contains("abc"));
    }

    private Look lookAfter (Act act) throws NotSent {
        fal.next(act);
        return engine.look(engine.send(work(null)), null);
    }

    private Look lookAt (String state, int status, String body) {
        return lookAt(state, status, body, null);
    }

    private Look lookAt (String state, int status, String body, String field) {
        String queue = server(exchange -> {
            boolean asksState = exchange.getRequestURI().getPath().endsWith("/status");
            answer(exchange, asksState ? 200 : status, asksState ? state : body);
        });
        FalEngine engine = engine(queue);
        return engine.look(engine.find(ENDPOINT, "r1"), field);
    }

    private static Work work (String callback) {
        return new Work(ENDPOINT, Map.of("prompt", PROMPT, "duration", 5), callback, Duration.ofMinutes(4));
    }

    private static FalEngine engine (String queue) {
        return new FalEngine("test-key", queue, "fal.media", new EngineHttp(Duration.ofSeconds(1), Duration.ofMillis(700)));
    }

    private static NotSent notSent (FalEngine engine, Work work) {
        return assertThrows(NotSent.class, () -> engine.send(work));
    }

    private interface Handler {
        void handle (HttpExchange exchange) throws Exception;
    }

    private String server (Handler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                try {
                    handler.handle(exchange);
                } catch (Exception e) {
                    // The engine closed the connection
                } finally {
                    exchange.close();
                }
            });
            server.start();
            servers.add(server);
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void answer (HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
    }

    private static void sleep () throws InterruptedException {
        Thread.sleep(2_000);
    }
}
