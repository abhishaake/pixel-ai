package com.av.pixel.jobs;

import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Bench.Crash;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Features.Switches;
import com.av.pixel.request.v2.StartJobRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The free picture comes back after a week, once it is switched on. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class WeeklyPictureMongoTest {

    private static final Duration WEEK = FreePictures.WEEK;

    private Bench bench;
    private Server server;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        begin();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    /** Somebody who signed in long ago and had the first one just now. */
    private void begin () {
        bench.reset();
        server = bench.server();
        weekly(true);
        user(Bench.USER, Update.update("created", ago(Duration.ofDays(30))));
        assertEquals(Outcome.DONE, make().getOutcome());
    }

    private void weekly (boolean isOn) {
        bench.mongo.save(new Switches().setWeekly(isOn));
    }

    private Date ago (Duration time) {
        return Date.from(bench.clock.instant().minus(time));
    }

    private void user (String code, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), change, User.class);
    }

    private User user () {
        return bench.mongo.findOne(Query.query(Criteria.where("code").is(Bench.USER)), User.class);
    }

    private int left () {
        return server.free.left(Bench.USER);
    }

    private static String key (StartJobRequest request) {
        return JobStore.key(Bench.USER, request.getId());
    }

    private Job make () {
        StartJobRequest request = Bench.freeRequest("phone");
        server.service.start(Bench.USER, request);
        return bench.finish(server, key(request));
    }

    private void costs () {
        Refusal refusal = assertThrows(Refusal.class, () -> server.service.start(Bench.USER, Bench.freeRequest("phone")));
        assertEquals("price", refusal.getData().get("code"));
    }

    private long pictures () {
        return bench.mongo.count(Query.query(Criteria.where("outcome").is(Outcome.DONE)), Job.class);
    }

    @Test
    void oneEachWeek () {
        assertEquals(0, left());
        costs();
        bench.pass(WEEK.minusSeconds(60));
        assertEquals(0, left());
        costs();
        bench.pass(Duration.ofSeconds(60));
        for (int i = 0; i < 3; i++) {
            assertEquals(1, left());
            Job job = make();
            assertEquals(List.of(Outcome.DONE, 0), List.of(job.getOutcome(), job.getCredits()));
            assertEquals(0, left());
            costs();
            bench.pass(WEEK);
        }
        assertEquals(1, bench.phones.asked.size(), "the mark on the phone is our own");
        assertTrue(bench.wallet.settled.isEmpty());
    }

    @Test
    void offUntilSomebodySwitchesItOn () {
        bench.pass(WEEK.multipliedBy(5));
        for (Runnable off : List.<Runnable>of(() -> weekly(false), () -> bench.mongo.dropCollection("features"))) {
            weekly(true);
            assertEquals(1, left());
            off.run();
            assertEquals(0, left());
            costs();
        }
    }

    @Test
    void notForGuestsAndNewAccounts () {
        bench.pass(WEEK);
        user(Bench.USER, Update.update("guest", true));
        assertEquals(0, left());
        costs();
        user(Bench.USER, new Update().unset("guest").set("created", ago(WEEK.minusSeconds(1))));
        assertEquals(0, left());
        costs();
        user(Bench.USER, new Update().unset("created"));
        assertEquals(0, left(), "nobody knows since when");
        user(Bench.USER, Update.update("created", ago(WEEK)));
        assertEquals(1, left());
    }

    @Test
    void notForWhoeverBought () {
        bench.pass(WEEK);
        bench.mongo.insert(new User().setCode("G1").setGuest(true).setJoinedTo(Bench.USER));
        user(Bench.USER, Update.update("joined", List.of("G1")));
        Transactions row = bench.mongo.insert(new Transactions().setUserCode("G1").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.ERROR));
        assertEquals(1, left());
        bench.mongo.save(row.setStatus(OrderStatusEnum.SUCCESS));
        assertEquals(0, left());
        costs();
    }

    @Test
    void notInAWeekWithAnotherItem () {
        bench.pass(WEEK);
        StartJobRequest paid = Bench.request("picture");
        server.service.start(Bench.USER, paid);
        assertEquals(Outcome.DONE, bench.finish(server, key(paid)).getOutcome());
        assertEquals(0, left());
        costs();
        bench.pass(WEEK);
        assertEquals(1, left());
        bench.engine.looks.put(Bench.SKETCH, new Look(State.BROKEN, null, "code", true));
        bench.engine.looks.put(Bench.PAINT, new Look(State.BROKEN, null, "code", true));
        assertEquals(Outcome.FAILED, make().getOutcome());
        assertEquals(1, left(), "what was not delivered counts for nothing");
        bench.engine.looks.clear();
        assertEquals(Outcome.DONE, make().getOutcome());
    }

    /** One phone, one person. So it stays with the phone that we marked for this person. */
    @Test
    void notWithoutAPhoneThatWeMarked () {
        bench.pass(WEEK);
        user(Bench.USER, new Update().unset("freeDevice"));
        assertEquals(0, left());
        costs();
        assertEquals(1, bench.phones.asked.size());
    }

    @Test
    void whatTheGuestHadCountsForAWeekToo () {
        bench.pass(WEEK);
        bench.mongo.insert(new User().setCode("G1").setGuest(true).setJoinedTo(Bench.USER).setFreeAt(ago(Duration.ofDays(6))));
        user(Bench.USER, Update.update("joined", List.of("G1")));
        assertEquals(0, left());
        costs();
        bench.pass(Duration.ofDays(1));
        assertEquals(1, left());
        assertEquals(Outcome.DONE, make().getOutcome());
    }

    @Test
    void sharesTheDayWithTheFirstOnes () {
        bench.pass(WEEK);
        bench.mongo.save(new FreeDay().setId("2027-01-17").setJobs(List.of("a", "b", "c")));
        assertEquals(0, left());
        costs();
    }

    @Test
    void manyAtTheSameMomentGiveOne () throws Exception {
        for (int round = 0; round < 10; round++) {
            begin();
            bench.pass(WEEK);
            List<Callable<String>> calls = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Server one = i % 2 == 0 ? server : bench.server();
                StartJobRequest request = Bench.freeRequest("phone");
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
            List<String> started = atOnce(calls).stream().filter(Objects::nonNull).toList();
            assertEquals(1, started.size());
            assertEquals(Outcome.DONE, bench.finish(server, started.getFirst()).getOutcome());
            costs();
            assertEquals(2, pictures());
        }
    }

    /** Wherever a server stops, the second week gives one picture, no more and no less. */
    @Test
    void aServerThatStopsAnywhere () {
        int steps = run(-1, false);
        assertTrue(steps > 30, "only " + steps + " steps were found");
        for (int at = 1; at <= steps; at++) {
            for (boolean after : List.of(false, true)) {
                try {
                    run(at, after);
                } catch (AssertionError | RuntimeException e) {
                    throw new AssertionError("stopped " + (after ? "after" : "before") + " step " + at + " of " + steps + ": " + e.getMessage(), e);
                }
            }
        }
    }

    private int run (int at, boolean after) {
        begin();
        bench.pass(WEEK);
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
        if (bench.job(key(request)) == null) {
            server.service.start(Bench.USER, request);
        }
        Job job = bench.finish(server, key(request));
        assertEquals(List.of(Outcome.DONE, Stage.ENDED), List.of(job.getOutcome(), job.getStage()));
        assertFalse(user().getFreeAt().before(job.getCreated()));
        assertEquals(0, left());
        costs();
        assertEquals(2, pictures());
        assertTrue(bench.wallet.settled.isEmpty() && bench.wallet.holds.isEmpty());
        bench.pass(WEEK);
        assertEquals(1, left());
        return first.fuse.count;
    }

    // ---- The switches of the admin page

    @Test
    void notWhileFreePicturesAreOff () {
        bench.pass(WEEK);
        bench.state.setOffFree(true);
        Date before = user().getFreeAt();
        assertEquals(0, left());
        costs();
        assertEquals(before, user().getFreeAt());
        bench.state.setOffFree(false);
        assertEquals(1, left(), "it was not used up");
        assertEquals(Outcome.DONE, make().getOutcome());
    }

    @Test
    void notWhileNothingIsMade () {
        bench.pass(WEEK);
        bench.state.setOffMaking(true);
        Date before = user().getFreeAt();
        Refusal refusal = assertThrows(Refusal.class, () -> server.service.start(Bench.USER, Bench.freeRequest("phone")));
        assertEquals("later", refusal.getData().get("code"));
        assertEquals(before, user().getFreeAt());
        assertEquals(1, pictures());
        bench.state.setOffMaking(false);
        assertEquals(1, left(), "it was not used up");
        assertEquals(Outcome.DONE, make().getOutcome());
        assertEquals(0, left());
    }
}
