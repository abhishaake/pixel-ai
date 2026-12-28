package com.av.pixel.engines;

import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.engines.Engine.Work;
import com.av.pixel.engines.FakeFal.Act;
import com.av.pixel.engines.FakeFal.Hook;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The stand-in must be trustworthy, because the tests of the jobs believe it. */
class FakeFalTest {

    private final BlockingQueue<Boolean> messages = new LinkedBlockingQueue<>();
    private FakeFal fal;
    private FalEngine engine;
    private HttpServer ours;

    @BeforeEach
    void setUp () throws IOException {
        fal = new FakeFal();
        engine = new FalEngine("test-key", fal.url(), "");
        FalSignature signature = new FalSignature(fal.keysUrl(), "fake-user", fal.url());
        ours = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        ours.createContext("/hook/s3cr3t", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            var headers = exchange.getRequestHeaders();
            messages.add(signature.isGood(headers.getFirst("X-Fal-Webhook-Request-Id"), headers.getFirst("X-Fal-Webhook-User-Id"),
                    headers.getFirst("X-Fal-Webhook-Timestamp"), headers.getFirst("X-Fal-Webhook-Signature"), body));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        ours.start();
    }

    @AfterEach
    void tearDown () {
        fal.close();
        ours.stop(0);
    }

    @Test
    void sendsSignedMessagesOnceOrTwiceOrLate () throws Exception {
        send("one");
        assertEquals(true, messages.poll(5, TimeUnit.SECONDS));
        fal.hook = Hook.TWICE;
        send("two");
        assertEquals(true, messages.poll(5, TimeUnit.SECONDS));
        assertEquals(true, messages.poll(5, TimeUnit.SECONDS));
        fal.hook = Hook.LATE;
        send("three");
        assertNull(messages.poll());
        fal.sendHooks();
        fal.sendHooks();
        assertEquals(true, messages.poll());
        assertNull(messages.poll());
        assertEquals(List.of(200, 200, 200, 200), fal.hookAnswers());
    }

    @Test
    void aLostAnswerStillBringsAMessage () throws InterruptedException {
        fal.next(Act.TAKE_BUT_502);
        assertThrows(Engine.NotSent.class, () -> send("x"));
        assertTimely(messages);
    }

    @Test
    void choosesByOrderFirstAndThenByWords () throws Exception {
        fal.hook = Hook.NONE;
        fal.when("nude", Act.REFUSE).when("768p", Act.BREAK).next(Act.HANG);
        assertEquals(State.WAITING, engine.look(send("nude"), null).state());
        assertEquals(State.REFUSED, engine.look(send("nude"), null).state());
        assertEquals(State.BROKEN, engine.look(engine.send(new Work("acme/painter", Map.of("size", "768p"), null, Duration.ofMinutes(1))), null).state());
        assertEquals(State.FINISHED, engine.look(send("fine"), null).state());
    }

    @Test
    void whatHangsCanBeFinishedByTheTest () throws Exception {
        fal.hook = Hook.ONCE;
        fal.next(Act.HANG);
        fal.file("picture".getBytes(StandardCharsets.UTF_8), "image/png");
        Sent sent = send("x");
        for (int i = 0; i < 5; i++) {
            assertEquals(State.WAITING, engine.look(sent, null).state());
        }
        assertNull(messages.poll());
        fal.finish(sent.requestId());
        assertTimely(messages);
        String file = engine.look(sent, null).file();
        assertTrue(file.endsWith(".png"));
        assertEquals("picture", new String(engine.download(file, 100), StandardCharsets.UTF_8));
    }

    private Sent send (String prompt) throws Engine.NotSent {
        String callback = "http://127.0.0.1:" + ours.getAddress().getPort() + "/hook/s3cr3t";
        return engine.send(new Work("acme/painter/v2", Map.of("prompt", prompt), callback, Duration.ofMinutes(1)));
    }

    private static void assertTimely (BlockingQueue<Boolean> messages) throws InterruptedException {
        assertEquals(true, messages.poll(5, TimeUnit.SECONDS));
    }
}
