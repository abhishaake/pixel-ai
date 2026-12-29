package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.dao.User;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Bench.Crash;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.payments.DeviceCheck.Bit;
import com.av.pixel.notices.Features;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One free picture for each person and phone. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class FreePicturesMongoTest {

    private Bench bench;
    private Server server;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        server = bench.server();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    /** A server keeps the phones and the AI company it was made with. */
    private void reset () {
        bench.reset();
        server = bench.server();
    }

    private static String key (StartJobRequest request) {
        return JobStore.key(Bench.USER, request.getId());
    }

    private Job make (StartJobRequest request) {
        assertTrue(server.service.start(Bench.USER, request).isNew());
        return bench.finish(server, key(request));
    }

    private Refusal refused (int status, String code, Executable call) {
        Refusal refusal = assertThrows(Refusal.class, call);
        assertEquals(status + " " + code, refusal.getStatus().value() + " " + refusal.getData().get("code"));
        return refusal;
    }

    /** Not free any more: the app shows the normal price. */
    private void costsSomething (StartJobRequest request) {
        assertEquals(200, refused(409, "price", () -> server.service.start(Bench.USER, request)).getData().get("credits"));
        assertNull(bench.job(key(request)));
    }

    private User user () {
        return user(Bench.USER);
    }

    private User user (String code) {
        return bench.mongo.findOne(Query.query(Criteria.where("code").is(code)), User.class);
    }

    private void user (String code, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), change, User.class);
    }

    private int counted () {
        return bench.mongo.findAll(FreeDay.class).stream().mapToInt(day -> day.getJobs().size()).sum();
    }

    private int left () {
        return server.free.left(Bench.USER);
    }

    @Test
    void oneForEachPerson () {
        assertEquals(1, left());
        StartJobRequest request = Bench.freeRequest("phone");
        var started = server.service.start(Bench.USER, request);
        assertEquals(List.of(true, 0), List.of(started.job().get("free"), started.job().get("credits")));
        assertEquals(0, left(), "while it is being made");
        assertFalse(server.service.start(Bench.USER, request).isNew(), "a repeat is the same picture");

        Job job = bench.finish(server, key(request));
        assertEquals(Outcome.DONE, job.getOutcome());
        assertEquals(1, bench.engine.count(Bench.SKETCH));
        assertEquals(1, bench.engine.requests.size(), "made in the cheap way");
        assertTrue(bench.wallet.holds.isEmpty() && bench.wallet.settled.isEmpty(), "the credits are never touched");
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
        assertEquals(15_000L, bench.limit.spent.get(job.getId()), "it counts for the money we spend in a day");
        assertEquals(List.of("phone.one"), bench.phones.asked);
        assertNotNull(user().getFreeAt());
        assertEquals(0, left());
        costsSomething(Bench.freeRequest("other-phone"));
        assertEquals(1, counted());
        assertEquals("done", server.service.start(Bench.USER, request).job().get("state"), "the same wish is still the same picture");
    }

    @Test
    void theFreeWayHasNoBackupAndNoSizes () {
        StartJobRequest request = Bench.freeRequest("phone").setOptions(Map.of("size", "small"));
        server.service.start(Bench.USER, request);
        Job job = bench.job(key(request));
        assertEquals("normal", job.getNormal().getFirst().getTier());
        assertEquals(List.of("sketcher"), List.copyOf(job.getModels().keySet()));
        assertTrue(job.getBackup().isEmpty());
        assertEquals(Path.NORMAL, job.getPath());
    }

    @Test
    void onePhoneGivesOneToEverybodyWhoUsesIt () {
        make(Bench.freeRequest("phone"));
        user(Bench.USER, new Update().unset("freeAt").unset("freeJob").unset("freeDevice"));
        costsSomething(Bench.freeRequest("phone"));
        assertNotNull(user().getFreeRefused());
        assertNull(user().getFreeJob());
        assertEquals(0, left(), "the app stops offering it");
        costsSomething(Bench.freeRequest("phone"));
        assertEquals(2, bench.phones.asked.size(), "Apple is not asked again");
        assertEquals(1, counted(), "only the first one uses the day");
    }

    @Test
    void whatIsNotDeliveredUsesNothing () {
        for (State state : List.of(State.BROKEN, State.REFUSED)) {
            bench.engine.looks.put(Bench.SKETCH, new Look(state, null, "code", true));
            StartJobRequest request = Bench.freeRequest("phone");
            assertEquals(state == State.BROKEN ? Outcome.FAILED : Outcome.REFUSED, make(request).getOutcome());
            assertEquals(1, left(), "your free picture is still yours to use");
            assertEquals(0, counted());
            assertEquals(0, bench.engine.count(Bench.PAINT) + bench.engine.count(Bench.OTHER));
        }
        assertTrue(bench.wallet.settled.isEmpty());
        // Our own mark on the phone does not stand in the way
        bench.engine.looks.clear();
        assertEquals(Outcome.DONE, make(Bench.freeRequest("phone")).getOutcome());
        assertEquals(1, bench.phones.asked.size());
    }

    @Test
    void whenItIsNotPossible () {
        costsSomething(Bench.freeRequest("phone").setDevices(null));
        costsSomething(Bench.freeRequest("phone").setDevices(List.of("phone.one")));
        costsSomething(Bench.freeRequest("phone").setDevices(List.of("phone.one", " ")));
        bench.phones.isOn = false;
        assertEquals(0, left());
        costsSomething(Bench.freeRequest("phone"));
        bench.phones.isOn = true;
        costsSomething(Bench.freeRequest("phone").setEffect("one"));
        bench.state.getOffModels().add("sketcher");
        costsSomething(Bench.freeRequest("phone"));
        bench.state.getOffModels().clear();
        refused(400, "form", () -> server.service.start(Bench.USER, Bench.freeRequest("phone").setCredits(200)));
        // What is wrong with the photo is said first, and nothing is used up by it
        bench.photos.add("p1", Verdict.REFUSED);
        refused(422, "photo", () -> server.service.start(Bench.USER, Bench.freeRequest("phone")));
        assertEquals(0, bench.phones.asked.size());
        assertEquals(0, counted());
        assertEquals(1, left());
        assertEquals(0, server.free.left("nobody"));
    }

    @Test
    void withoutAnAnswerOfAppleItIsOnlyLater () {
        StartJobRequest request = Bench.freeRequest("phone");
        bench.phones.next.add(Bit.UNKNOWN);
        refused(503, "later", () -> server.service.start(Bench.USER, request));
        assertEquals(0, bench.phones.marked.size());
        bench.phones.losesMarks = 1;
        refused(503, "later", () -> server.service.start(Bench.USER, request));
        assertNull(bench.job(key(request)));
        assertEquals(0, bench.engine.requests.size(), "nothing is paid for a phone that is not marked");
        assertEquals(0, counted());
        assertEquals(1, left());
        assertEquals(Outcome.DONE, make(request).getOutcome());
    }

    @Test
    void whatAGuestUsedCountsForTheAccount () {
        bench.mongo.insert(new User().setCode("G1").setGuest(true));
        user(Bench.USER, new Update().set("joined", List.of("G1")));
        user("G1", new Update().set("joinedTo", Bench.USER).set("freeDevice", true));
        // The guest's picture failed after the phone was marked
        bench.phones.marked.add("phone");
        assertEquals(1, left());
        user("G1", new Update().set("freeAt", Date.from(bench.clock.instant())));
        assertEquals(0, left());
        costsSomething(Bench.freeRequest("other"));
        user("G1", new Update().unset("freeAt"));
        assertEquals(Outcome.DONE, make(Bench.freeRequest("phone")).getOutcome());
        assertEquals(0, bench.phones.asked.size());
    }

    /** The phone was used by somebody else. That says nothing about the person. */
    @Test
    void aRefusedGuestTakesNothingFromTheAccount () {
        bench.engine.looks.put(Bench.SKETCH, new Look(State.BROKEN, null, "code", true));
        assertEquals(Outcome.FAILED, make(Bench.freeRequest("phone")).getOutcome());
        bench.engine.looks.clear();
        bench.mongo.insert(new User().setCode("G1").setGuest(true));
        Job tried = new Job().setId(JobStore.key("G1", UUID.randomUUID().toString())).setUserCode("G1").setCredits(200);
        refused(409, "price", () -> server.free.take(tried, List.of("phone.1", "phone.2")));
        assertEquals(0, server.free.left("G1"));

        user(Bench.USER, new Update().set("joined", List.of("G1")));
        user("G1", new Update().set("joinedTo", Bench.USER));
        assertEquals(1, left());
        assertEquals(Outcome.DONE, make(Bench.freeRequest("phone")).getOutcome());
        assertEquals(0, left());
    }

    @Test
    void aFullDay () {
        for (int i = 0; i < Bench.FREE_PER_DAY; i++) {
            assertEquals(1, left());
            make(Bench.freeRequest("phone" + i));
            user(Bench.USER, new Update().unset("freeAt").unset("freeJob").unset("freeDevice"));
        }
        assertEquals(0, left());
        costsSomething(Bench.freeRequest("phone"));
        assertNull(user().getFreeJob());
        assertEquals(0, bench.phones.marked.stream().filter("phone"::equals).count());
        bench.pass(Duration.ofDays(1));
        assertEquals(1, left());
        assertEquals(Outcome.DONE, make(Bench.freeRequest("phone")).getOutcome());
        assertEquals(0, new FreePictures(bench.mongo, new Codes(bench.mongo), bench.phones, bench.publisher, new Features(bench.mongo), 0, bench.clock).left("P9"));
    }

    @Test
    void theDayIsNeverOverfilled () throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            String code = "U" + i;
            bench.mongo.insert(new User().setCode(code));
            Server one = i % 2 == 0 ? server : bench.server();
            calls.add(() -> {
                try {
                    one.free.take(new Job().setId(code + ":" + UUID.randomUUID()).setUserCode(code).setCredits(200), List.of(code + ".1", code + ".2"));
                    return true;
                } catch (Refusal e) {
                    assertEquals("price", e.getData().get("code"));
                    return false;
                }
            });
        }
        assertEquals(Bench.FREE_PER_DAY, atOnce(calls).stream().filter(Boolean::booleanValue).count());
        assertEquals(Bench.FREE_PER_DAY, counted());
        assertEquals(Bench.FREE_PER_DAY, bench.phones.marked.size());
    }

    /** Both ask Apple about a new phone. What the first one marks must not look like the mark of a stranger. */
    @Test
    void ofADoubleTapTheSlowOneDoesNotLoseThePicture () {
        StartJobRequest request = Bench.freeRequest("phone");
        Server other = bench.server();
        bench.phones.next.add(Bit.USED);
        bench.phones.whileAsking = () -> {
            bench.phones.whileAsking = () -> {
            };
            other.service.start(Bench.USER, request);
        };
        assertFalse(server.service.start(Bench.USER, request).isNew());
        assertNull(user().getFreeAt());
        assertEquals(Outcome.DONE, bench.finish(server, key(request)).getOutcome());
    }

    /** The slow one gets no answer. That must not free the place of the one that runs. */
    @Test
    void ofADoubleTapTheUnluckyOneUndoesNothing () {
        StartJobRequest request = Bench.freeRequest("phone");
        Server other = bench.server();
        bench.phones.next.add(Bit.UNKNOWN);
        bench.phones.whileAsking = () -> {
            bench.phones.whileAsking = () -> {
            };
            other.service.start(Bench.USER, request);
        };
        refused(503, "later", () -> server.service.start(Bench.USER, request));
        assertEquals(1, counted());
        assertEquals(key(request), user().getFreeJob());
        assertFalse(server.service.start(Bench.USER, request).isNew());
    }

    @Test
    void manyAtTheSameMomentGiveOne () throws Exception {
        for (int round = 0; round < 15; round++) {
            reset();
            List<Callable<String>> calls = new ArrayList<>();
            StartJobRequest same = Bench.freeRequest("phone");
            for (int i = 0; i < 8; i++) {
                Server one = i % 2 == 0 ? server : bench.server();
                StartJobRequest request = i < 4 ? same : Bench.freeRequest("phone");
                calls.add(() -> {
                    try {
                        one.service.start(Bench.USER, request);
                        return key(request);
                    } catch (Refusal e) {
                        assertTrue(List.of("price", "busy", "later").contains((String) e.getData().get("code")), e.getMessage());
                        return null;
                    }
                });
            }
            List<String> started = atOnce(calls).stream().filter(Objects::nonNull).distinct().toList();
            assertEquals(1, started.size());
            assertEquals(Outcome.DONE, bench.finish(server, started.getFirst()).getOutcome());
            assertNotNull(user().getFreeAt());
            costsSomething(Bench.freeRequest("phone"));
            assertEquals(1, bench.engine.requests.size());
        }
    }

    /** Chosen while nobody had one, written after another one was delivered. */
    @Test
    void aLateOneFindsThatItIsGone () {
        Job late = new Job().setId(JobStore.key(Bench.USER, UUID.randomUUID().toString())).setUserCode(Bench.USER).setCredits(200);
        server.free.take(late, List.of("phone.1", "phone.2"));
        make(Bench.freeRequest("phone"));
        assertFalse(server.free.hold(late));
        assertEquals(0, left());
    }

    @Test
    void whatWasUsedInBetweenIsNotMadeAndNotCharged () {
        StartJobRequest request = Bench.freeRequest("phone");
        Server slow = bench.server();
        bench.phones.whileAsking = () -> user(Bench.USER, Update.update("freeAt", Date.from(bench.clock.instant())));
        refused(503, "later", () -> slow.service.start(Bench.USER, request));
        assertEquals(Outcome.UNPAID, bench.job(key(request)).getOutcome());
        assertEquals(0, counted());
        assertEquals(0, bench.engine.requests.size());
        refused(409, "price", () -> slow.service.start(Bench.USER, request));
        assertEquals(Outcome.DONE, make(Bench.request("picture")).getOutcome(), "with credits it goes on");
    }

    /** Whatever step a server stops at: one picture at most, no credits, and nobody loses the free picture without getting it. */
    @Test
    void aServerThatStopsAnywhere () {
        for (Outcome outcome : List.of(Outcome.DONE, Outcome.FAILED)) {
            int steps = run(outcome, -1, false);
            assertTrue(steps > 30, "only " + steps + " steps were found");
            for (int at = 1; at <= steps; at++) {
                for (boolean after : List.of(false, true)) {
                    try {
                        run(outcome, at, after);
                    } catch (AssertionError | RuntimeException e) {
                        throw new AssertionError(outcome + ", stopped " + (after ? "after" : "before") + " step " + at + " of " + steps + ": " + e.getMessage(), e);
                    }
                }
            }
        }
    }

    private int run (Outcome outcome, int at, boolean after) {
        reset();
        if (outcome == Outcome.FAILED) {
            bench.engine.looks.put(Bench.SKETCH, new Look(State.BROKEN, null, "code", false));
        }
        Server first = bench.server();
        first.fuse.at = at;
        first.fuse.after = after;
        StartJobRequest request = Bench.freeRequest("phone");
        try {
            first.service.start(Bench.USER, request);
            bench.finish(first, key(request));
        } catch (Crash e) {
            assertTrue(at > 0);
        }
        boolean isNew = bench.job(key(request)) == null;
        if (isNew) {
            // Nobody knows the first wish any more. It is sent again, or somebody made another one.
            request = after ? Bench.freeRequest("phone") : request;
            server.service.start(Bench.USER, request);
        }
        Job job = bench.finish(server, key(request));
        assertEquals(outcome, job.getOutcome());
        assertFalse(server.service.start(Bench.USER, request).isNew());
        assertEquals(0, job.getCredits());
        assertTrue(bench.engine.requests.size() <= 2);
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
        assertTrue(bench.wallet.settled.isEmpty() && bench.wallet.holds.isEmpty());
        assertEquals(outcome == Outcome.DONE ? 0 : 1, left());
        // The place of a wish that nobody knows any more comes back the next day
        assertTrue(counted() - (outcome == Outcome.DONE ? 1 : 0) <= (isNew && after ? 1 : 0), "counted " + counted());
        assertEquals(Stage.ENDED, job.getStage());
        return first.fuse.count;
    }
}
