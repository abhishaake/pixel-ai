package com.av.pixel.jobs;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeView;
import com.av.pixel.controller.v2.JobController;
import com.av.pixel.dao.UserToken;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Bench.Crash;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.notices.NoticeBench.Request;
import com.av.pixel.request.v2.ActivityRequest;
import com.av.pixel.request.v2.StartJobRequest;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** From the end of an item to the message on the phone. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobNoticesMongoTest {

    private Bench bench;
    private NoticeBench.Apple apple;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        apple = new NoticeBench.Apple();
        bench.push = NoticeBench.push(apple, bench.clock);
        String session = UserTokenHelper.generateToken();
        bench.mongo.insert(new UserToken().setTokenHash(UserTokenHelper.hash(session)).setUserCode(Bench.USER)
                .setValidity(bench.clock.instant().plus(Duration.ofDays(3650)).toEpochMilli()));
        bench.server().notices.devices.save(Bench.USER, session, NoticeBench.wants("phone"));
    }

    @AfterEach
    void tearDown () {
        apple.close();
        bench.close();
    }

    private List<Document> outbox () {
        return bench.mongo.getCollection("outbox").find().into(new ArrayList<>());
    }

    /** Until the message is sent, or two minutes are over. */
    private void send (Server server) {
        for (int i = 0; i < 120; i++) {
            while (server.notices.turn()) {
                // It goes on at once
            }
            if (!outbox().isEmpty() && outbox().stream().noneMatch(row -> row.getString("state").equals("waiting"))) {
                return;
            }
            bench.pass(1);
        }
    }

    // ---- 1

    @Test
    void aMessageSurvivesAStopAtEveryStep () {
        for (Outcome outcome : List.of(Outcome.DONE, Outcome.FAILED)) {
            int steps = run(outcome, -1, false);
            assertTrue(steps > 20, "only " + steps + " steps were found");
            int twice = 0;
            for (int at = 1; at <= steps; at++) {
                for (boolean after : List.of(false, true)) {
                    try {
                        run(outcome, at, after);
                        twice += apple.got.size() - 1;
                    } catch (AssertionError e) {
                        throw new AssertionError("stopped " + (after ? "after" : "before") + " step " + at + " of " + steps + ": " + e.getMessage(), e);
                    }
                }
            }
            assertTrue(twice > 0 && twice < 4, "only a stop between Apple's yes and our write asks twice: " + twice);
        }
    }

    private int run (Outcome outcome, int at, boolean after) {
        bench.reset();
        apple.got.clear();
        if (outcome == Outcome.FAILED) {
            bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "internal_server_error", false));
        }
        Server first = bench.server(), second = bench.server();
        String id = Bench.start(second, "one");
        bench.until(second, id, Stage.ENDING);
        first.fuse.at = at;
        first.fuse.after = after;
        first.fuse.count = 0;
        try {
            bench.finish(first, id);
            send(first);
        } catch (Crash e) {
            assertTrue(at > 0);
        }
        int count = first.fuse.count;
        Job job = bench.finish(second, id);
        bench.isSettled(job);
        send(second);
        assertEquals(outcome, job.getOutcome());
        assertTrue(!apple.got.isEmpty() && apple.got.size() <= (at > 0 ? 2 : 1), "Apple got " + apple.got.size());
        for (String same : List.of("apns-collapse-id", "apns-id")) {
            assertEquals(1, apple.got.stream().map(request -> request.header(same)).distinct().count());
        }
        assertEquals(outcome == Outcome.DONE ? "ready" : "failed", apple.got.getFirst().body().path("kind").asText());
        assertEquals(List.of("sent"), outbox().stream().map(row -> row.getString("state")).toList());
        assertNull(bench.job(id).getTell());
        return count;
    }

    // ---- 4 and 8

    @Test
    void whatWasNeverPaidSaysNothing () {
        Server server = bench.server();
        bench.wallet.free.put(Bench.USER, 10);
        StartJobRequest request = Bench.request("one");
        assertThrows(Refusal.class, () -> server.service.start(Bench.USER, request));
        Job job = bench.job(JobStore.key(Bench.USER, request.getId()));
        assertEquals(Outcome.UNPAID, job.getOutcome());
        assertNull(job.getTell());
        send(server);
        assertTrue(outbox().isEmpty() && apple.got.isEmpty());
    }

    @Test
    void theWordsOfARealItemStayWithUs () {
        Server server = bench.server();
        String id = Bench.start(server, "two");
        bench.finish(server, id);
        send(server);
        assertEquals(1, apple.got.size());
        Request request = apple.got.getFirst();
        assertEquals("Title of two is ready", request.body().at("/aps/alert/title").asText());
        String all = request.text() + request.headers().entrySet().stream().filter(header -> !header.getKey().equals("authorization")).toList();
        for (String secret : List.of("SECRET", "secret", "painter", "mover", "user/", "p1", Bench.USER + ":")) {
            assertFalse(all.contains(secret), secret);
        }
        assertEquals(id.substring(id.indexOf(':') + 1), request.body().path("job").asText());
    }

    // ---- 9

    @Test
    void withoutAKeyNothingWaits () {
        var withKey = bench.push;
        bench.push = NoticeBench.withoutKey();
        Server without = bench.server();
        StartJobRequest request = Bench.request("one");
        assertFalse(without.service.start(Bench.USER, request).job().containsKey("tells"));
        String id = JobStore.key(Bench.USER, request.getId());
        assertFalse(without.notices.activities.keep(bench.job(id), NoticeBench.phone("lock"), false));
        Job job = bench.finish(without, id);
        bench.isSettled(job);
        assertFalse(bench.raw(id).containsKey("tell"));
        assertFalse(without.notices.devices.save(Bench.USER, session(), NoticeBench.wants("tablet")).push());
        assertTrue(without.notices.devices.read(Bench.USER, session()).code().equals(Bench.USER));

        bench.push = withKey;
        Server later = bench.server();
        send(later);
        assertTrue(outbox().isEmpty() && apple.got.isEmpty());
    }

    private String session () {
        String session = UserTokenHelper.generateToken();
        bench.mongo.insert(new UserToken().setTokenHash(UserTokenHelper.hash(session)).setUserCode(Bench.USER)
                .setValidity(bench.clock.instant().plus(Duration.ofDays(3650)).toEpochMilli()));
        return session;
    }

    @Test
    void switchedOffNothingIsWrittenDown () {
        bench.mongo.getCollection("features").insertOne(new Document("_id", "features").append("ready", false));
        Server server = bench.server();
        StartJobRequest request = Bench.request("one");
        assertFalse(server.service.start(Bench.USER, request).job().containsKey("tells"));
        String id = JobStore.key(Bench.USER, request.getId());
        bench.finish(server, id);
        assertFalse(bench.raw(id).containsKey("tell"));
    }

    // ---- What the app sees

    @Test
    void theAppIsToldWhileTheItemRuns () {
        Server server = bench.server();
        MeView me = mock(MeView.class);
        when(me.of(Bench.USER)).then(call -> new Me(0, 0, 0, "unpaid", 1, null, true, "store-id", null, null));
        JobController controller = new JobController(server.service, me, server.notices.activities);
        UserDTO user = new UserDTO().setCode(Bench.USER);
        StartJobRequest request = Bench.request("one");
        ActivityRequest activity = new ActivityRequest().setToken(NoticeBench.phone("lock")).setSandbox(false);
        assertEquals("missing", assertThrows(Refusal.class, () -> controller.activity(user, request.getId(), activity)).getData().get("code"));

        assertEquals(true, controller.start(user, request).getBody().getData().get("tells"));
        assertEquals(true, controller.read(user, request.getId()).getBody().getData().get("tells"));
        assertFalse(((Map<?, ?>) controller.list(user, null, null).getBody().getData().items().getFirst()).containsKey("tells"));
        assertEquals(Map.of("kept", true), controller.activity(user, request.getId(), activity).getBody().getData());
        assertEquals("missing", assertThrows(Refusal.class, () -> controller.activity(new UserDTO().setCode("B1"), request.getId(), activity)).getData().get("code"));

        // Everything together: the progress of a real item, and then the message
        String id = JobStore.key(Bench.USER, request.getId());
        for (int i = 0; i < 200 && bench.job(id).getStage() != Stage.ENDED; i++) {
            if (!server.worker.turn()) {
                bench.pass(3);
            }
            server.notices.turn();
        }
        send(server);
        List<String> events = apple.got.stream().filter(one -> one.body().at("/aps/event").isTextual())
                .map(one -> one.body().at("/aps/event").asText() + one.body().at("/aps/content-state/step").asInt()).toList();
        assertEquals("end2", events.getLast());
        assertEquals(events.stream().distinct().toList(), events);
        assertEquals(1, apple.got.stream().filter(one -> one.header("apns-push-type").equals("alert")).count());
        assertFalse(controller.read(user, request.getId()).getBody().getData().containsKey("tells"));
        assertEquals(Map.of("kept", false), controller.activity(user, request.getId(), activity).getBody().getData());
    }
}
