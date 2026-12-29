package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentJson;
import com.av.pixel.content.ContentOverview;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.DraftContent;
import com.av.pixel.content.LiveContent;
import com.av.pixel.content.MediaService;
import com.av.pixel.content.SampleMaker;
import com.av.pixel.content.SampleMaker.Sample;
import com.av.pixel.controller.v2.EffectTestController;
import com.av.pixel.credits.CreditHistory;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.credits.SpendDay;
import com.av.pixel.credits.SpendLimitMongo;
import com.av.pixel.credits.TriesMongo;
import com.av.pixel.credits.WalletMongo;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.engines.Engines;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.FilesConfig;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.EffectTest.Verdict;
import com.av.pixel.jobs.EffectTests.Price;
import com.av.pixel.jobs.EffectTests.View;
import com.av.pixel.jobs.EffectTests.Wish;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.numbers.Event;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.numbers.Visit;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.photos.PhotoServiceImpl;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.safety.Clips;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.IdeaCheck;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.MusicFfmpeg;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.impl.TransactionServiceImpl;
import com.av.pixel.service.impl.UserCreditServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.Callable;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Trying out an effect from the drafts, with the real money, photos and files. Only the AI company is played. Needs a real MongoDB. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class EffectTestsMongoTest {

    private static final long PAINT = 50_000;

    @TempDir
    private Path folder;
    private Bench bench;
    private ContentDrafts drafts;
    private ContentPublisher publisher;
    private PrivateFiles files;
    private MediaService media;
    private JobStore store;
    private JobWorker worker;
    private EffectTests tests;
    private NoticeBench.Parts notices;
    private FreePictures free;
    /** What the check of photos and words says */
    private SafetyCheck.Verdict photoVerdict = SafetyCheck.Verdict.FINE;
    private SafetyCheck.Verdict wordsVerdict = SafetyCheck.Verdict.FINE;
    private byte[] painted;

    @BeforeEach
    void setUp () throws IOException {
        bench = new Bench();
        // Photos look at the real clock
        bench.clock.now = Instant.now();
        painted = resource("small.webp");
        bench.engine = bench.new FakeEngine() {
            @Override
            public synchronized byte[] download (String file, int atMostBytes) {
                return painted;
            }
        };
        AdminLog log = new AdminLog(bench.mongo);
        drafts = new ContentDrafts(bench.mongo, log);
        drafts.save((ObjectNode) ContentJson.read(new String(resource("small.json"))));
        tests = tests("1", 4);
    }

    /** The whole server again, with other settings. */
    private EffectTests tests (String dollars, int workers) {
        MongoRepositoryFactory repositories = new MongoRepositoryFactory(bench.mongo);
        UserCreditHelper first = mock(UserCreditHelper.class);
        when(first.getDefaultUserCredit()).thenReturn(5);
        UserCreditServiceImpl credits = new UserCreditServiceImpl(repositories.getRepository(UserCreditRepository.class), bench.mongo, first,
                new TransactionServiceImpl(repositories.getRepository(TransactionRepository.class)), mock(SesEmailService.class));
        WalletMongo wallet = new WalletMongo(bench.mongo, credits, new CreditHistory(bench.mongo));
        AdminLog log = new AdminLog(bench.mongo);
        ContentConfig config = new ContentConfig(null, "folder", "test", folder.toString(), "", "");
        publisher = new ContentPublisher(config, drafts, bench.mongo, log, bench.phones);
        files = spy(new FilesConfig().privateFiles(null, "folder", folder.resolve("private").toString(), "http://localhost:8080", "", "", "", "", "", "", ""));
        media = new MediaService(config, bench.mongo, log, files);
        Ffmpeg ffmpeg = new Ffmpeg();
        ImageReader images = new ImageReader(ffmpeg);
        SafetyCheck safety = mock(SafetyCheck.class);
        when(safety.photo(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> new SafetyCheck.PhotoFindings(photoVerdict, List.of(new SafetyCheck.Face(25, 35, .3))));
        when(safety.people(org.mockito.ArgumentMatchers.any())).thenReturn(SafetyCheck.Verdict.FINE);
        when(safety.words(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> wordsVerdict);
        Codes codes = new Codes(bench.mongo);
        ClipCheck clips = new ClipCheck(ffmpeg, safety, 20);
        PhotoServiceImpl photos = new PhotoServiceImpl(bench.mongo, files, images, clips, safety, wallet, codes, 20_000);
        Consent consent = Bench.consent(bench.mongo, photos, publisher);
        store = new JobStore(bench.mongo, bench.clock);
        SpendLimitMongo limit = new SpendLimitMongo(bench.mongo, new BigDecimal("20"));
        TriesMongo tries = new TriesMongo(bench.mongo);
        Engines engines = new Engines(List.of(bench.engine));
        free = new FreePictures(bench.mongo, codes, bench.phones, publisher, new Features(bench.mongo), 30);
        notices = new NoticeBench.Parts(bench.mongo, store, bench.push, bench.clock);
        worker = new JobWorker(store, new JobSteps(store, wallet, limit, tries, files, photos, clips, bench.results, new MusicFfmpeg(ffmpeg), engines, publisher, consent, codes, "", 5, free,
                notices.notices), bench.results, 0);
        JobService jobs = new JobService(store, worker, new JobViews(store, files, photos, notices.notices), new UserFiles(store, files, photos, codes), new LiveContent(publisher),
                wallet, limit, tries, photos, safety, mock(IdeaCheck.class), bench.results, engines, consent, new StoppedUsers(bench.mongo, null, codes, log), codes, 20, free);
        AdminPage page = new AdminPage(new MockEnvironment().withProperty("admin.tests-per-day-usd", dollars));
        return new EffectTests(bench.mongo, page, log, drafts, new DraftContent(drafts), new ContentOverview(config, drafts, publisher), publisher,
                new SampleMaker(config, ffmpeg, images, media, bench.mongo), jobs, store, worker, photos, files, images, clips, bench.results, engines, limit, credits,
                consent, 1, workers);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private static byte[] resource (String name) throws IOException {
        try (InputStream in = EffectTestsMongoTest.class.getResourceAsStream("/content/" + name)) {
            return in.readAllBytes();
        }
    }

    private static byte[] jpeg (int width, int height) throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", jpeg);
        return jpeg.toByteArray();
    }

    private String photo () throws IOException {
        return tests.addPhoto("Me", jpeg(900, 600)).getId();
    }

    private Wish wish (String photo) {
        Price price = tests.price("one", "normal", Map.of());
        return new Wish(UUID.randomUUID().toString(), "one", "normal", Map.of("photo", photo), Map.of("style", "oil"), null, null, price.recipe(), price.costMicros());
    }

    private static Wish withId (Wish wish) {
        return new Wish(UUID.randomUUID().toString(), wish.effect(), wish.steps(), wish.photos(), wish.options(), wish.words(), wish.switches(), wish.recipe(), wish.costMicros());
    }

    private View finish (String id) {
        Job job = store.find(JobStore.key(EffectTests.USER, id));
        for (int i = 0; i < 500 && job.getStage() != Stage.ENDED; i++) {
            if (!worker.turn()) {
                bench.pass(5);
            }
            job = store.find(job.getId());
        }
        return tests.read(id);
    }

    private void change (String effect, String field, Object value) {
        ObjectNode one = (ObjectNode) ContentJson.read(ContentJson.write(drafts.read().effects().get(effect)));
        one.set(field, ContentJson.read(ContentJson.write(value)));
        ObjectNode parts = new ObjectMapper().createObjectNode();
        parts.putArray("effects").add(one);
        drafts.save(parts);
    }

    /** Another prompt of the only normal step, and what else belongs to the recipe */
    private void recipe (String prompt, String more) {
        change("one", "recipe", ContentJson.read("{\"timeLimitSeconds\":120,\"steps\":[{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"" + prompt
                + "\",\"images\":[\"photo\"]}],\"texts\":{\"style\":{\"oil\":\"in oil\",\"ink\":\"in ink\"}}" + more + "}"));
    }

    private static Refusal refused (int status, String code, Executable call) {
        Refusal refusal = assertThrows(Refusal.class, call);
        assertEquals(status + " " + code, refusal.getStatus().value() + " " + refusal.getData().get("code"), refusal.getMessage());
        return refusal;
    }

    private static void error (int status, Executable call) {
        assertEquals(status, assertThrows(Error.class, call).getHttpStatus().value());
    }

    private long spent () {
        List<TestDay> days = bench.mongo.findAll(TestDay.class);
        return days.isEmpty() ? 0 : days.getFirst().getSpent();
    }

    private long count (Class<?> type) {
        return bench.mongo.count(new Query(), type);
    }

    @Test
    void fromThePriceToTheApproval () throws Exception {
        String photo = photo();
        Price price = tests.price("one", "normal", Map.of("style", "oil"));
        assertEquals(new Price(price.recipe(), PAINT, 1_000_000, 1_000_000, true, null), price);

        Wish wish = wish(photo);
        View started = tests.start(wish);
        assertEquals("running null null", started.state() + " " + started.reason() + " " + started.verdict());
        assertEquals(started, tests.start(wish), "a double click");
        refused(409, "busy", () -> tests.start(withId(wish)));
        refused(409, "there", () -> tests.start(new Wish(wish.id(), "two", "normal", wish.photos(), null, null, null, wish.recipe(), wish.costMicros())));
        refused(409, "changed", () -> tests.approve(wish.id()));
        error(404, () -> tests.file(wish.id(), "result"));

        View done = finish(wish.id());
        assertEquals("done image 720 1280 null true", done.state() + " " + done.kind() + " " + done.width() + " " + done.height() + " " + done.seconds() + " " + done.isCurrent());
        assertArrayEquals(painted, tests.file(wish.id(), "result").body());
        assertEquals("image/webp", tests.file(wish.id(), "result").type());
        assertEquals("poster", new String(tests.file(wish.id(), "poster").body()));
        assertEquals(List.of(done), tests.list("one"));
        assertEquals(List.of(), tests.list("two"));
        assertEquals("SECRET-PROMPT paint in oil", bench.engine.requests.values().iterator().next().work().input().get("prompt"));

        assertEquals(PAINT, spent());
        assertEquals(950_000, tests.price("one", "normal", null).leftMicros());
        assertEquals(PAINT, bench.mongo.findAll(SpendDay.class).getFirst().getSpent(), "it counts for the daily limit too");
        User user = bench.mongo.findOne(Query.query(Criteria.where("code").is(EffectTests.USER)), User.class);
        assertTrue(user.getEmail() == null && user.getAppleSubject() == null && user.getGoogleSubject() == null, "nobody can sign in as it");
        assertTrue(store.lastDone(new Job().setEffect("one"), 5).isEmpty(), "tests say nothing about the usual time of real items");

        tests.approve(wish.id());
        assertEquals(done.recipe(), drafts.read().effects().get("one").getTestedRecipe());
        assertEquals(Verdict.approved, tests.read(wish.id()).verdict());
        assertEquals(List.of("add test photo", "test effect", "approve effect"), bench.mongo.findAll(AdminLogEntry.class).stream()
                .map(AdminLogEntry::getAction).filter(action -> !action.equals("save drafts")).toList());

        tests.reject(wish.id());
        assertEquals(Verdict.rejected, tests.read(wish.id()).verdict());
        assertNull(drafts.read().effects().get("one").getTestedRecipe(), "not good after all, so it cannot go live");
        refused(409, "busy", () -> {
            tests.start(withId(wish));
            tests.start(withId(wish));
        });
    }

    @Test
    void noMoneyNoTest () throws Exception {
        Wish wish = wish(photo());
        tests = tests("0", 4);
        Price price = tests.price("one", "normal", null);
        assertEquals("false 0 0 50000", price.allowed() + " " + price.leftMicros() + " " + price.limitMicros() + " " + price.costMicros());
        assertEquals("No money is set for tests. The setting is admin.tests-per-day-usd.", price.why());
        refused(429, "limit", () -> tests.start(wish));
        assertEquals(0, count(EffectTest.class) + count(Job.class) + count(TestDay.class));

        tests = tests("0.12", 4);
        for (int i = 0; i < 2; i++) {
            Wish one = withId(wish);
            tests.start(one);
            finish(one.id());
        }
        assertEquals("There is not enough money left for tests today.", tests.price("one", "normal", null).why());
        refused(429, "limit", () -> tests.start(withId(wish)));
        assertEquals(2 * PAINT, spent());
        bench.pass(24 * 3600);
        assertTrue(tests.price("one", "normal", null).allowed(), "tomorrow is another day");
    }

    /** Otherwise a wrong cost would make tests free, or even give money back. */
    @Test
    void aStepWithoutAProperCostIsNeverStarted () throws Exception {
        Wish wish = wish(photo());
        for (long cost : new long[]{0, -900_000}) {
            ObjectNode painter = (ObjectNode) ContentJson.read(ContentJson.write(drafts.read().models().get("painter")));
            ((ObjectNode) painter.at("/tiers/0")).put("costMicros", cost);
            ObjectNode parts = new ObjectMapper().createObjectNode();
            parts.putArray("models").add(painter);
            drafts.save(parts);
            Price price = tests.price("one", "normal", null);
            assertFalse(price.allowed());
            assertEquals("The model Painter has no cost for this level. Write it on the page Prices first.", price.why());
            error(422, () -> tests.start(new Wish(UUID.randomUUID().toString(), "one", "normal", wish.photos(), wish.options(), null, null, price.recipe(), cost)));
        }
        assertEquals(0, count(Job.class) + count(TestDay.class));
    }

    @Test
    void aStepThatWasPaidTwiceCountsTwice () throws Exception {
        tests = tests("0.15", 4);
        Wish wish = wish(photo());
        bench.engine.losesAnswers = 1;
        tests.start(wish);
        assertEquals("done", finish(wish.id()).state());
        assertEquals(2, bench.engine.requests.size());
        assertEquals(50_000, tests.price("one", "normal", null).leftMicros());
        assertEquals(50_000, tests.price("one", "normal", null).leftMicros(), "only once");
        assertEquals(2 * PAINT, spent());
        assertEquals(1, bench.mongo.findAll(TestDay.class).getFirst().getTests());
    }

    @Test
    void tenClicksAtOnceMakeOneJob () throws Exception {
        Wish wish = wish(photo());
        List<Callable<View>> same = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            same.add(() -> tests.start(wish));
        }
        for (View view : MoneyBench.atOnce(same)) {
            assertEquals(wish.id() + " running", view.id() + " " + view.state());
        }
        assertEquals(1, count(Job.class));
        assertEquals(PAINT, spent());
        assertEquals("done", finish(wish.id()).state());

        List<Callable<String>> others = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            others.add(() -> {
                try {
                    return tests.start(withId(wish)).state();
                } catch (Refusal e) {
                    return (String) e.getData().get("code");
                }
            });
        }
        List<String> answers = MoneyBench.atOnce(others);
        assertEquals(1, answers.stream().filter("running"::equals).count(), answers.toString());
        assertEquals(9, answers.stream().filter("busy"::equals).count(), answers.toString());
        assertEquals(2, count(Job.class));
        assertEquals(2 * PAINT, spent(), "what never began costs nothing");
        assertEquals(2, bench.mongo.findAll(TestDay.class).getFirst().getTests());
        assertEquals(2, count(EffectTest.class));
        assertEquals(1, bench.mongo.count(Query.query(Criteria.where("code").is(EffectTests.USER)), User.class));
    }

    @Test
    void anotherPromptNeedsAnotherTest () throws Exception {
        Wish wish = wish(photo());
        tests.start(wish);
        assertEquals("done", finish(wish.id()).state());
        recipe("another {{style}}", "");
        assertFalse(tests.read(wish.id()).isCurrent());
        refused(409, "changed", () -> tests.approve(wish.id()));
        Refusal old = refused(409, "changed", () -> tests.start(withId(wish)));
        assertEquals(tests.price("one", "normal", null).recipe(), old.getData().get("recipe"));
        refused(409, "changed", () -> tests.start(new Wish(UUID.randomUUID().toString(), "one", "normal", wish.photos(), wish.options(), null, null,
                tests.price("one", "normal", null).recipe(), 40_000L)));
        assertNull(drafts.read().effects().get("one").getTestedRecipe());
        assertNull(tests.read(wish.id()).verdict());
        assertEquals(PAINT, spent());
    }

    @Test
    void theBackupAndTheFreePictureAreTriedByThemselves () throws Exception {
        String photo = photo();
        assertEquals("This effect has no backup steps.", tests.price("one", "backup", null).why());
        recipe("first {{style}}", ",\"backup\":[{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"second\",\"images\":[\"photo\"]}],"
                + "\"free\":[{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"third\",\"images\":[\"photo\"]}]");
        change("one", "free", true);
        for (String steps : List.of("normal", "backup", "free")) {
            Price price = tests.price("one", steps, null);
            Wish wish = new Wish(UUID.randomUUID().toString(), "one", steps, Map.of("photo", photo), Map.of("style", "ink"), Map.of(), Map.of(), price.recipe(), price.costMicros());
            tests.start(wish);
            // A normal test that fails does not go on with the backup, or somebody would approve the wrong thing
            bench.engine.looks.put("secret-supplier/painter", "normal".equals(steps) ? new Look(State.BROKEN, null, "internal_server_error", true) : new Look(State.FINISHED, "file:x", null, true));
            View end = finish(wish.id());
            assertEquals("normal".equals(steps) ? "failed internal_server_error" : "done null", end.state() + " " + end.reason());
            refused(409, "changed", () -> tests.approve(wish.id()));
        }
        assertEquals(List.of("first in ink", "second", "third"), bench.engine.requests.values().stream().map(request -> request.work().input().get("prompt")).toList());
        assertTrue(bench.phones.asked.isEmpty() && bench.mongo.findAll(Job.class).stream().noneMatch(Job::isFree), "Apple is not asked for a test");
        assertEquals(3 * PAINT, spent(), "a failure is not given back");
    }

    @Test
    void whatIsRefusedCostsNothingAndCanBeTriedAgain () throws Exception {
        change("one", "form", ContentJson.read("[{\"type\":\"photo\",\"key\":\"photo\",\"label\":\"P\",\"subject\":\"person\",\"frame\":\"face\"},"
                + "{\"type\":\"words\",\"key\":\"name\",\"label\":\"N\",\"max\":20}]"));
        change("one", "recipe", ContentJson.read("{\"timeLimitSeconds\":120,\"steps\":[{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"for {{name}}\",\"images\":[\"photo\"]}]}"));
        Price price = tests.price("one", "normal", null);
        assertNull(price.why());
        Wish wish = new Wish(UUID.randomUUID().toString(), "one", "normal", Map.of("photo", photo()), null, Map.of("name", "Ann"), null, price.recipe(), price.costMicros());
        refused(400, "form", () -> tests.start(new Wish(wish.id(), "one", "normal", Map.of(), null, wish.words(), null, wish.recipe(), wish.costMicros())));
        refused(400, "form", () -> tests.start(new Wish("1", "one", "normal", wish.photos(), null, wish.words(), null, wish.recipe(), wish.costMicros())));

        wordsVerdict = SafetyCheck.Verdict.REFUSED;
        assertEquals("name", refused(422, "words", () -> tests.start(wish)).getData().get("key"));
        wordsVerdict = SafetyCheck.Verdict.FINE;
        photoVerdict = SafetyCheck.Verdict.REFUSED;
        assertEquals("photo", refused(422, "photo", () -> tests.start(wish)).getData().get("key"));
        photoVerdict = SafetyCheck.Verdict.FINE;
        assertEquals("photo", refused(422, "photo", () -> tests.start(new Wish(wish.id(), "one", "normal", Map.of("photo", "gone"), null, wish.words(), null,
                wish.recipe(), wish.costMicros()))).getData().get("key"));
        assertEquals(0, count(EffectTest.class) + count(Job.class) + spent());
        assertEquals("running", tests.start(wish).state(), "the same id again");
        assertEquals("done", finish(wish.id()).state());
        assertFalse(tests.read(wish.id()).toString().contains("Ann"));
    }

    @Test
    void switchedOffAndStillTested () throws Exception {
        Wish wish = wish(photo());
        bench.mongo.save(new ContentState().setId("test").setOffEffects(List.of("one")).setOffMaking(true));
        tests.start(wish);
        assertEquals("done", finish(wish.id()).state(), "somebody repairs it, and must see the result first");

        bench.mongo.save(new ContentState().setId("test").setOffModels(List.of("painter")));
        assertEquals("The model Painter is switched off. Switch it on first.", tests.price("one", "normal", null).why());
        refused(503, "later", () -> tests.start(withId(wish)));
        assertEquals(1, bench.engine.requests.size());
    }

    @Test
    void aServerThatCannotMakeAnythingSaysSo () throws Exception {
        Wish wish = wish(photo());
        bench.engine.isOn = false;
        assertEquals("This server has no key for the AI company.", tests.price("one", "normal", null).why());
        refused(503, "later", () -> tests.start(wish));
        bench.engine.isOn = true;
        bench.results.canCheckVideos = false;
        assertTrue(tests.price("four", "normal", null).why().contains("ffmpeg"));
        assertTrue(tests.price("one", "normal", null).allowed());
        tests = tests("1", 0);
        assertTrue(tests.price("one", "normal", null).why().contains("jobs.workers"));
        refused(503, "later", () -> tests.start(wish));
        assertEquals(0, spent());
    }

    @Test
    void theSmallVideoCostsLess () {
        assertEquals(145_000, tests.price("four", "normal", Map.of("size", "small")).costMicros());
        assertEquals(230_000, tests.price("four", "normal", Map.of("size", "standard")).costMicros());
        assertEquals(230_000, tests.price("four", "normal", null).costMicros());
    }

    @Test
    void aHalfWrittenEffectIsExplainedAndNotACrash () {
        error(404, () -> tests.price("gone", "normal", null));
        error(400, () -> tests.price("one", "other", null));
        error(400, () -> tests.price(null, "normal", null));
        recipe("paint {{colour}}", "");
        Price price = tests.price("one", "normal", null);
        assertTrue(price.why().startsWith("Fix this first: step 1: ") && price.why().contains("{{colour}}"), price.why());
        assertFalse(price.allowed());
        assertNull(price.costMicros());

        String step = "{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"x\",\"images\":[\"photo\"]}";
        for (String half : List.of("null", "{}", "{\"steps\":[]}", "{\"steps\":[" + step + "]}", "{\"steps\":[{}],\"timeLimitSeconds\":60}",
                "{\"timeLimitSeconds\":60,\"steps\":[{\"model\":\"gone\",\"tier\":\"x\",\"images\":[\"photo\"]}]}",
                "{\"timeLimitSeconds\":60,\"steps\":[" + step.replace("photo", "nobody") + "]}",
                "{\"timeLimitSeconds\":60,\"variants\":[{\"key\":\"style\",\"option\":\"oil\",\"step\":1,\"tier\":\"gone\"}],\"steps\":[" + step + "]}")) {
            change("one", "recipe", ContentJson.read(half));
            Price incomplete = tests.price("one", "normal", Map.of("style", "oil"));
            assertFalse(incomplete.allowed(), half);
            assertFalse(incomplete.why().isBlank(), half);
        }
        // Without a picture, a line or a group it can be tried: the test makes the picture
        recipe("paint {{style}}", "");
        change("one", "line", "");
        change("one", "group", "nowhere");
        assertTrue(tests.price("one", "normal", null).allowed());
        change("one", "credits", 0);
        assertEquals("The effect needs a price first.", tests.price("one", "normal", null).why());
    }

    @Test
    void testPhotos () throws Exception {
        TestPhoto one = tests.addPhoto(" Me ", jpeg(3000, 2000));
        assertEquals("Me 2048 1365", one.getName() + " " + one.getWidth() + " " + one.getHeight());
        bench.pass(1);
        TestPhoto two = tests.addPhoto("Dog", jpeg(480, 480));
        assertEquals(List.of(two.getId(), one.getId()), tests.photos().stream().map(TestPhoto::getId).toList());
        assertEquals("image/jpeg", tests.photoFile(one.getId()).type());
        error(422, () -> tests.addPhoto("Small", jpeg(479, 900)));
        error(422, () -> tests.addPhoto("Broken", "not a picture".getBytes()));
        error(400, () -> tests.addPhoto(" ", jpeg(900, 900)));
        error(400, () -> tests.addPhoto("a".repeat(61), jpeg(900, 900)));

        tests.removePhoto(one.getId());
        error(404, () -> tests.photoFile(one.getId()));
        error(404, () -> tests.removePhoto(one.getId()));
        assertEquals(List.of(two), tests.photos());
        try (var left = Files.list(folder.resolve("private/user/test"))) {
            assertEquals(1, left.count());
        }
    }

    /** The picture of a clip is stored first. When the clip itself fails, nobody would find that picture again. */
    @Test
    void aClipThatIsNotStoredLeavesNoPicture () throws Exception {
        byte[] clip = video(4);
        long before = storedFiles();
        doThrow(new IllegalStateException("storage")).when(files).put(endsWith(".mp4"), any(), any());
        assertThrows(IllegalStateException.class, () -> tests.addPhoto("Dance", clip));
        assertEquals(before, storedFiles());
        assertEquals(List.of(), bench.mongo.findAll(TestPhoto.class));
        doThrow(new IllegalStateException("storage")).when(files).delete(any());
        assertThrows(IllegalStateException.class, () -> tests.addPhoto("Dance", clip));
        doCallRealMethod().when(files).delete(any());
        tests.removePhoto(bench.mongo.findAll(TestPhoto.class).getFirst().getId());
        assertEquals(before, storedFiles(), "an admin can still delete it");
    }

    @Test
    void aClipCanBeAFilmOfAnIphone () throws Exception {
        byte[] ofAnIphone = Clips.make(folder, "mov", "-f", "lavfi", "-i", "testsrc=s=360x640:r=30:d=4", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p");
        assertEquals(4000, tests.addPhoto("Film", ofAnIphone).getMillis(), 100, "a MOV file");
    }

    private long storedFiles () throws Exception {
        Path stored = folder.resolve("private");
        if (!Files.exists(stored)) {
            return 0;
        }
        try (var all = Files.walk(stored)) {
            return all.filter(Files::isRegularFile).count();
        }
    }

    private byte[] video (int seconds) throws Exception {
        return Clips.video(folder, seconds, "0", "-s", "360x640", "-preset", "ultrafast");
    }

    @Test
    void anEffectWithAClipOfTheUser () throws Exception {
        ObjectNode json = (ObjectNode) ContentJson.read(new String(resource("small.json")));
        ((ObjectNode) json.at("/models/1")).put("clipField", "video_url");
        ObjectNode four = (ObjectNode) json.at("/effects/3");
        four.put("adultsOnly", true).withArray("form").add(ContentJson.read("{\"type\":\"clip\",\"key\":\"moves\",\"label\":\"A dance\",\"subject\":\"person\",\"frame\":\"full\",\"max\":5}"));
        for (String key : List.of("photoAgreed", "clipAgreed")) {
            four.withArray("form").add(ContentJson.read("{\"type\":\"switch\",\"key\":\"" + key + "\",\"label\":\"They agreed\",\"optional\":false}"));
        }
        ((ObjectNode) json.at("/effects/3/recipe/steps/0")).put("clip", "moves");
        drafts.save(json);

        error(422, () -> tests.addPhoto("Short", video(2)));
        TestPhoto clip = tests.addPhoto("Dance", video(7));
        assertEquals("clip 360x640", clip.getKind() + " " + clip.getWidth() + "x" + clip.getHeight());
        assertEquals("image/jpeg", tests.photoFile(clip.getId()).type(), "the page shows a picture of it");
        String photo = photo();

        Price price = tests.price("four", "normal", Map.of("size", "standard"));
        assertTrue(price.allowed(), price.why());
        Function<Map<String, String>, Wish> wish = photos -> new Wish(UUID.randomUUID().toString(), "four", "normal", photos, Map.of("size", "standard"), null,
                Map.of("photoAgreed", true, "clipAgreed", true), price.recipe(), price.costMicros());
        refused(400, "form", () -> tests.start(wish.apply(Map.of("photo", clip.getId(), "moves", clip.getId()))));
        assertEquals("clipAgreed", refused(422, "agree", () -> tests.start(new Wish(UUID.randomUUID().toString(), "four", "normal", Map.of("photo", photo, "moves", clip.getId()),
                Map.of("size", "standard"), null, Map.of("photoAgreed", true), price.recipe(), price.costMicros()))).getData().get("key"));
        photoVerdict = SafetyCheck.Verdict.REFUSED;
        assertEquals("unsafe", refused(422, "photo", () -> tests.start(wish.apply(Map.of("photo", photo, "moves", clip.getId())))).getData().get("reason"));
        photoVerdict = SafetyCheck.Verdict.FINE;
        painted = resource("five-seconds.mp4");
        Wish good = wish.apply(Map.of("photo", photo, "moves", clip.getId()));
        tests.start(good);
        View done = finish(good.id());
        assertEquals("done true", done.state() + " " + done.isCurrent());
        assertTrue(bench.engine.requests.values().iterator().next().work().input().containsKey("video_url"));
        assertTrue(store.find(JobStore.key(EffectTests.USER, good.id())).getMade().containsKey("step1clip"), "cut to five seconds");
        tests.approve(good.id());
        assertEquals(List.of("fx/four/before"), tests.useAsSample(good.id(), false, true).media().keySet().stream().filter(name -> name.endsWith("before")).toList(), "from the photo, not from the clip");

        tests.removePhoto(clip.getId());
        try (var left = Files.list(folder.resolve("private/user/test"))) {
            assertEquals(1, left.count(), "only the photo");
        }
    }

    /** With the real ffmpeg: the company sends a silent video, and whoever approves it hears our music. */
    @Test
    void aDanceWithOurMusic () throws Exception {
        ObjectNode json = (ObjectNode) ContentJson.read(new String(resource("small.json")));
        ((ObjectNode) json.at("/models/1")).put("clipField", "video_url");
        ((ObjectNode) json.at("/effects/3")).put("sound", "music");
        ((ObjectNode) json.at("/effects/3/recipe")).put("music", "ref/music/beat");
        ((ObjectNode) json.at("/effects/3/recipe/steps/0")).put("clip", "ref/dance");
        drafts.save(json);
        media.save("ref/dance", resource("fast.mp4"), null, null);
        assertEquals("Fix this first: music: there is no private music ref/music/beat.", tests.price("four", "normal", null).why());
        media.save("ref/music/beat", Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=black:s=64x64:r=5:d=1", "-f", "lavfi", "-i", "sine=frequency=440:duration=1",
                "-pix_fmt", "yuv420p", "-c:a", "aac", "-movflags", "+faststart"), null, null);
        painted = resource("five-seconds.mp4");
        Ffmpeg ffmpeg = new Ffmpeg();
        Path file = folder.resolve("look.mp4");
        assertFalse(ffmpeg.hasSound(Files.write(file, painted), "mp4", folder.resolve("probe")));

        Price price = tests.price("four", "normal", Map.of("size", "standard"));
        assertTrue(price.allowed(), price.why());
        Wish wish = new Wish(UUID.randomUUID().toString(), "four", "normal", Map.of("photo", photo()), Map.of("size", "standard"), null, null, price.recipe(), price.costMicros());
        tests.start(wish);
        assertEquals("done", finish(wish.id()).state());
        Job job = store.find(JobStore.key(EffectTests.USER, wish.id()));
        byte[] result = Files.readAllBytes(folder.resolve("private").resolve(job.getResultKey()));
        assertTrue(ffmpeg.hasSound(Files.write(file, result), "mp4", folder.resolve("probe")));
        assertArrayEquals(painted, Files.readAllBytes(folder.resolve("private").resolve(job.getMade().get("step1"))));
    }

    @Test
    void theResultBecomesTheSample () throws Exception {
        assumeTrue(new Ffmpeg().isThere(), "ffmpeg is not on this computer");
        String photo = photo();
        Wish wish = wish(photo);
        tests.start(wish);
        error(409, () -> tests.useAsSample(wish.id(), false, false));
        finish(wish.id());
        media.save("fx/one/loop", resource("fast.mp4"), null, null);
        Sample sample = tests.useAsSample(wish.id(), false, true);
        assertEquals("image null false", sample.kind() + " " + sample.seconds() + " " + sample.sound());
        assertEquals(List.of("fx/one/before", "fx/one/full", "fx/one/large", "fx/one/loop", "fx/one/poster"), sample.media().keySet().stream().sorted().toList());
        assertNull(sample.media().get("fx/one/loop"));
        assertEquals(List.of("fx/one/before", "fx/one/large", "fx/one/poster"), drafts.read().media().keySet().stream().sorted().toList());
        tests.removePhoto(photo);
        error(404, () -> tests.useAsSample(wish.id(), false, true));
        assertEquals(List.of("fx/one/full", "fx/one/large", "fx/one/loop", "fx/one/poster"), tests.useAsSample(wish.id(), true, false).media().keySet().stream().sorted().toList());
    }

    @Test
    void aServerThatStoppedHalfWay () {
        EffectTest lost = new EffectTest().setId(UUID.randomUUID().toString()).setEffect("one").setSteps("normal").setRecipe("x").setCostMicros(PAINT)
                .setJob("admin-test:none").setAt(store.now());
        bench.mongo.insert(lost);
        assertEquals("running null", tests.read(lost.getId()).state() + " " + tests.read(lost.getId()).reason());
        bench.pass(121);
        assertEquals("failed not-started", tests.read(lost.getId()).state() + " " + tests.read(lost.getId()).reason());
        error(404, () -> tests.read("gone"));
        error(404, () -> tests.approve("gone"));
    }

    /** The names and values that the page gets. */
    @Test
    void theAnswersToThePage () throws Exception {
        MockMvc server = MockMvcBuilders.standaloneSetup(new EffectTestController(tests)).setControllerAdvice(new ExceptionResolver()).build();
        ObjectMapper json = new ObjectMapper();
        JsonNode photo = json.readTree(server.perform(post("/api/v2/admin/tests/photos?name=Me").content(jpeg(900, 600))).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("[created, height, id, name, width]", names(photo), "nothing about where the file is");
        JsonNode price = json.readTree(server.perform(post("/api/v2/admin/tests/price").contentType("application/json")
                .content("{\"effect\":\"one\",\"steps\":\"normal\",\"options\":{\"style\":\"oil\"}}")).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("[allowed, costMicros, leftMicros, limitMicros, recipe, why]", names(price));
        String id = UUID.randomUUID().toString();
        String body = "{\"id\":\"" + id + "\",\"effect\":\"one\",\"steps\":\"normal\",\"photos\":{\"photo\":\"" + photo.get("id").asText() + "\"},\"options\":{\"style\":\"oil\"},"
                + "\"words\":{},\"switches\":{},\"recipe\":" + price.get("recipe") + ",\"costMicros\":" + price.get("costMicros") + "}";
        JsonNode view = json.readTree(server.perform(post("/api/v2/admin/tests").contentType("application/json").content(body)).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("[at, costMicros, effect, elapsed, height, id, isCurrent, kind, reason, recipe, seconds, state, steps, verdict, width]", names(view));
        assertTrue(view.get("isCurrent").asBoolean());

        var refused = server.perform(post("/api/v2/admin/tests").contentType("application/json").content(body.replace(id, UUID.randomUUID().toString()))).andReturn().getResponse();
        assertEquals("409 busy", refused.getStatus() + " " + json.readTree(refused.getContentAsString()).at("/data/code").asText());
        finish(id);
        var part = server.perform(get("/api/v2/admin/tests/" + id + "/file?what=result").header("Range", "bytes=0-3")).andReturn().getResponse();
        assertEquals("206 image/webp RIFF", part.getStatus() + " " + part.getContentType() + " " + new String(part.getContentAsByteArray()));
        assertEquals(200, server.perform(get("/api/v2/admin/tests/photos/" + photo.get("id").asText() + "/file")).andReturn().getResponse().getStatus());
        assertEquals(400, server.perform(get("/api/v2/admin/tests/" + id + "/file?what=user/x")).andReturn().getResponse().getStatus());
        assertEquals("true", json.readTree(server.perform(post("/api/v2/admin/tests/" + id + "/approve")).andReturn().getResponse().getContentAsString()).get("data").toString());
        assertEquals("approved", json.readTree(server.perform(get("/api/v2/admin/tests?effect=one")).andReturn().getResponse().getContentAsString()).at("/data/0/verdict").asText());
        assertEquals(400, server.perform(post("/api/v2/admin/tests/" + id + "/use-as-sample?moment=middle")).andReturn().getResponse().getStatus());
    }

    private static String names (JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names.stream().sorted().toList().toString();
    }

    private static String say (View view) {
        return view.state() + " " + view.reason();
    }

    /** Even if a phone were signed in as the user of all tests, which nobody can be. */
    @Test
    void aTestIsNobodysItem () throws Exception {
        try (NoticeBench.Apple apple = new NoticeBench.Apple()) {
            bench.push = NoticeBench.push(apple, bench.clock);
            tests = tests("1", 4);
            bench.mongo.save(new Features.Switches().setWeekly(true).setFriend(true));
            String photo = photo();
            String session = UserTokenHelper.generateToken();
            bench.mongo.insert(new UserToken().setTokenHash(UserTokenHelper.hash(session)).setUserCode(EffectTests.USER)
                    .setValidity(bench.clock.instant().plus(Duration.ofDays(1)).toEpochMilli()));
            notices.devices.save(EffectTests.USER, session, NoticeBench.wants("phone"));
            recipe("first {{style}}", ",\"free\":[{\"model\":\"painter\",\"tier\":\"normal\",\"prompt\":\"third\",\"images\":[\"photo\"]}]");
            change("one", "free", true);

            for (String steps : List.of("normal", "free", "normal")) {
                Price price = tests.price("one", steps, null);
                Wish wish = new Wish(UUID.randomUUID().toString(), "one", steps, Map.of("photo", photo), Map.of("style", "ink"), null, null, price.recipe(), price.costMicros());
                tests.start(wish);
                bench.mongo.updateFirst(Query.query(Criteria.where("code").is(EffectTests.USER)),
                        Update.update("created", Date.from(bench.clock.instant().minus(Duration.ofDays(30)))), User.class);
                assertEquals("done null", say(finish(wish.id())), steps);
                Job job = store.find(JobStore.key(EffectTests.USER, wish.id()));
                assertTrue(job.getTell() == null && job.getEffect().startsWith("test:"));
            }
            bench.engine.looks.put("secret-supplier/painter", new Look(State.BROKEN, null, "internal_server_error", true));
            Wish broken = wish(photo);
            tests.start(broken);
            assertEquals("failed", finish(broken.id()).state());
            for (int i = 0; i < 10; i++) {
                notices.turn();
                bench.pass(5);
            }
            assertTrue(apple.got.isEmpty() && bench.mongo.getCollection("outbox").countDocuments() == 0, "no message");

            Numbers.Report report = new Numbers(bench.mongo, notices.devices, notices.outbox).of(7);
            assertEquals(new Numbers.People(0, 0, 0, 0, 0, 0, 0), report.people());
            assertTrue(report.days().stream().allMatch(day -> day.made() == 0));
            assertEquals(0, count(Event.class) + count(Visit.class));

            User user = bench.mongo.findOne(Query.query(Criteria.where("code").is(EffectTests.USER)), User.class);
            assertTrue(user.getFreeJob() == null && user.getFreeAt() == null && user.getFreeDevice() == null, "no free picture");
            assertEquals(0, count(FreeDay.class), "nobody else gets one less");
            bench.pass(Duration.ofDays(8));
            assertEquals(0, free.left(EffectTests.USER));
            assertTrue(bench.phones.asked.isEmpty());
        }
    }
}
