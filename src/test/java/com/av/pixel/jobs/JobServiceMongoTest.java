package com.av.pixel.jobs;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeView;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.controller.v2.JobController;
import com.av.pixel.dao.User;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.NotSent;
import com.av.pixel.engines.Engine.NotSent.Why;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Agreed;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobService.Started;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.Verdict;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What the app asks for. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobServiceMongoTest {

    private Bench bench;
    private Server server;
    private JobService service;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        server = bench.server();
        service = server.service;
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private Refusal refused (int status, String code, Executable call) {
        Refusal refusal = assertThrows(Refusal.class, call);
        assertEquals(code, refusal.getData().get("code"));
        assertEquals(status, refusal.getStatus().value());
        return refusal;
    }

    /** Refused before anything was written or taken. */
    private Refusal refusedAtOnce (int status, String code, StartJobRequest request) {
        Refusal refusal = refused(status, code, () -> service.start(Bench.USER, request));
        assertEquals(0, bench.mongo.getCollection("gen_jobs").countDocuments());
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
        return refusal;
    }

    private void isMissing (Executable call) {
        assertEquals("missing", assertThrows(Refusal.class, call).getData().get("code"));
    }

    // ---- Starting

    @Test
    void theAnswerToTheApp () {
        StartJobRequest request = Bench.request("two");
        Started started = service.start(Bench.USER, request);
        assertTrue(started.isNew());
        Map<String, Object> job = started.job();
        assertEquals(List.of("id", "state", "effect", "title", "kind", "credits", "free", "step", "elapsed", "usual", "created", "seen", "photos"), List.copyOf(job.keySet()));
        assertEquals(request.getId(), job.get("id"));
        assertEquals("checking", job.get("state"));
        assertEquals(List.of("https://files.test/user/ph/p1-s.jpg"), job.get("photos"));
        assertEquals(800, bench.wallet.balance(Bench.USER).credits());
        assertEquals(200, bench.wallet.balance(Bench.USER).held());

        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        job = service.read(Bench.USER, request.getId());
        assertEquals("done", job.get("state"));
        assertEquals(2, job.get("step"));
        Map<?, ?> result = (Map<?, ?>) job.get("result");
        assertEquals(List.of("url", "poster", "width", "height", "seconds", "expires"), List.copyOf(result.keySet()));
        assertEquals(5L, result.get("seconds"));
        assertEquals(bench.clock.millis() + 3_600_000, result.get("expires"));
    }

    @Test
    void statesOnTheWay () {
        String id = Bench.start(server, "two");
        Map<Stage, String> states = new HashMap<>();
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < 100 && bench.job(id).getStage() != Stage.ENDED; i++) {
            Job job = bench.job(id);
            String state = (String) server.views.of(job).get("state");
            states.put(job.getStage(), state);
            if (seen.isEmpty() || !seen.getLast().equals(state)) {
                seen.add(state);
            }
            if (!server.worker.turn()) {
                bench.pass(1);
            }
        }
        assertEquals(List.of("checking", "creating", "saving"), seen, "it never goes back");
        assertEquals("saving", states.get(Stage.ENDING), "not done before another one can start");
    }

    @Test
    void theSmallOptionHasItsOwnPriceAndTier () {
        StartJobRequest request = Bench.request("one").setOptions(Map.of("size", "small")).setCredits(140);
        service.start(Bench.USER, request);
        Job job = bench.job(JobStore.key(Bench.USER, request.getId()));
        assertEquals(140, job.getCredits());
        assertEquals("small", job.getNormal().getFirst().getTier());
        bench.finish(server, job.getId());
        assertEquals(115_000L, bench.limit.spent.get(job.getId()));
        assertEquals(860, bench.wallet.balance(Bench.USER).credits());
    }

    @Test
    void whatIsRefusedBeforeAnythingIsWritten () {
        assertEquals(200, refusedAtOnce(409, "price", Bench.request("one").setCredits(199)).getData().get("credits"));
        refusedAtOnce(409, "price", Bench.request("one").setOptions(Map.of("size", "small")));
        refusedAtOnce(400, "form", Bench.request("one").setCredits(null));
        refusedAtOnce(400, "form", Bench.request("one").setId("P1:x"));
        refusedAtOnce(400, "form", Bench.request("one").setId(UUID.randomUUID().toString().toUpperCase()));
        refusedAtOnce(400, "form", Bench.request("one").setPhotos(null));
        refusedAtOnce(400, "form", Bench.request("one").setPhotos(Map.of("photo", "p1", "more", "p1")));
        refusedAtOnce(400, "form", Bench.request("one").setOptions(Map.of("size", "huge")));
        refusedAtOnce(400, "form", Bench.request("one").setWords(Map.of("name", "a".repeat(21))));
        refusedAtOnce(409, "off", Bench.request("nothing"));
        bench.state.getOffEffects().add("one");
        refusedAtOnce(409, "off", Bench.request("one"));
        bench.state.getOffEffects().clear();
        bench.state.getOffModels().add("mover");
        refusedAtOnce(409, "off", Bench.request("one"));
        bench.state.getOffModels().clear();

        bench.tries.tooMany = true;
        refusedAtOnce(429, "tries", Bench.request("one"));
        bench.tries.tooMany = false;
        bench.limit.full = SpendLimit.Full.DAY;
        refusedAtOnce(503, "later", Bench.request("one"));
        bench.limit.full = SpendLimit.Full.USER;
        refusedAtOnce(429, "tries", Bench.request("one"));
        bench.limit.full = null;
        bench.engine.isOn = false;
        refusedAtOnce(503, "later", Bench.request("one"));
        bench.engine.isOn = true;
        bench.results.canCheckVideos = false;
        refusedAtOnce(503, "later", Bench.request("one"));
        bench.results.canCheckVideos = true;
        bench.effects.get("one").setCredits(0).setForm(bench.effects.get("one").getForm().subList(0, 1));
        refusedAtOnce(409, "off", Bench.request("one").setOptions(null).setWords(null).setCredits(0));
    }

    @Test
    void aMustSwitchHasToBeOn () {
        bench.ask("one");
        for (Map<String, Boolean> switches : Arrays.<Map<String, Boolean>>asList(null, Map.of("snow", true), Map.of("agreed", false))) {
            Refusal refusal = refusedAtOnce(422, "agree", Bench.request("one").setSwitches(switches));
            assertEquals("agreed: Please confirm this first.", refusal.getData().get("key") + ": " + refusal.getMessage());
        }
        assertTrue(bench.safety.read.isEmpty(), "nobody is paid to read the words before");
        refusedAtOnce(400, "form", Bench.request("one").setSwitches(Map.of("other", true)));

        Date at = Date.from(bench.clock.now);
        StartJobRequest request = Bench.request("one").setSwitches(Map.of("agreed", true));
        String id = JobStore.key(Bench.USER, request.getId());
        service.start(Bench.USER, request);
        List<Agreed> agreed = List.of(new Agreed().setKey("agreed").setLabel("This is me, or they agreed").setAt(at));
        assertEquals(agreed, bench.job(id).getAgreed());
        bench.finish(server, id);
        service.delete(Bench.USER, request.getId());
        assertEquals(agreed, bench.job(id).getAgreed(), "it stays when the photo and words go");
        bench.photos.add("p1", Verdict.FINE, new Face(25, 35, .3));
        assertNull(bench.job(Bench.start(server, "two")).getAgreed(), "nothing was asked");
    }

    @Test
    void wordsAreCheckedBeforeTheyAreKept () {
        bench.safety.words = Verdict.REFUSED;
        assertEquals("name", refusedAtOnce(422, "words", Bench.request("one")).getData().get("key"));
        assertEquals(List.of("SECRET-WORD"), bench.safety.read);
        bench.safety.words = Verdict.UNKNOWN;
        refusedAtOnce(503, "later", Bench.request("one"));
        bench.safety.read.clear();
        service.start(Bench.USER, Bench.request("one").setWords(null));
        assertTrue(bench.safety.read.isEmpty(), "nothing to check");
    }

    @Test
    void photosThatDoNotFit () {
        Face adult = new Face(25, 35, .3);
        bench.photos.add("empty", Verdict.FINE);
        bench.photos.add("child", Verdict.FINE, adult, new Face(8, 15, .1));
        bench.photos.add("bad", Verdict.REFUSED, adult);
        bench.photos.add("unknown", Verdict.UNKNOWN, adult);
        assertEquals("unsafe", problem("bad"));
        assertEquals("unreadable", problem("of-somebody-else"));
        refusedAtOnce(503, "later", Bench.request("one").setPhotos(Map.of("photo", "unknown")));
        bench.effects.get("one").setAdultsOnly(true);
        assertEquals("face", problem("empty"));
        assertEquals("adult", problem("child"));
        service.start(Bench.USER, Bench.request("one"));
    }

    private Object problem (String photo) {
        Refusal refusal = refusedAtOnce(422, "photo", Bench.request("one").setPhotos(Map.of("photo", photo)));
        assertEquals("photo", refusal.getData().get("key"));
        return refusal.getData().get("reason");
    }

    @Test
    void aClipAndAPhotoCannotChangePlaces () {
        bench.dance(4000);
        bench.photos.addClip("c2", 4000);
        refusedAtOnce(400, "form", Bench.danceRequest("dance").setPhotos(Map.of("photo", "p1", "moves", "p1")));
        refusedAtOnce(400, "form", Bench.danceRequest("dance").setPhotos(Map.of("photo", "c2", "moves", "c1")));
        refusedAtOnce(400, "form", Bench.danceRequest("dance").setPhotos(Map.of("photo", "p1")));
        refusedAtOnce(400, "form", Bench.request("one").setPhotos(Map.of("photo", "c1")));
        bench.dreamer();
        refusedAtOnce(400, "form", Bench.idea("A fox").setPhotos(Map.of("photo", "c1")));
        Refusal gone = refusedAtOnce(422, "photo", Bench.danceRequest("dance").setPhotos(Map.of("photo", "p1", "moves", "gone")));
        assertEquals("moves unreadable", gone.getData().get("key") + " " + gone.getData().get("reason"));

        Map<String, Object> job = service.start(Bench.USER, Bench.danceRequest("dance")).job();
        assertEquals(List.of("https://files.test/user/ph/p1-s.jpg", "https://files.test/user/ph/c1-s.jpg"), job.get("photos"), "a picture of the clip, not the clip");
    }

    /** It was looked at when it came, with other rules than a photo has. */
    @Test
    void aClipIsNotDecidedAgain () {
        bench.dance(4000);
        bench.effects.get("dance").setChecks(List.of("one-face", "not-famous", "no-face"));
        assertTrue(service.start(Bench.USER, Bench.danceRequest("dance")).isNew());
        assertEquals(Map.of("p1", 1), bench.photos.asked);
    }

    private String checked (String effect, String photo) {
        Refusal refusal = refusedAtOnce(422, "photo", Bench.request(effect).setPhotos(Map.of("photo", photo)));
        assertEquals("photo", refusal.getData().get("key"));
        return refusal.getData().get("reason") + ": " + refusal.getMessage();
    }

    @Test
    void whatAnEffectAsksToLookAt () {
        Face adult = new Face(25, 35, .3);
        bench.photos.add("empty", Verdict.FINE);
        bench.photos.add("two", Verdict.FINE, adult, new Face(25, 35, .2));
        bench.photos.add("child", Verdict.FINE, new Face(4, 8, .2));
        bench.effects.get("one").setChecks(List.of("one-face"));
        assertEquals("face: This effect needs a photo with a clear face.", checked("one", "empty"));
        assertEquals("faces: We can see more than one face. Choose a photo of one person.", checked("one", "two"));

        // Not for adults only, and still nobody can send a child as a pet
        bench.effects.get("one").setChecks(List.of("no-face")).getForm().getFirst().setSubject("pet");
        assertEquals("person: This effect is for pets and things. Choose a photo without people.", checked("one", "child"));
        assertTrue(service.start(Bench.USER, Bench.request("one").setPhotos(Map.of("photo", "empty"))).isNew());
    }

    @Test
    void wellKnownPeopleAreLookedForOnce () {
        bench.effects.get("one").setChecks(List.of("not-famous"));
        bench.photos.people = Verdict.UNKNOWN;
        refusedAtOnce(503, "later", Bench.request("one"));
        bench.photos.people = Verdict.REFUSED;
        for (int i = 0; i < 2; i++) {
            assertTrue(checked("one", "p1").startsWith("known: This looks like a well-known person."));
        }
        assertEquals(Map.of("p1", 2), bench.photos.asked, "asked again only while there was no answer");
        bench.photos.add("bad", Verdict.REFUSED, new Face(25, 35, .3));
        checked("one", "bad");
        assertFalse(bench.photos.asked.containsKey("bad"), "nothing is paid for a photo that is refused anyway");
        service.start(Bench.USER, Bench.request("two"));
        assertEquals(Map.of("p1", 2), bench.photos.asked, "other effects do not ask");
    }

    @Test
    void photosStayUntilADayAfterTheLatestEnd () {
        Bench.start(server, "one");
        assertFalse(bench.photos.all.get("p1").getKeepUntil().toInstant().isBefore(bench.clock.now.plus(Duration.ofMinutes(30 + 24 * 60))));
    }

    @Test
    void nothingNewWithoutThePermission () {
        StartJobRequest request = Bench.request("one");
        service.start(Bench.USER, request);
        bench.withdraw();
        assertFalse(service.start(Bench.USER, request).isNew(), "a lost answer can still be fetched");
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertEquals("done", service.start(Bench.USER, request).job().get("state"));
        assertEquals(1, refused(403, "consent", () -> service.start(Bench.USER, Bench.request("one"))).getData().get("version"));
        assertEquals(1, bench.engine.requests.size());
        assertEquals(800, bench.wallet.balance(Bench.USER).credits());
    }

    @Test
    void withTheSheetSwitchedOffOnlyWhoSaidStopIsAsked () {
        bench.mongo.updateFirst(new Query(), new Update().unset("consentVersion").unset("consentAt"), User.class);
        refused(403, "consent", () -> service.start(Bench.USER, Bench.request("one")));
        bench.state.setOffConsent(true);
        StartJobRequest request = Bench.request("one");
        assertTrue(service.start(Bench.USER, request).isNew());
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertTrue(bench.photos.all.containsKey("p1"), "the photo is kept as for everybody else");
        assertNull(bench.mongo.findAll(User.class).getFirst().getConsentVersion());
        bench.withdraw();
        refused(403, "consent", () -> service.start(Bench.USER, Bench.request("one")));
    }

    @Test
    void whoIsStoppedKeepsWhatIsThereAndStartsNothing () {
        StartJobRequest request = Bench.request("one");
        service.start(Bench.USER, request);
        bench.mongo.insert(new StoppedUser().setUserCode(Bench.USER).setReason("a"));
        assertFalse(service.start(Bench.USER, request).isNew(), "a lost answer can still be fetched");
        assertEquals("DONE", bench.finish(server, JobStore.key(Bench.USER, request.getId())).getOutcome().name());
        assertEquals("You can't make new things with this account. Write to us if you think this is a mistake.",
                refused(403, "stopped", () -> service.start(Bench.USER, Bench.request("one"))).getMessage());
        refused(403, "stopped", () -> service.start(Bench.USER, Bench.idea("A fox in the snow")));
        assertEquals(1, bench.engine.requests.size());
        assertEquals(800, bench.wallet.balance(Bench.USER).credits());
        assertEquals(1, service.list(Bench.USER, null, null).items().size());
        service.delete(Bench.USER, request.getId());
    }

    @Test
    void aMissingKeyIsReportedOnceAMinute () {
        Logger logger = (Logger) LoggerFactory.getLogger(JobService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            bench.engine.isOn = false;
            for (int i = 0; i < 3; i++) {
                refusedAtOnce(503, "later", Bench.request("one"));
            }
            assertEquals(1, logs.list.size());
            assertTrue(logs.list.getFirst().getFormattedMessage().startsWith("[CRITICAL]"));
            bench.pass(61);
            refusedAtOnce(503, "later", Bench.request("one"));
            assertEquals(2, logs.list.size());
        } finally {
            logger.detachAppender(logs);
        }
    }

    // ---- The same wish again

    @Test
    void theSameIdIsTheSameJob () {
        StartJobRequest request = Bench.request("one");
        service.start(Bench.USER, request);
        Started again = service.start(Bench.USER, request);
        assertFalse(again.isNew());
        assertEquals(200, bench.wallet.balance(Bench.USER).held());
        refused(409, "different", () -> service.start(Bench.USER, Bench.request("two").setId(request.getId())));
        refused(409, "different", () -> service.start(Bench.USER, Bench.request("one").setId(request.getId()).setWords(Map.of("name", "other"))));

        // Also long after, whatever changed in the meantime
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        bench.state.getOffEffects().add("one");
        assertEquals("done", service.start(Bench.USER, request).job().get("state"));
        assertEquals(1, bench.engine.requests.size());

        // An id of another user is another job
        isMissing(() -> service.read("P2", request.getId()));
        isMissing(() -> service.delete("P2", request.getId()));
    }

    @Test
    void onlyOneAtATime () {
        StartJobRequest first = Bench.request("one");
        service.start(Bench.USER, first);
        Refusal refusal = refused(409, "busy", () -> service.start(Bench.USER, Bench.request("two")));
        assertEquals(first.getId(), ((Map<?, ?>) refusal.getData().get("job")).get("id"));
        bench.finish(server, JobStore.key(Bench.USER, first.getId()));
        assertTrue(service.start(Bench.USER, Bench.request("two")).isNew());
    }

    @Test
    void tooFewCreditsThenTheSameIdAgain () {
        bench.wallet.free.put(Bench.USER, 199);
        StartJobRequest request = Bench.request("one");
        String id = JobStore.key(Bench.USER, request.getId());
        for (int i = 0; i < 2; i++) {
            Refusal refusal = refused(402, "credits", () -> service.start(Bench.USER, request));
            assertEquals(200, refusal.getData().get("needs"));
            assertEquals(199, refusal.getData().get("credits"));
        }
        assertEquals(Outcome.UNPAID, bench.job(id).getOutcome());
        assertNull(service.current(Bench.USER), "the app does not see it");
        assertNull(bench.limit.spent.get(id));
        refused(409, "different", () -> service.start(Bench.USER, Bench.request("two").setId(request.getId())));

        bench.wallet.free.put(Bench.USER, 1000);
        assertTrue(service.start(Bench.USER, request).isNew());
        Job job = bench.finish(server, id);
        assertEquals(Outcome.DONE, job.getOutcome());
        bench.isSettled(job);
    }

    @Test
    void whatWasNeverPaidIsForgotten () {
        bench.wallet.free.put(Bench.USER, 0);
        StartJobRequest request = Bench.request("one");
        refused(402, "credits", () -> service.start(Bench.USER, request));
        isMissing(() -> service.delete(Bench.USER, request.getId()));
        bench.pass(Duration.ofHours(25));
        server.userFiles.tidy();
        assertNull(bench.job(JobStore.key(Bench.USER, request.getId())));
    }

    @Test
    void doubleTaps () throws Exception {
        for (int round = 0; round < 10; round++) {
            bench.reset();
            StartJobRequest request = Bench.request("one");
            List<Object> answers = together(8, i -> bench.server().service.start(Bench.USER, request));
            assertEquals(1, answers.stream().filter(answer -> answer instanceof Started started && started.isNew()).count(), answers.toString());
            assertTrue(answers.stream().allMatch(answer -> answer instanceof Started started && request.getId().equals(started.job().get("id"))), answers.toString());
            assertEquals(1, bench.mongo.getCollection("gen_jobs").countDocuments());
            assertEquals(1, bench.wallet.holds.size());
        }
    }

    @Test
    void differentItemsAtTheSameMoment () throws Exception {
        for (int round = 0; round < 10; round++) {
            bench.reset();
            List<Object> answers = together(8, i -> bench.server().service.start(Bench.USER, Bench.request("one")));
            assertEquals(1, answers.stream().filter(Started.class::isInstance).count(), answers.toString());
            assertTrue(answers.stream().filter(Refusal.class::isInstance).allMatch(answer -> "busy".equals(((Refusal) answer).getData().get("code"))));
            assertEquals(8, answers.stream().filter(answer -> answer instanceof Started || answer instanceof Refusal).count(), answers.toString());
            assertEquals(800, bench.wallet.balance(Bench.USER).credits());
        }
    }

    @Test
    void doubleTapsAfterTooFewCredits () throws Exception {
        for (int round = 0; round < 10; round++) {
            bench.reset();
            bench.wallet.free.put(Bench.USER, 0);
            StartJobRequest request = Bench.request("one");
            refused(402, "credits", () -> bench.server().service.start(Bench.USER, request));
            bench.wallet.free.put(Bench.USER, 250);
            List<Object> answers = together(4, i -> bench.server().service.start(Bench.USER, request));
            assertTrue(answers.stream().allMatch(Started.class::isInstance), answers.toString());
            assertEquals(50, bench.wallet.balance(Bench.USER).credits());
        }
    }

    private interface Tap {
        Object at (int i);
    }

    private static List<Object> together (int count, Tap tap) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(count)) {
            List<Future<Object>> taps = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int number = i;
                taps.add(threads.submit(() -> {
                    go.await();
                    try {
                        return tap.at(number);
                    } catch (RuntimeException e) {
                        return e;
                    }
                }));
            }
            go.countDown();
            List<Object> answers = new ArrayList<>();
            for (Future<Object> answer : taps) {
                answers.add(answer.get());
            }
            return answers;
        }
    }

    // ---- Afterwards

    @Test
    void theAppSeesTheRunningOneThenTheOneItDidNotSee () {
        assertNull(service.current(Bench.USER));
        StartJobRequest request = Bench.request("one");
        service.start(Bench.USER, request);
        service.seen(Bench.USER, request.getId());
        assertEquals("checking", ((Map<?, ?>) service.current(Bench.USER)).get("state"));
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertEquals("done", ((Map<?, ?>) service.current(Bench.USER)).get("state"), "it was not over when it was seen");
        service.seen(Bench.USER, request.getId());
        assertNull(service.current(Bench.USER));
        assertEquals(true, service.read(Bench.USER, request.getId()).get("seen"));
    }

    @Test
    void theUsualTimeIsTheMiddleOfTheLastOnes () {
        for (int seconds : new int[]{20, 90, 40}) {
            bench.engine.time = Duration.ofSeconds(seconds);
            bench.finish(server, Bench.start(server, "one"));
        }
        long usual = (long) bench.server().views.of(bench.job(Bench.start(server, "one"))).get("usual");
        assertTrue(usual >= 40 && usual < 60, usual + " s");
    }

    @Test
    void deletingRemovesEverythingButTheAccounts () {
        StartJobRequest request = Bench.request("two");
        String id = JobStore.key(Bench.USER, request.getId());
        service.start(Bench.USER, request);
        refused(409, "running", () -> service.delete(Bench.USER, request.getId()));
        assertFalse(server.userFiles.deleteAll(Bench.USER));
        assertFalse(bench.photos.all.isEmpty(), "the running one needs it");
        bench.finish(server, id);
        assertFalse(bench.files.all.isEmpty());
        service.delete(Bench.USER, request.getId());
        assertTrue(bench.files.all.isEmpty());
        assertTrue(bench.photos.all.isEmpty(), "what it was made from goes too");

        String left = bench.raw(id).toJson();
        for (String secret : List.of("SECRET", "secret", "user/", "file:", "Title of", "p1", "s/r1")) {
            assertFalse(left.contains(secret), secret + " is still in " + left);
        }
        Job job = bench.job(id);
        assertEquals(200, job.getCredits());
        assertEquals(Outcome.DONE, job.getOutcome());
        assertNotNull(job.getCreated());
        assertNotNull(job.getEnded());
        assertEquals(280_000L, job.getAttempts().stream().mapToLong(Job.Attempt::getCostMicros).sum());
        isMissing(() -> service.read(Bench.USER, request.getId()));
        assertNull(service.current(Bench.USER));
        // A late repetition of the wish must not make it again
        refused(409, "different", () -> service.start(Bench.USER, request));
        service.delete(Bench.USER, request.getId());
    }

    @Test
    void aDeletionThatWasInterruptedIsFinished () {
        String id = Bench.start(server, "two");
        bench.finish(server, id);
        server.store.forget(id);
        assertFalse(bench.files.all.isEmpty());
        server.userFiles.tidy();
        assertTrue(bench.files.all.isEmpty());
        assertTrue(bench.photos.all.isEmpty());
        assertFalse(bench.raw(id).toJson().contains("p1"));
        assertTrue(server.store.outOfDate().isEmpty());
    }

    @Test
    void filesInBetweenGoAfterADay () {
        String id = Bench.start(server, "two");
        Job job = bench.finish(server, id);
        assertEquals(4, bench.files.all.size());
        bench.pass(Duration.ofHours(23));
        server.userFiles.tidy();
        assertEquals(4, bench.files.all.size());
        bench.pass(Duration.ofHours(2));
        server.userFiles.tidy();
        assertEquals(Set.of(job.getResultKey(), job.getPosterKey()), bench.files.all.keySet(), "the result stays");
        assertEquals("done", service.read(Bench.USER, job.getPhoneId()).get("state"));
    }

    /** Whoever wrote something and never comes back must not leave it with us. */
    @Test
    void wordsPromptsAndAddressesGoAfterADay () {
        for (int way = 0; way < 3; way++) {
            bench.reset();
            switch (way) {
                case 1 -> bench.engine.looks.put(Bench.MOVE, new Look(State.REFUSED, null, "content_policy_violation", true));
                case 2 -> bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "internal_error", true));
                default -> {
                }
            }
            StartJobRequest request = Bench.request("two");
            String id = JobStore.key(Bench.USER, request.getId());
            server = bench.server();
            server.service.start(Bench.USER, request);
            String secret = bench.finish(server, id).getAttempts().size() + bench.job(id).getAttempts().getFirst().getSecret();
            bench.pass(Duration.ofHours(23));
            server.userFiles.tidy();
            assertTrue(bench.raw(id).toJson().contains("SECRET-WORD"));
            bench.pass(Duration.ofHours(2));
            server.userFiles.tidy();

            String left = bench.raw(id).toJson();
            for (String part : List.of("SECRET", "secret-supplier", "p1", "file:", "s/r1", secret.substring(1))) {
                assertFalse(left.contains(part), part + " is still in " + left);
            }
            assertTrue(server.store.outOfDate().isEmpty());
            // What the app shows and what we need for the credits stays
            Map<String, Object> job = server.service.read(Bench.USER, request.getId());
            assertEquals(List.of("done", "refused", "failed").get(way), job.get("state"));
            assertEquals("Title of two", job.get("title"));
            assertEquals(280_000L, bench.job(id).getAttempts().stream().mapToLong(Job.Attempt::getCostMicros).sum());
            // A late repetition finds its item and makes nothing new
            assertFalse(server.service.start(Bench.USER, request).isNew());
            assertEquals(2, bench.engine.requests.size());
            server.service.delete(Bench.USER, request.getId());
        }
    }

    @Test
    void anOldItemDoesNotSpoilTheUsualTime () {
        Job old = bench.finish(server, Bench.start(server, "two"));
        bench.pass(Duration.ofHours(25));
        server.userFiles.tidy();
        server.service.read(Bench.USER, old.getPhoneId());
        assertEquals(70L, server.service.start(Bench.USER, Bench.request("two")).job().get("usual"), "a picture and a video");
    }

    @Test
    void deletingAnItemDeletesItsPhotoUnlessAnotherNeedsIt () {
        Job first = bench.finish(server, Bench.start(server, "one"));
        Job second = bench.finish(server, Bench.start(server, "two"));
        service.delete(Bench.USER, first.getPhoneId());
        assertEquals(Set.of("p1"), bench.photos.all.keySet(), "the second one was made from it too");
        service.delete(Bench.USER, second.getPhoneId());
        assertTrue(bench.photos.all.isEmpty());
    }

    @Test
    void aPhotoOfTheRunningItemStays () {
        Job first = bench.finish(server, Bench.start(server, "one"));
        String running = Bench.start(server, "one");
        service.delete(Bench.USER, first.getPhoneId());
        assertEquals(Outcome.DONE, bench.finish(server, running).getOutcome());
    }

    @Test
    void refusedFilesGoToo () {
        bench.results.always = Verdict.REFUSED;
        bench.finish(server, Bench.start(server, "one"));
        assertFalse(bench.files.all.isEmpty());
        bench.pass(Duration.ofHours(25));
        server.userFiles.tidy();
        assertTrue(bench.files.all.isEmpty());
    }

    @Test
    void deleteAll () {
        String first = Bench.start(server, "two");
        bench.finish(server, first);
        String second = Bench.start(server, "one");
        assertFalse(server.userFiles.deleteAll(Bench.USER), "one still runs");
        assertNotNull(bench.job(first).getDeleted());
        assertNull(bench.job(second).getDeleted());
        bench.finish(server, second);
        assertTrue(server.userFiles.deleteAll(Bench.USER));
        assertTrue(bench.files.all.isEmpty());
        assertTrue(bench.photos.all.isEmpty());
        assertNotNull(bench.job(first).getDeleted());
        assertNotNull(bench.job(second).getDeleted());
        assertFalse(bench.raw(first).toJson().contains("SECRET"));
    }

    // ---- What must stay with us

    @Test
    void nothingSecretInAnswersOrLogs () throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger("com.av.pixel");
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        StringBuilder all = new StringBuilder();
        try {
            for (int way = 0; way < 6; way++) {
                bench.reset();
                switch (way) {
                    case 1 -> bench.engine.looks.put(Bench.MOVE, new Look(State.REFUSED, null, "content_policy_violation", true));
                    case 2 -> bench.engine.refuses.add(new NotSent(Why.NEVER, "http-422"));
                    case 3 -> bench.engine.downloadFails = new IllegalStateException("https://files.test/secret?token=1");
                    case 4 -> bench.engine.losesAnswers = 5;
                    case 5 -> bench.results.always = Verdict.UNKNOWN;
                    default -> {
                    }
                }
                Server heard = bench.heardServer();
                String id = Bench.start(heard, "two-backup");
                while (bench.job(id).getStage() != Stage.ENDED) {
                    all.append(new ObjectMapper().writeValueAsString(heard.views.of(bench.job(id))));
                    if (!heard.worker.turn()) {
                        bench.pass(5);
                    }
                }
                all.append(new ObjectMapper().writeValueAsString(heard.views.of(bench.job(id))));
                bench.job(id).getAttempts().forEach(attempt -> assertFalse(all.toString().contains(attempt.getSecret())));
            }
        } finally {
            logger.detachAppender(logs);
        }
        assertFalse(logs.list.isEmpty());
        for (ILoggingEvent event : logs.list) {
            all.append(event.getFormattedMessage());
            assertNull(event.getThrowableProxy(), "its text can repeat links");
        }
        for (String secret : List.of("SECRET", "secret", "painter", "mover", "Micros", "token", "s/r1", "file:")) {
            assertFalse(all.toString().contains(secret), secret);
        }
        assertFalse(Bench.request("one").toString().contains("SECRET"));
    }

    @Test
    void theControllerAddsTheCredits () {
        MeView me = mock(MeView.class);
        when(me.of(Bench.USER)).then(call -> new Me(bench.wallet.balance(Bench.USER).credits(), 0, 0, "unpaid", 1, null, true, "store-id", null, null));
        JobController controller = new JobController(service, me, server.notices.activities);
        UserDTO user = new UserDTO();
        user.setCode(Bench.USER);
        StartJobRequest request = Bench.request("one");
        var answer = controller.start(user, request);
        assertEquals(201, answer.getStatusCode().value());
        assertEquals(800, ((Me) answer.getBody().getData().get("me")).credits());
        assertEquals(request.getId(), answer.getBody().getData().get("id"));
        assertEquals(200, controller.start(user, request).getStatusCode().value());
        assertEquals(800, ((Me) controller.read(user, request.getId()).getBody().getData().get("me")).credits());
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertNotNull(service.current(Bench.USER));
        assertNull(controller.seen(user, request.getId()).getBody().getData().job());
        assertEquals(800, controller.delete(user, request.getId()).getBody().getData().credits());
    }

    @Test
    void theThreadsGoOnAfterAnyErrorAndStopWhenAsked () throws Exception {
        String id = Bench.start(server, "one");
        CountDownLatch worked = new CountDownLatch(3);
        JobSteps steps = mock(JobSteps.class);
        doAnswer(call -> {
            worked.countDown();
            bench.pass(JobStore.LEASE);
            throw new Bench.Crash();
        }).when(steps).turn(any());
        JobWorker worker = new JobWorker(server.store, steps, bench.results, 1);
        worker.start();
        worker.start();
        try {
            assertTrue(worked.await(20, TimeUnit.SECONDS), "the thread died");
            assertEquals(7, Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().startsWith("job-worker")).count());
        } finally {
            worker.stop();
        }
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(thread -> thread.getName().startsWith("job-worker")));
        assertTrue(bench.job(id).getTurn() >= 3);
    }

    @Test
    void nothingNewWhileMakingIsOff () {
        StartJobRequest running = Bench.request("one");
        service.start(Bench.USER, running);
        bench.state.setOffMaking(true);
        refused(409, "busy", () -> service.start(Bench.USER, Bench.request("two")));
        assertFalse(service.start(Bench.USER, running).isNew(), "the answer about it can still be fetched");
        assertEquals("done", bench.finish(server, JobStore.key(Bench.USER, running.getId())).getOutcome().name().toLowerCase());
        refused(503, "later", () -> service.start(Bench.USER, Bench.request("two")));
        assertEquals(1, bench.mongo.getCollection("gen_jobs").countDocuments());
        bench.state.setOffMaking(false);
        assertTrue(service.start(Bench.USER, Bench.request("two")).isNew());
    }

    @Test
    void whatOurTeamSeesOfAnItem () {
        StartJobRequest request = Bench.request("one");
        service.start(Bench.USER, request);
        JobService.About about = service.about(Bench.USER, request.getId());
        assertEquals("Title of one one null null 200", about.title() + " " + about.effect() + " " + about.outcome() + " " + about.reason() + " " + about.credits());
        bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertEquals(Job.Outcome.DONE, service.about(Bench.USER, request.getId()).outcome());
        assertNull(service.about("P2", request.getId()));
        service.delete(Bench.USER, request.getId());
        assertNull(service.about(Bench.USER, request.getId()), "deleted by its owner");
    }
}
