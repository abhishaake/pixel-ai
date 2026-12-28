package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.JobService.Started;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.IdeaCheck.Answer;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Own ideas. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobIdeasMongoTest {

    private Bench bench;
    private Server server;
    private JobService service;
    private AiModel model;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        server = bench.server();
        service = server.service;
        model = bench.dreamer();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private static StartJobRequest withPhoto (String photo) {
        return Bench.idea("She waves at the sea").setPhotos(Map.of("photo", photo)).setShape(null);
    }

    /** Refused before anything was written or taken. */
    private Refusal refusedAtOnce (int status, String code, StartJobRequest request) {
        Refusal refusal = assertThrows(Refusal.class, () -> service.start(Bench.USER, request));
        assertEquals(code, refusal.getData().get("code"));
        assertEquals(status, refusal.getStatus().value());
        assertEquals(0, bench.mongo.getCollection("gen_jobs").countDocuments());
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
        return refusal;
    }

    private Job start (StartJobRequest request) {
        service.start(Bench.USER, request);
        return bench.job(JobStore.key(Bench.USER, request.getId()));
    }

    @Test
    void theAnswerToTheApp () {
        StartJobRequest request = Bench.idea("A fox in the snow");
        Started started = service.start(Bench.USER, request);
        assertTrue(started.isNew());
        assertEquals(List.of("id", "state", "model", "title", "kind", "credits", "free", "step", "elapsed", "usual", "created", "seen", "photos"),
                List.copyOf(started.job().keySet()), "the model instead of the effect");
        assertEquals(List.of("dreamer", "Your idea", "video", 140), List.of(started.job().get("model"), started.job().get("title"),
                started.job().get("kind"), started.job().get("credits")));

        Job job = bench.finish(server, JobStore.key(Bench.USER, request.getId()));
        assertEquals(Outcome.DONE, job.getOutcome());
        bench.isSettled(job);
        assertEquals("done", service.read(Bench.USER, request.getId()).get("state"));
        assertFalse(started.job().toString().contains("secret-supplier"));
    }

    @Test
    void theCompanyGetsExactlyTheWordsAndTheShape () {
        Job job = start(Bench.idea("  A fox\nin the {{snow}} "));
        bench.finish(server, job.getId());
        Bench.FakeEngine.Request sent = bench.engine.requests.values().iterator().next();
        assertEquals(Bench.DREAM, sent.work().endpoint(), "from words alone");
        assertEquals(Map.of("prompt", "A fox in the snow", "aspect_ratio", "9:16", "duration", "5"), sent.work().input());
        assertEquals(480, job.getLimitSeconds());
        assertEquals(List.of("A fox in the snow"), bench.ideas.read);
        assertTrue(bench.safety.read.isEmpty(), "the stricter check is enough");
    }

    @Test
    void withPhotosTheShapeIsThatOfThePhoto () {
        bench.photos.add("p2", Verdict.FINE);
        Job job = start(Bench.idea("They dance").setPhotos(Map.of("photo2", "p2", "photo", "p1")).setShape("nothing we know"));
        bench.finish(server, job.getId());
        Bench.FakeEngine.Request sent = bench.engine.requests.values().iterator().next();
        assertEquals(Bench.MOVE, sent.work().endpoint());
        assertEquals(Map.of("prompt", "They dance", "duration", "5", "image_urls", List.of("image/jpeg user/ph/p1.jpg", "image/jpeg user/ph/p2.jpg")),
                sent.work().input());

        model.setShapeWithPhoto(true);
        bench.pass(1);
        assertThrows(Refusal.class, () -> service.start(Bench.USER, withPhoto("p1")), "this model needs a shape with a photo too");
        assertEquals(Map.of("aspect_ratio", "16:9"), start(withPhoto("p1").setShape("wide")).getNormal().getFirst().getSettings());
    }

    @Test
    void whatDoesNotFitTheModel () {
        refusedAtOnce(400, "form", Bench.idea("A fox").setEffect("one"));
        refusedAtOnce(400, "form", Bench.request("one").setEffect(null));
        refusedAtOnce(400, "form", Bench.idea("A fox").setCredits(null));
        refusedAtOnce(400, "form", Bench.idea("A fox").setShape(null));
        refusedAtOnce(400, "form", Bench.idea("A fox").setShape("round"));
        refusedAtOnce(400, "form", Bench.idea(" "));
        refusedAtOnce(400, "form", Bench.idea("a".repeat(301)));
        refusedAtOnce(400, "form", Bench.idea("A fox").setWords(Map.of("name", "A fox")));
        refusedAtOnce(400, "form", Bench.idea("A fox").setWords(Map.of("idea", "A fox", "more", "x")));
        refusedAtOnce(400, "form", Bench.idea("A fox").setOptions(Map.of("size", "small")));
        refusedAtOnce(400, "form", Bench.idea("A fox").setSwitches(Map.of("music", true)));
        for (Map<String, String> photos : List.of(Map.of("photo2", "p1"), Map.of("photo", "p1", "photo3", "p1"), Map.of("picture", "p1"), Map.of("photo", " "),
                Map.of("photo", "p1", "photo2", "p1", "photo3", "p1", "photo4", "p1"))) {
            refusedAtOnce(400, "form", Bench.idea("A fox").setPhotos(photos));
        }
        model.setTextEndpoint(null);
        refusedAtOnce(400, "form", Bench.idea("A fox"));
        model.setTextEndpoint(Bench.DREAM).setEndpoint(null);
        refusedAtOnce(400, "form", withPhoto("p1"));
        assertTrue(bench.ideas.read.isEmpty(), "nothing was paid for a check");
    }

    @Test
    void whatIsNotOffered () {
        refusedAtOnce(409, "off", Bench.idea("A fox").setModel("mover"));
        refusedAtOnce(409, "off", Bench.idea("A fox").setModel("nothing"));
        refusedAtOnce(409, "off", Bench.idea("A fox").setTier("hidden").setCredits(400));
        refusedAtOnce(409, "off", Bench.idea("A fox").setTier(null));
        assertEquals(140, refusedAtOnce(409, "price", Bench.idea("A fox").setCredits(100)).getData().get("credits"));
        bench.engine.isOn = false;
        refusedAtOnce(503, "later", Bench.idea("A fox"));
        bench.engine.isOn = true;
        bench.limit.full = SpendLimit.Full.USER;
        refusedAtOnce(429, "tries", Bench.idea("A fox"));
        bench.limit.full = null;
        bench.state.getOffModels().add("dreamer");
        refusedAtOnce(409, "off", Bench.idea("A fox"));
        assertTrue(bench.ideas.read.isEmpty(), "nothing was paid for a check");
    }

    @Test
    void theWordsAreCheckedFirst () {
        bench.ideas.answer = Answer.LANGUAGE;
        Map<String, Object> said = refusedAtOnce(422, "words", Bench.idea("Un renard")).getData();
        assertEquals(List.of("idea", "language"), List.of(said.get("key"), said.get("reason")));
        bench.ideas.answer = Answer.UNSAFE;
        // Before the photo and before the credits
        bench.wallet.free.put(Bench.USER, 0);
        assertEquals("unsafe", assertThrows(Refusal.class, () -> service.start(Bench.USER, withPhoto("gone"))).getData().get("reason"));
        bench.wallet.free.clear();
        bench.ideas.answer = Answer.UNKNOWN;
        refusedAtOnce(503, "later", Bench.idea("A fox"));
        bench.ideas.read.clear();
        bench.tries.tooManyIdeas = true;
        refusedAtOnce(429, "tries", Bench.idea("A fox"));
        bench.tries.tooManyIdeas = false;
        model.setMaxWords(4000);
        refusedAtOnce(400, "form", Bench.idea("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67".repeat(700)));
        assertTrue(bench.ideas.read.isEmpty(), "too long to check as a whole");
    }

    @Test
    void onlyAdultsInThePhoto () {
        Face adult = new Face(25, 35, .3);
        bench.photos.add("child", Verdict.FINE, adult, new Face(8, 15, .1));
        bench.photos.add("bad", Verdict.REFUSED, adult);
        bench.photos.add("empty", Verdict.FINE);
        for (String[] wrong : new String[][]{{"child", "adult"}, {"bad", "unsafe"}, {"gone", "unreadable"}}) {
            Map<String, Object> said = refusedAtOnce(422, "photo", withPhoto(wrong[0])).getData();
            assertEquals(List.of("photo", wrong[1]), List.of(said.get("key"), said.get("reason")));
        }
        Refusal second = refusedAtOnce(422, "photo", withPhoto("p1").setPhotos(Map.of("photo", "p1", "photo2", "child")));
        assertEquals("photo2", second.getData().get("key"));
        assertTrue(service.start(Bench.USER, withPhoto("empty")).isNew(), "a photo without a face is fine");
    }

    @Test
    void knownPeopleAreLookedForUnlessAPhotoShowsAFace () {
        bench.finish(server, start(Bench.idea("A fox")).getId());
        bench.finish(server, start(withPhoto("p1")).getId());
        bench.finish(server, Bench.start(server, "one"));
        bench.photos.add("wall", Verdict.FINE);
        bench.finish(server, start(withPhoto("wall")).getId());
        bench.finish(server, start(withPhoto("p1").setPhotos(Map.of("photo", "p1", "photo2", "wall"))).getId());
        assertEquals(List.of("video without known people", "video", "video", "video without known people", "video"), bench.results.kinds);

        bench.results.always = Verdict.REFUSED;
        Job job = bench.finish(server, start(Bench.idea("A fox")).getId());
        assertEquals("REFUSED result", job.getOutcome() + " " + job.getReason());
    }

    @Test
    void thereIsNoSecondWay () {
        Job job = start(Bench.idea("A fox"));
        bench.state.getOffModels().add("dreamer");
        job = bench.finish(server, job.getId());
        assertEquals(Outcome.FAILED, job.getOutcome());
        bench.isSettled(job);
        assertTrue(bench.engine.requests.isEmpty());
    }

    @Test
    void anotherModelTierOrShapeIsAnotherWish () {
        StartJobRequest request = Bench.idea("A fox");
        service.start(Bench.USER, request);
        assertFalse(service.start(Bench.USER, request).isNew());
        for (StartJobRequest other : List.of(Bench.idea("A fox").setShape("wide"), Bench.idea("A fox").setTier("long"), Bench.idea("A fox").setModel("other"),
                Bench.idea("A cat"))) {
            Refusal refusal = assertThrows(Refusal.class, () -> service.start(Bench.USER, other.setId(request.getId())));
            assertEquals("different", refusal.getData().get("code"));
        }
    }

    /** Somebody can have started an effect with the version before this one, and asks for it with this one. */
    @Test
    void theFingerprintOfAnEffectIsTheSameAsBefore () {
        StartJobRequest request = Bench.request("one").setId("00000000-0000-0000-0000-000000000001");
        assertEquals("76b0f57624e7d260", start(request).getRequest());
    }

    @Test
    void howLongItUsuallyTakesIsCountedForEachModel () {
        for (int i = 0; i < 3; i++) {
            bench.finish(server, start(Bench.idea("A fox")).getId());
        }
        Job last = bench.finish(server, start(Bench.idea("A fox")).getId());
        long real = (last.getEnded().getTime() - last.getCreated().getTime()) / 1000;
        assertEquals(real, bench.server().views.of(last).get("usual"));
        assertEquals(50L, bench.server().views.of(bench.finish(server, Bench.start(server, "one"))).get("usual"), "an effect has its own");
    }

    @Test
    void theWordsGoWithTheItem () {
        Job job = bench.finish(server, start(Bench.idea("SECRET-IDEA")).getId());
        assertTrue(bench.raw(job.getId()).toJson().contains("SECRET-IDEA"));
        service.delete(Bench.USER, job.getPhoneId());
        assertFalse(bench.raw(job.getId()).toJson().contains("SECRET-IDEA"));
        assertNull(service.current(Bench.USER));
    }
}
