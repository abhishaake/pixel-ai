package com.av.pixel.jobs;

import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.engines.DownloadFailed;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.NotSent;
import com.av.pixel.engines.Engine.NotSent.Why;
import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobStore.TurnLost;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What happens to one job. Time only passes when the test says so. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobWorkerMongoTest {

    private Bench bench;
    private Server one;
    private Server two;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        one = bench.server();
        two = bench.server();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void reset () {
        bench.reset();
        one = bench.server();
        two = bench.server();
    }

    private Job end (Server server, String id, Outcome outcome, String reason) {
        Job job = bench.finish(server, id);
        assertEquals(outcome, job.getOutcome());
        assertEquals(reason, job.getReason());
        bench.isSettled(job);
        return job;
    }

    private long minutes (Job job) {
        return Duration.between(job.getCreated().toInstant(), job.getEnded().toInstant()).toMinutes();
    }

    // ---- The usual way

    @Test
    void oneStep () {
        String id = Bench.start(one, "one");
        Job job = end(one, id, Outcome.DONE, null);
        Attempt attempt = job.getAttempts().getFirst();
        assertEquals(1, job.getAttempts().size());
        assertEquals(230_000, attempt.getCostMicros());
        assertEquals("2027-01-10", job.getSpendDay());
        assertEquals("video/mp4", job.getResultType());
        assertEquals(List.of(720, 1280, 5042), List.of(job.getWidth(), job.getHeight(), job.getMillis()));
        assertTrue(job.getResultKey().endsWith(".mp4") && job.getPosterKey().endsWith(".jpg"));
        assertEquals("video", new String(bench.files.get(job.getResultKey())).substring(13), "the file is kept as it came");
        assertTrue(bench.tries.ended.isEmpty());
        assertTrue(Duration.between(job.getCreated().toInstant(), job.getEnded().toInstant()).toSeconds() < 30);

        Bench.FakeEngine.Request request = bench.engine.requests.get("r1");
        assertEquals("SECRET-PROMPT SECRET-WORD", request.work().input().get("prompt"));
        assertEquals("image/jpeg user/ph/p1.jpg", request.work().input().get("image_url"));
        assertEquals(Duration.ofSeconds(300), request.work().startWithin());
        assertNull(request.work().callback());
    }

    @Test
    void theSecondStepUsesOurCopyOfTheFirst () {
        Job job = end(one, Bench.start(one, "two"), Outcome.DONE, null);
        assertEquals(List.of(Bench.PAINT, Bench.MOVE), bench.engine.requests.values().stream().map(request -> request.work().endpoint()).toList());
        assertEquals("image/png " + job.getMade().get("step1"), bench.engine.requests.get("r2").work().input().get("image_url"));
        assertEquals(List.of("image", "video"), bench.results.kinds, "the picture in between is checked too");
        assertEquals(280_000L, bench.limit.spent.get(job.getId()));
    }

    @Test
    void theWholeJobIsReservedOnce () {
        bench.limit.limit = 280_000;
        String id = Bench.start(one, "two");
        bench.until(one, id, Stage.WAITING);
        assertEquals(280_000L, bench.limit.spent.get(id), "both steps, before the first one is sent");
        // The day fills up in the meantime. The job goes on
        bench.limit.spent.put("others", 50_000_000L);
        end(one, id, Outcome.DONE, null);
    }

    // ---- Two servers

    @Test
    void aServerThatWasTooSlowChangesNothing () {
        String id = Bench.start(one, "one");
        Job old = one.store.claim();
        assertNull(two.store.claim(), "it belongs to the first one");
        bench.pass(JobStore.LEASE.plusSeconds(1));
        Job job = two.store.claim();
        assertEquals(old.getTurn() + 1, job.getTurn());
        assertThrows(TurnLost.class, () -> one.steps.turn(old));
        assertEquals(0, bench.engine.requests.size(), "it noticed before it paid");
        two.worker.run(job);
        one.worker.run(old);
        assertEquals(1, bench.engine.requests.size());
        end(two, id, Outcome.DONE, null);
        assertThrows(TurnLost.class, () -> one.store.decide(old, new Update(), Outcome.FAILED, "later"));
        assertEquals(Outcome.DONE, bench.job(id).getOutcome());
    }

    @Test
    void manyServersOnOneJobPayOnce () throws Exception {
        for (String effect : List.of("one", "two")) {
            reset();
            List<Server> servers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                servers.add(bench.server());
            }
            String id = Bench.start(servers.getFirst(), effect);
            try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
                for (int round = 0; round < 40 && bench.job(id).getStage() != Stage.ENDED; round++) {
                    List<Future<Boolean>> turns = servers.stream().map(server -> threads.submit(server.worker::turn)).toList();
                    for (Future<Boolean> turn : turns) {
                        turn.get();
                    }
                    bench.pass(5);
                }
            }
            assertEquals(effect.equals("one") ? 1 : 2, bench.engine.requests.size());
            assertEquals(Outcome.DONE, bench.job(id).getOutcome());
            bench.isSettled(bench.job(id));
        }
    }

    // ---- Messages

    @Test
    void aMessageCanComeBeforeTheAnswer () {
        Server heard = bench.heardServer();
        bench.engine.whileSending = request -> Bench.tell(heard, request.work().callback(), request.id());
        String id = Bench.start(heard, "one");
        heard.worker.turn();
        Job job = bench.job(id);
        assertEquals(Stage.WAITING, job.getStage());
        assertEquals("s/r1", job.getAttempts().getFirst().getSent().statusUrl(), "the addresses in the answer are better than ours");
        end(heard, id, Outcome.DONE, null);
        assertEquals(1, bench.engine.requests.size());
    }

    @Test
    void aMessageSavesWorkWhoseAnswerGotLost () {
        Server heard = bench.heardServer();
        bench.engine.losesAnswers = 1;
        bench.engine.whileSending = request -> Bench.tell(heard, request.work().callback(), request.id());
        String id = Bench.start(heard, "one");
        heard.worker.turn();
        Job job = bench.job(id);
        assertEquals("s/r1", job.getAttempts().getFirst().getSent().statusUrl());
        assertFalse(job.getDue().after(heard.store.now()), "the message must not be hidden by our own waiting");
        end(heard, id, Outcome.DONE, null);
        assertEquals(1, bench.engine.requests.size());
    }

    @Test
    void aMessageOfAnOldAttemptOnlyConcernsThatOne () {
        Server heard = bench.heardServer();
        bench.engine.losesAnswers = 1;
        bench.engine.time = Duration.ofSeconds(200);
        String id = Bench.start(heard, "one");
        heard.worker.turn();
        assertEquals(Stage.SENDING, bench.job(id).getStage());
        bench.pass(121);
        heard.worker.turn();
        heard.worker.turn();
        Job job = bench.job(id);
        assertEquals(List.of(Attempt.State.LOST, Attempt.State.SENT), job.getAttempts().stream().map(Attempt::getState).toList());
        String first = bench.engine.requests.get("r1").work().callback();
        assertNotEquals(first, bench.engine.requests.get("r2").work().callback());

        bench.pass(80);
        Job claimed = heard.store.claim();
        long lease = claimed.getLeaseUntil().getTime();
        Bench.tell(heard, first, "r1");
        Bench.tell(heard, first, "another");
        job = bench.job(id);
        assertEquals(List.of("r1", "r2"), job.getAttempts().stream().map(attempt -> attempt.getSent().requestId()).toList());
        assertEquals(lease, job.getLeaseUntil().getTime(), "a message never takes a job away from a worker");
        assertEquals(claimed.getTurn(), job.getTurn());

        // The first one is finished, so it counts, and the second one is cancelled
        heard.worker.run(job);
        assertEquals(Attempt.State.FINISHED, bench.job(id).getAttempts().getFirst().getState());
        assertEquals(List.of("r2"), bench.engine.cancelled);
        job = end(heard, id, Outcome.DONE, null);
        assertEquals(460_000L, bench.limit.spent.get(id), "perhaps we pay for both");
        assertEquals("file:" + Bench.MOVE + ":r1", job.getAttempts().getFirst().getFile());
    }

    @Test
    void lostWorkThatIsFoundAgainIsNotSentAgain () {
        Server heard = bench.heardServer();
        bench.engine.losesAnswers = 1;
        String id = Bench.start(heard, "one");
        heard.worker.turn();
        bench.pass(121);
        heard.worker.turn();
        assertEquals(Stage.READY, bench.job(id).getStage());
        Bench.tell(heard, bench.engine.requests.get("r1").work().callback(), "r1");
        end(heard, id, Outcome.DONE, null);
        assertEquals(1, bench.engine.requests.size());
    }

    @Test
    void messagesWithWrongSecretsOrForNobodyChangeNothing () {
        Server heard = bench.heardServer();
        bench.engine.losesAnswers = 1;
        String id = Bench.start(heard, "one");
        heard.worker.turn();
        String before = bench.raw(id).toJson();
        String address = bench.engine.requests.get("r1").work().callback();
        Bench.tell(heard, address + "x", "r1");
        Bench.tell(heard, address, "../../other");
        heard.messages.finished("nobody", "secret", "r1");
        heard.messages.finished("%%%", "secret", "r1");
        heard.messages.finished(null, null, null);
        assertEquals(before, bench.raw(id).toJson());
        bench.finish(heard, id);
        before = bench.raw(id).toJson();
        Bench.tell(heard, address, "r1");
        assertEquals(before, bench.raw(id).toJson(), "it is over");
    }

    // ---- Sending

    @Test
    void sendsOnlyOnceMoreWhenNobodyKnows () {
        bench.engine.losesAnswers = 9;
        String id = Bench.start(one, "one");
        one.worker.turn();
        bench.pass(119);
        assertFalse(one.worker.turn(), "it waits two minutes for a message");
        Job job = end(one, id, Outcome.FAILED, "later");
        assertEquals(2, bench.engine.requests.size());
        assertEquals(460_000L, bench.limit.spent.get(id), "we may have paid for both");
        assertEquals("false 460000", bench.tries.ended.get(id));
        assertEquals(List.of(Attempt.State.LOST, Attempt.State.LOST), job.getAttempts().stream().map(Attempt::getState).toList());
    }

    @Test
    void anErrorOfOurOwnWhileSendingCountsAsUnknown () {
        bench.engine.whileSending = request -> {
            bench.engine.whileSending = again -> {
            };
            throw new IllegalStateException("something");
        };
        String id = Bench.start(one, "one");
        end(one, id, Outcome.DONE, null);
        assertEquals(2, bench.engine.requests.size());
    }

    @Test
    void whatWasSurelyNotTakenIsSentAgainWithPauses () {
        for (int i = 0; i < 4; i++) {
            bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "http-429"));
        }
        String id = Bench.start(one, "one");
        for (int pause : new int[]{2, 10, 30, 60}) {
            assertTrue(one.worker.turn());
            assertEquals(pause * 1000L, bench.job(id).getDue().getTime() - bench.clock.millis());
            bench.pass(pause);
        }
        end(one, id, Outcome.DONE, null);
        assertEquals(230_000L, bench.limit.spent.get(id), "only the one that was taken costs something");
    }

    @Test
    void givesUpAfterFourMoreTriesAndForgetsItForTheDay () {
        for (int i = 0; i < 5; i++) {
            bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "connection"));
        }
        String id = Bench.start(one, "one");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size());
        assertEquals(0L, bench.limit.spent.get(id));
        assertTrue(bench.tries.ended.isEmpty(), "it never reached the company");
    }

    @Test
    void refusalsAndBrokenAccountsEndAtOnce () {
        bench.engine.refuses.add(new NotSent(Why.REFUSED, "content_policy_violation"));
        String id = Bench.start(one, "one-backup");
        end(one, id, Outcome.REFUSED, "result");
        assertEquals("true 230000", bench.tries.ended.get(id));

        reset();
        bench.engine.refuses.add(new NotSent(Why.ACCOUNT, "http-403"));
        id = Bench.start(one, "one-backup");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size(), "the backup has the same account");
        assertTrue(bench.tries.ended.isEmpty());
    }

    // ---- The backup

    @Test
    void theBackupStartsFromTheBeginningAndOnlyOnce () {
        bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "no_media_generated", true));
        String id = Bench.start(one, "two-backup");
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals(Path.BACKUP, job.getPath());
        assertEquals(List.of(Bench.PAINT, Bench.MOVE, Bench.OTHER), bench.engine.requests.values().stream().map(request -> request.work().endpoint()).toList());
        assertEquals("image/jpeg user/ph/p1.jpg", bench.engine.requests.get("r3").work().input().get("image_url"));
        assertEquals(580_000L, bench.limit.spent.get(id));
        assertTrue(job.getMade().containsKey("normal-step1"), "or nobody would delete that file");

        reset();
        bench.engine.looks.put(Bench.MOVE, new Look(State.GONE, null, "http-404", true));
        bench.engine.looks.put(Bench.OTHER, new Look(State.BROKEN, null, "internal_error", false));
        id = Bench.start(one, "two-backup");
        end(one, id, Outcome.FAILED, null);
        assertEquals(3, bench.engine.requests.size());
        assertEquals(280_000L, bench.limit.spent.get(id), "errors of their servers cost nothing");
        assertEquals("false 280000", bench.tries.ended.get(id));
    }

    @Test
    void switchedOffBetweenTwoSteps () {
        String id = Bench.start(one, "two-backup");
        bench.until(one, id, Stage.CHECKING);
        bench.state.getOffModels().add("mover");
        assertEquals(Path.BACKUP, end(one, id, Outcome.DONE, null).getPath());
        assertEquals(0, bench.engine.count(Bench.MOVE));

        reset();
        id = Bench.start(one, "two");
        bench.until(one, id, Stage.CHECKING);
        bench.state.getOffModels().add("mover");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(1, bench.engine.requests.size());

        reset();
        id = Bench.start(one, "two-backup");
        bench.until(one, id, Stage.CHECKING);
        bench.state.getOffEffects().add("two-backup");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(1, bench.engine.requests.size(), "the backup belongs to the same effect");
    }

    @Test
    void aLaterModelThatIsOffIsSeenBeforeTheFirstPayment () {
        String id = Bench.start(one, "two");
        bench.state.getOffModels().add("mover");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size());
    }

    @Test
    void theBackupFromTheStartHasNoOther () {
        bench.state.getOffModels().add("mover");
        String id = Bench.start(one, "one-backup");
        assertEquals(Path.BACKUP, bench.job(id).getPath());
        bench.engine.looks.put(Bench.OTHER, new Look(State.BROKEN, null, "bad_request", true));
        end(one, id, Outcome.FAILED, null);
        assertEquals(1, bench.engine.requests.size());
    }

    // ---- Time

    @Test
    void overTheLimitItAsksBeforeItCancels () {
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.WAITING);
        // Nobody looked for a long time, and it finished
        bench.pass(400);
        end(one, id, Outcome.DONE, null);
        assertTrue(bench.engine.cancelled.isEmpty() && bench.engine.tooLate.isEmpty());
    }

    @Test
    void whatFinishedJustBeforeTheCancelIsCollected () {
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.WAITING);
        bench.pass(400);
        // The first look gets no answer, the cancel says that it was finished
        Bench.FakeEngine away = bench.engine;
        away.isAway = true;
        away.time = Duration.ofSeconds(1);
        one.worker.turn();
        assertEquals(List.of("r1"), away.tooLate);
        assertEquals(Stage.WAITING, bench.job(id).getStage(), "it is there, only the look failed");
        away.isAway = false;
        end(one, id, Outcome.DONE, null);
    }

    @Test
    void overTheLimitItIsCancelled () {
        bench.engine.time = Duration.ofHours(1);
        String id = Bench.start(one, "one-backup");
        bench.until(one, id, Stage.WAITING);
        Instant sent = bench.clock.now;
        bench.pass(299);
        one.worker.turn();
        assertTrue(bench.engine.cancelled.isEmpty());
        bench.pass(5);
        one.worker.turn();
        assertEquals(List.of("r1"), bench.engine.cancelled);
        assertEquals("time-limit", bench.job(id).getAttempts().getFirst().getCode());
        Job job = end(one, id, Outcome.FAILED, null);
        assertEquals(List.of("r1", "r2"), bench.engine.cancelled);
        assertEquals(530_000L, bench.limit.spent.get(id));
        assertTrue(Duration.between(sent, job.getEnded().toInstant()).toSeconds() < 640);
    }

    @Test
    void aCancelWithoutAnAnswerWaitsForTheResult () {
        bench.engine.time = Duration.ofSeconds(290);
        String id = Bench.start(one, "one-backup");
        bench.until(one, id, Stage.WAITING);
        bench.engine.isAway = true;
        bench.engine.losesCancels = true;
        bench.pass(302);
        one.worker.turn();
        assertEquals(Stage.WAITING, bench.job(id).getStage());
        bench.pass(60);
        one.worker.turn();
        bench.engine.isAway = false;
        bench.engine.losesCancels = false;
        assertEquals(Path.NORMAL, end(one, id, Outcome.DONE, null).getPath());
        assertEquals(1, bench.engine.requests.size(), "it was finished and paid, so nothing is paid twice");
    }

    @Test
    void aCancelWithoutAnAnswerWaitsThreeMinutesAtMost () {
        bench.engine.isAway = true;
        bench.engine.losesCancels = true;
        String id = Bench.start(one, "one-backup");
        bench.until(one, id, Stage.WAITING);
        bench.pass(300 + 178);
        one.worker.turn();
        assertEquals(1, bench.engine.requests.size());
        bench.pass(5);
        one.worker.turn();
        assertEquals("time-limit", bench.job(id).getAttempts().getFirst().getCode());
        one.worker.turn();
        assertEquals(2, bench.engine.requests.size(), "there is still time for the backup");
    }

    @Test
    void everythingEndsAfterThirtyMinutes () {
        for (Stage stage : List.of(Stage.READY, Stage.SENDING, Stage.WAITING, Stage.COLLECTING, Stage.CHECKING, Stage.STORING)) {
            reset();
            bench.engine.losesAnswers = stage == Stage.SENDING ? 1 : 0;
            String id = Bench.start(one, "one-backup");
            bench.until(one, id, stage);
            bench.pass(Duration.ofMinutes(30));
            end(one, id, Outcome.FAILED, "later");
            assertTrue(bench.engine.requests.size() <= 1, stage.name());
        }
    }

    @Test
    void theEndIsNotSleptOver () {
        bench.engine.time = Duration.ofHours(2);
        bench.effects.get("one").getRecipe().setTimeLimitSeconds(3600);
        String id = Bench.start(one, "one");
        assertEquals(30, minutes(end(one, id, Outcome.FAILED, "later")));
        assertEquals(List.of("r1"), bench.engine.cancelled, "nobody waits for it any more");
    }

    // ---- Our own steps

    @Test
    void aFullDayReturnsTheCredits () {
        bench.limit.limit = 229_999;
        String id = Bench.start(one, "one-backup");
        end(one, id, Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size());
        assertTrue(bench.tries.ended.isEmpty());
    }

    @Test
    void aCheckerThatIsAwayIsNotARefusal () {
        for (int i = 0; i < 12; i++) {
            bench.results.next.add(Verdict.UNKNOWN);
        }
        String id = Bench.start(one, "one");
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals(13, bench.results.kinds.size(), "more often than other steps may fail");
        assertEquals(1, bench.engine.requests.size());
        assertTrue(minutes(job) < 11);
    }

    @Test
    void aCheckerThatStaysAwayEndsItAfterTwentyMinutes () {
        bench.results.always = Verdict.UNKNOWN;
        Job job = end(one, Bench.start(one, "one"), Outcome.FAILED, "later");
        assertTrue(minutes(job) >= 19 && minutes(job) <= 21, minutes(job) + " minutes");
        assertNull(job.getResultKey());
    }

    /** Nobody waits twenty minutes for a file that will never open. */
    @Test
    void aBrokenResultGoesToTheBackupAfterThreeLooks () {
        bench.results.isBroken = true;
        for (int i = 0; i < 3; i++) {
            bench.results.next.add(Verdict.UNKNOWN);
        }
        String id = Bench.start(one, "one-backup");
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals(Path.BACKUP, job.getPath());
        assertEquals(4, bench.results.kinds.size());
        assertEquals("file-broken", job.getAttempts().getFirst().getCode());
        assertEquals(530_000L, bench.limit.spent.get(id), "the company made it, so we pay for it");
        assertTrue(minutes(job) < 2, minutes(job) + " minutes");

        reset();
        bench.results.isBroken = true;
        bench.results.always = Verdict.UNKNOWN;
        id = Bench.start(one, "one-backup");
        assertTrue(minutes(end(one, id, Outcome.FAILED, null)) < 3);
        assertEquals(6, bench.results.kinds.size(), "the backup gets three looks of its own");
        assertEquals(2, bench.engine.requests.size());
    }

    @Test
    void aCheckerThatIsAwayDoesNotCountAsABrokenFile () {
        for (int i = 0; i < 5; i++) {
            bench.results.next.add(Verdict.UNKNOWN);
        }
        String id = Bench.start(one, "one-backup");
        bench.until(one, id, Stage.CHECKING);
        for (int i = 0; i < 5; i++) {
            assertTrue(one.worker.turn());
            bench.pass(60);
        }
        bench.results.isBroken = true;
        bench.results.next.add(Verdict.UNKNOWN);
        bench.results.next.add(Verdict.UNKNOWN);
        assertEquals(Path.NORMAL, end(one, id, Outcome.DONE, null).getPath());
    }

    // ---- The permission

    @Test
    void aRunningJobFinishesWithoutThePermissionAndThenItsPhotosGo () {
        bench.photos.add("other", Verdict.FINE);
        String id = Bench.start(one, "two");
        bench.withdraw();
        assertEquals(Set.of("p1"), bench.photos.all.keySet(), "the running one still needs it");
        end(one, id, Outcome.DONE, null);
        assertTrue(bench.photos.all.isEmpty());

        reset();
        id = Bench.start(one, "one");
        end(one, id, Outcome.DONE, null);
        assertEquals(Set.of("p1"), bench.photos.all.keySet(), "with the permission it stays for another try");
    }

    @Test
    void thePermissionIsTakenBackAtAnyMomentWhileTheJobEnds () {
        int at = 1;
        for (boolean more = true; more; at++) {
            reset();
            String id = Bench.start(one, "one");
            bench.until(one, id, Stage.ENDING);
            Server late = bench.server();
            late.fuse.at = at;
            late.fuse.meanwhile = bench::withdraw;
            late.worker.turn();
            assertEquals(Stage.ENDED, bench.job(id).getStage());
            more = late.fuse.count >= at;
            assertEquals(!more, bench.photos.all.containsKey("p1"), "taken back before step " + at);
        }
        assertTrue(at > 6);
    }

    @Test
    void aRefusedResultIsNeverStored () {
        for (String effect : List.of("one-backup", "two-backup")) {
            reset();
            bench.results.always = Verdict.REFUSED;
            String id = Bench.start(one, effect);
            Job job = end(one, id, Outcome.REFUSED, "result");
            assertNull(job.getResultKey());
            assertTrue(bench.files.types.values().stream().noneMatch("image/jpeg"::equals), "not even its small picture");
            assertEquals(1, bench.engine.requests.size());
            assertTrue(bench.tries.ended.get(id).startsWith("true"));
        }
    }

    @Test
    void aFinishedFileThatIsGoneIsNotAskedForAgain () {
        bench.engine.downloadFails = new DownloadFailed("http-404", false);
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.COLLECTING);
        assertTrue(one.worker.turn());
        Job job = end(one, id, Outcome.FAILED, "later");
        assertEquals(1, bench.engine.requests.size());
        assertEquals("http-404", job.getAttempts().getFirst().getCode());
        assertTrue(job.getAttempts().getFirst().getCostMicros() > 0, "we pay for it although nobody gets it");
    }

    @Test
    void fiveTriesWithPausesThenTheCreditsGoBack () {
        bench.engine.downloadFails = new IllegalStateException("away");
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.COLLECTING);
        for (int pause : new int[]{2, 10, 30, 60, 0}) {
            assertTrue(one.worker.turn());
            Job job = bench.job(id);
            assertNull(job.getLeaseUntil(), "an error of ours lets it go at once");
            assertEquals(pause * 1000L, job.getDue().getTime() - bench.clock.millis());
            bench.pass(pause);
        }
        end(one, id, Outcome.FAILED, "later");
        assertEquals(5, bench.engine.downloads);
    }

    /** The storage or the file server of the company is away. The video is made and paid for, so it is not given up after 100 seconds. */
    @Test
    void aFinishedVideoWaitsForTheStorage () {
        for (Stage stage : List.of(Stage.COLLECTING, Stage.CHECKING, Stage.STORING)) {
            for (RuntimeException away : List.of(new UncheckedIOException(new IOException("full")), new DownloadFailed("http-503", true),
                    SdkClientException.create("no answer"))) {
                reset();
                String id = Bench.start(one, "one");
                Job job = bench.until(one, id, stage);
                for (long end = bench.clock.millis() + 15 * 60_000; bench.clock.millis() < end; bench.pass(61)) {
                    assertTrue(one.store.claim() != null, "it is tried again within a minute");
                    one.steps.failed(bench.job(id), away);
                    assertEquals(stage, bench.job(id).getStage());
                }
                assertEquals(Bench.START - job.getCredits(), bench.wallet.balance(Bench.USER).credits(), "nobody gets the credits back while there is hope");
                end(one, id, Outcome.DONE, null);
                assertEquals(1, bench.engine.requests.size(), "it is not made again");
            }
        }
    }

    @Test
    void afterTwentyMinutesWithoutStorageTheCreditsGoBack () {
        bench.engine.downloadFails = new DownloadFailed("no-answer", true);
        String id = Bench.start(one, "one-backup");
        Job begin = bench.until(one, id, Stage.COLLECTING);
        long since = bench.clock.millis();
        Job job = end(one, id, Outcome.FAILED, "later");
        long minutes = (job.getEnded().getTime() - since) / 60_000;
        assertTrue(minutes >= 18 && minutes <= 22, minutes + " minutes");
        assertEquals(1, bench.engine.requests.size(), "a second video would have the same trouble");
        assertTrue(job.getAttempts().getFirst().getCostMicros() > 0, "we pay for it although nobody gets it");
        assertNull(begin.getOutcome());
    }

    /** With many jobs and one worker of each kind, the first ones are finished first. */
    @Test
    void theStoreGivesOnlyTheStagesThatWereAskedForAndTheFirstWhoCame () {
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.COLLECTING);
        Job newer = bench.job(id);
        Job older = bench.job(id).setId("U2:x").setUserCode("U2").setCreated(new Date(newer.getCreated().getTime() - 1000)).setDue(newer.getDue());
        newer.setDue(new Date(newer.getDue().getTime() - 5000));
        bench.mongo.save(newer);
        bench.mongo.insert(older);
        assertNull(one.store.claim(List.of(Stage.READY, Stage.STORING), JobStore.CREATED_FIRST));
        assertEquals("U2:x", one.store.claim(List.of(Stage.COLLECTING), JobStore.CREATED_FIRST).getId());
        assertEquals(id, one.store.claim(List.of(Stage.COLLECTING), JobStore.CREATED_FIRST).getId());
        assertNull(one.store.claim(List.of(Stage.COLLECTING), JobStore.WAITS_LONGEST));
    }

    @Test
    void aServerThatStopsAlwaysAtTheSamePlaceDoesNotTryForever () {
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.CHECKING);
        for (int i = 0; i < 5; i++) {
            assertEquals(i + 1, one.store.claim().getTries());
            bench.pass(JobStore.LEASE);
        }
        end(one, id, Outcome.FAILED, "later");
        assertTrue(bench.results.kinds.isEmpty());
    }

    @Test
    void creditsAreSettledHoweverLongItTakes () {
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.ENDING);
        Server broken = bench.server();
        for (int i = 0; i < 12; i++) {
            Job job = broken.store.claim();
            broken.steps.failed(job, new IllegalStateException("away"));
            assertEquals(Stage.ENDING, bench.job(id).getStage());
            bench.pass(60);
        }
        bench.pass(Duration.ofHours(1));
        end(one, id, Outcome.DONE, null);
    }

    @Test
    void nothingHappensBeforeTheCreditsAreSetAside () {
        String id = Bench.start(one, "one");
        bench.mongo.updateFirst(new Query(), Update.update("stage", Stage.HOLDING)
                .set("tries", 9), Job.class);
        bench.wallet = bench.new FakeWallet();
        bench.pass(Duration.ofHours(1));
        Server late = bench.server();
        late.worker.turn();
        assertEquals(Stage.READY, bench.job(id).getStage(), "first the hold, then the end");
        end(late, id, Outcome.FAILED, "later");
    }

    @Test
    void aFileOfAnUnknownKindIsBroken () {
        bench.engine.givesText = true;
        String id = Bench.start(one, "one");
        end(one, id, Outcome.FAILED, null);
        assertTrue(bench.files.all.isEmpty());
        assertNull(FileType.of("{\"error\": \"none\"}".getBytes()));
        assertEquals(FileType.WEBP, FileType.of("RIFF1234WEBPVP8 ".getBytes()));
        assertEquals(FileType.JPEG, FileType.of(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0}));
    }

    @Test
    void aPhotoThatIsGoneEndsIt () {
        String id = Bench.start(one, "one");
        bench.photos.all.clear();
        end(one, id, Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size());
    }

    // ---- The clip of a user

    private String sentClip (String request) {
        return (String) bench.engine.requests.get(request).work().input().get("video_url");
    }

    @Test
    void aClipIsCutToWhatWasPaid () {
        bench.dance(10_000);
        String id = Bench.start(one, "dance");
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals(List.of(5), bench.cutter.cuts);
        String cut = job.getMade().get("step1clip");
        assertTrue(cut.matches("user/st/[a-z0-9]{32}\\.mp4"), cut);
        assertEquals("video/mp4 " + cut, sentClip("r1"));
        assertEquals("clip c1 cut to 5", new String(bench.files.all.get(cut)));
        assertEquals("video/mp4", bench.files.types.get(cut));

        one.userFiles.tidy();
        assertTrue(bench.files.all.containsKey(cut));
        bench.pass(Duration.ofHours(25));
        one.userFiles.tidy();
        assertFalse(bench.files.all.containsKey(cut), "it goes with the other files in between");
    }

    @Test
    void aClipThatIsNotLongerStaysAsItIs () {
        for (int millis : new int[]{3000, 5000, 5100}) {
            reset();
            bench.dance(millis);
            Job job = end(one, Bench.start(one, "dance"), Outcome.DONE, null);
            assertEquals("video/mp4 user/ph/c1.mp4", sentClip("r1"));
            assertTrue(bench.cutter.cuts.isEmpty() && !job.getMade().containsKey("step1clip"));
        }
        reset();
        bench.dance(5101);
        end(one, Bench.start(one, "dance"), Outcome.DONE, null);
        assertEquals(List.of(5), bench.cutter.cuts);
    }

    @Test
    void anotherTryUsesTheSameCut () {
        bench.dance(10_000);
        bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "http-429"));
        bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "http-429"));
        end(one, Bench.start(one, "dance"), Outcome.DONE, null);
        assertEquals(List.of(5), bench.cutter.cuts);

        // Its name was written down, but the server stopped before the file was there
        reset();
        bench.dance(10_000);
        bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "http-429"));
        String id = Bench.start(one, "dance");
        assertTrue(one.worker.turn());
        String cut = bench.job(id).getMade().get("step1clip");
        bench.files.all.remove(cut);
        end(one, id, Outcome.DONE, null);
        assertEquals("video/mp4 " + cut, sentClip("r1"));
        assertTrue(bench.files.all.containsKey(cut));
    }

    @Test
    void theBackupGetsACutOfItsOwn () {
        bench.dance(10_000);
        bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "no_media_generated", true));
        Job job = end(one, Bench.start(one, "dance-backup"), Outcome.DONE, null);
        assertEquals(Path.BACKUP, job.getPath());
        assertEquals("video/mp4 " + job.getMade().get("step1clip"), sentClip("r2"));
        assertEquals("video/mp4 " + job.getMade().get("normal-step1clip"), sentClip("r1"), "or nobody would delete that file");
        one.service.delete(Bench.USER, job.getPhoneId());
        assertTrue(bench.files.all.keySet().stream().noneMatch(key -> key.startsWith("user/st/")), "deleted with the item");
        assertFalse(bench.photos.all.containsKey("c1"));
    }

    @Test
    void withoutTheClipTheCreditsGoBack () {
        bench.dance(10_000);
        String id = Bench.start(one, "dance-backup");
        bench.photos.all.remove("c1");
        end(one, id, Outcome.FAILED, "later");

        reset();
        bench.dance(10_000);
        id = Bench.start(one, "dance-backup");
        bench.files.all.remove("user/ph/c1.mp4");
        end(one, id, Outcome.FAILED, "later");

        reset();
        bench.dance(10_000);
        bench.cutter.cannotRead = true;
        end(one, Bench.start(one, "dance-backup"), Outcome.FAILED, "later");
        assertEquals(0, bench.engine.requests.size(), "the backup would need the same clip");
        assertTrue(bench.tries.ended.isEmpty());
    }

    @Test
    void aServerWithoutRoomForTheCutTriesAgain () {
        bench.dance(10_000);
        bench.cutter.busy = 7;
        // After that the company is away too. That counts on its own
        for (int i = 0; i < 4; i++) {
            bench.engine.refuses.add(new NotSent(Why.TRY_AGAIN, "http-429"));
        }
        Job job = end(one, Bench.start(one, "dance"), Outcome.DONE, null);
        assertTrue(minutes(job) < 11);

        reset();
        bench.dance(10_000);
        bench.cutter.busy = Integer.MAX_VALUE;
        job = end(one, Bench.start(one, "dance"), Outcome.FAILED, "later");
        assertTrue(minutes(job) >= 19 && minutes(job) <= 21, minutes(job) + " minutes");
        assertEquals(0, bench.engine.requests.size());
        assertNull(job.getSpendDay());
    }

    // ---- What an effect asks to look at

    @Test
    void theChecksOfTheEffectReachEveryResult () {
        for (String[] want : new String[][]{{"strict", " strictly"}, {"not-famous", " without known people"}, {"one-face", ""}}) {
            reset();
            bench.effects.get("two-backup").setChecks(List.of(want[0]));
            bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "no_media_generated", true));
            String id = Bench.start(one, "two-backup");
            // The job goes on as it began
            bench.effects.get("two-backup").setChecks(null);
            assertEquals(Path.BACKUP, end(one, id, Outcome.DONE, null).getPath());
            assertEquals(List.of("image" + want[1], "video" + want[1]), bench.results.kinds);
        }
        bench.effects.get("two-backup").setChecks(null);
    }

    /** The tier says it, so it is asked of the backup too. */
    @Test
    void aStickerMustBeTransparent () {
        bench.effects.get("picture").getRecipe().setBackup(List.of(new Step().setModel("sketcher").setTier("normal").setPrompt("again").setImages(List.of("photo"))));
        bench.models.get("painter").tier("normal").setSettings(Map.of("background", "transparent"));
        bench.results.isBroken = true;
        bench.results.always = Verdict.UNKNOWN;
        Job job = end(one, Bench.start(one, "picture"), Outcome.FAILED, null);
        assertEquals("file-broken", job.getAttempts().getFirst().getCode());
        assertEquals(List.of("image without background", "image without background", "image without background", "image", "image", "image"), bench.results.kinds);
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
    }

    // ---- Our music under a copied dance

    private String result (Job job) {
        return new String(bench.files.all.get(job.getResultKey()), StandardCharsets.ISO_8859_1).substring(13);
    }

    @Test
    void theResultGetsItsMusic () {
        bench.withMusic("one");
        String id = Bench.start(one, "one");
        // The job goes on as it began
        bench.effects.get("one").getRecipe().setMusic(null);
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals("video with a beat", result(job));
        assertEquals("video", new String(bench.files.all.get(job.getMade().get("step1"))).substring(13), "that one stays as it came");
        assertEquals(List.of(5042), bench.music.lengths);
        assertEquals("video/mp4", bench.files.types.get(job.getResultKey()));
        one.service.delete(Bench.USER, job.getPhoneId());
        assertFalse(bench.raw(id).containsKey("music"));
        assertTrue(bench.files.all.containsKey(Bench.BEAT), "it is ours");
    }

    @Test
    void theBackupGetsTheSameMusic () {
        bench.withMusic("one-backup");
        bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "no_media_generated", true));
        Job job = end(one, Bench.start(one, "one-backup"), Outcome.DONE, null);
        assertEquals(Path.BACKUP, job.getPath());
        assertEquals("video with a beat", result(job));
    }

    @Test
    void aBusyServerAddsTheMusicLater () {
        bench.withMusic("one");
        bench.music.busy = 6;
        Job job = end(one, Bench.start(one, "one"), Outcome.DONE, null);
        assertEquals("video with a beat", result(job));
        assertEquals(7, bench.music.lengths.size());

        // Nobody waits for ever for a video that is finished
        reset();
        bench.withMusic("one");
        bench.music.busy = Integer.MAX_VALUE;
        job = end(one, Bench.start(one, "one"), Outcome.DONE, null);
        assertEquals("video", result(job));
        assertEquals(10, bench.music.lengths.size());
        assertTrue(minutes(job) < 10, minutes(job) + " minutes");
    }

    /** The storage was away for more than seven minutes, and when it is back ffmpeg is busy once. */
    @Test
    void aBusyServerAfterALongFaultOfTheStorageStillAddsTheMusic () {
        bench.withMusic("one");
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.STORING);
        for (int i = 0; i < 12; i++) {
            assertEquals(id, one.store.claim().getId());
            one.steps.failed(bench.job(id), SdkClientException.create("no answer"));
            bench.pass(61);
        }
        bench.music.busy = 3;
        Job job = end(one, id, Outcome.DONE, null);
        assertEquals("video with a beat", result(job));
        assertEquals(3, job.getMusicWaits());
    }

    /** The time of the whole job ends while it waits. Then the video is given as it is. */
    @Test
    void aBusyServerNeverLosesTheVideo () {
        bench.withMusic("one");
        bench.music.busy = Integer.MAX_VALUE;
        String id = Bench.start(one, "one");
        bench.until(one, id, Stage.STORING);
        bench.pass(Duration.ofMinutes(28).plusSeconds(50));
        assertEquals("video", result(end(one, id, Outcome.DONE, null)));
    }

    @Test
    void withoutTheMusicTheVideoIsStillGood () {
        bench.withMusic("one");
        bench.music.cannotRead = true;
        assertEquals("video", result(end(one, Bench.start(one, "one"), Outcome.DONE, null)));

        reset();
        bench.withMusic("one");
        bench.files.all.remove(Bench.BEAT);
        assertEquals("video", result(end(one, Bench.start(one, "one"), Outcome.DONE, null)));
        assertTrue(bench.music.lengths.isEmpty());
    }
}
