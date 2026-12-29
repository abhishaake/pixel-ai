package com.av.pixel.jobs;

import com.av.pixel.accounts.Consent;
import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentJson;
import com.av.pixel.content.ContentOverview;
import com.av.pixel.content.ContentOverview.Checked;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.DraftContent;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.SampleMaker;
import com.av.pixel.content.SampleMaker.Sample;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.dao.User;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engines;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.EffectTest.Verdict;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobRules.Answers;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.photos.ClipCheck.Clip;
import com.av.pixel.photos.ClipCheck.Look;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.ImageReader.Picture;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.service.UserCreditService;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Tries out an effect as it is in the drafts, before anybody gets it. The work itself is a normal job of a user that is
 * not a person, so a test shows exactly what people will get. It costs real money, and only as much as the settings allow.
 */
@Service
@Slf4j
public class EffectTests {

    /** The user of all tests. Nobody can sign in as it. */
    public static final String USER = "admin-test";

    private static final String PHOTOS = PrivateFiles.USER + "test/";
    private static final String JPEG = FileType.JPEG.type();
    private static final String MP4 = FileType.MP4.type();
    private static final int LONGEST_NAME = 60;
    /** The same as in PhotoServiceImpl, which would refuse a smaller one in every test */
    private static final int SHORTEST = 480;
    private static final int LIST = 20;
    /** A server that stopped between the record and its job. After this time nobody goes on with it. */
    private static final Duration STARTING = Duration.ofMinutes(2);
    private static final Pattern STEP = Pattern.compile("(backup, |free, )?step \\d+|music");
    private static final int SHORTEST_LIMIT = 30;

    private final MongoTemplate mongoTemplate;
    private final AdminPage page;
    private final AdminLog adminLog;
    private final ContentDrafts drafts;
    private final DraftContent content;
    private final ContentOverview overview;
    private final ContentPublisher publisher;
    private final SampleMaker samples;
    private final JobService jobs;
    private final JobStore store;
    private final JobWorker worker;
    private final PhotoService photos;
    private final PrivateFiles files;
    private final ImageReader images;
    private final ClipCheck clips;
    private final ResultCheck resultCheck;
    private final Engines engines;
    private final SpendLimit limit;
    private final UserCreditService credits;
    private final Consent consent;
    private final int consentVersion;
    private final int workers;

    public EffectTests (MongoTemplate mongoTemplate, AdminPage page, AdminLog adminLog, ContentDrafts drafts, DraftContent content, ContentOverview overview,
                        ContentPublisher publisher, SampleMaker samples, JobService jobs, JobStore store, JobWorker worker, PhotoService photos,
                        PrivateFiles files, ImageReader images, ClipCheck clips, ResultCheck resultCheck, Engines engines, SpendLimit limit,
                        UserCreditService credits, Consent consent, @Value("${consent.version:2}") int consentVersion, @Value("${jobs.workers:4}") int workers) {
        this.mongoTemplate = mongoTemplate;
        this.page = page;
        this.adminLog = adminLog;
        this.drafts = drafts;
        this.content = content;
        this.overview = overview;
        this.publisher = publisher;
        this.samples = samples;
        this.jobs = jobs;
        this.store = store;
        this.worker = worker;
        this.photos = photos;
        this.files = files;
        this.images = images;
        this.clips = clips;
        this.resultCheck = resultCheck;
        this.engines = engines;
        this.limit = limit;
        this.credits = credits;
        this.consent = consent;
        this.consentVersion = consentVersion;
        this.workers = workers;
    }

    /**
     * @param costMicros null while the recipe is not complete
     * @param why        a sentence when it cannot be started, or null
     */
    public record Price (String recipe, Long costMicros, long leftMicros, long limitMicros, boolean allowed, String why) {
    }

    /** @param recipe and costMicros are what the owner saw before pressing the button */
    public record Wish (String id, String effect, String steps, Map<String, String> photos, Map<String, String> options, Map<String, String> words,
                        Map<String, Boolean> switches, String recipe, Long costMicros) {
    }

    /** @param isCurrent false when the recipe was changed since */
    public record View (String id, String effect, String steps, String state, String reason, Date at, long elapsed, long costMicros, String recipe,
                        boolean isCurrent, String kind, Integer width, Integer height, Integer seconds, Verdict verdict) {
    }

    public record File (byte[] body, String type) {
    }

    /** @param no why it cannot be made. Then the rest can be missing */
    private record Plan (Effect effect, Answers answers, Job job, String recipe, RuntimeException no) {
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createIndex () {
        try {
            mongoTemplate.indexOps(EffectTest.class).ensureIndex(new Index("effect", Sort.Direction.ASC).on("at", Sort.Direction.DESC).named("effect_at"));
        } catch (RuntimeException e) {
            log.error("[CRITICAL] The index for tests of effects could not be created: {}", e.getClass().getSimpleName());
        }
    }

    // ---- Test photos

    public List<TestPhoto> photos () {
        return mongoTemplate.find(new Query().with(Sort.by(Sort.Direction.DESC, "created")), TestPhoto.class);
    }

    /** @param body a picture, or an MP4 for the effects that copy a movement */
    public TestPhoto addPhoto (String name, byte[] body) {
        String text = name == null ? "" : name.strip();
        if (text.isEmpty() || text.length() > LONGEST_NAME) {
            throw new Error("The name must have 1 to " + LONGEST_NAME + " letters");
        }
        if (FileType.of(body) == FileType.MP4) {
            return addClip(text, body);
        }
        Picture picture;
        try {
            picture = images.read(body);
        } catch (ImageReader.Unreadable e) {
            throw new Error(HttpStatus.UNPROCESSABLE_ENTITY, "We can't read this file. Save the picture as JPEG or PNG.");
        } catch (Busy e) {
            throw later("The server is busy. Please try again in a moment.");
        }
        if (Math.min(picture.width(), picture.height()) < SHORTEST) {
            throw new Error(HttpStatus.UNPROCESSABLE_ENTITY, "This photo is too small. It needs at least " + SHORTEST + " pixels on the shorter side.");
        }
        return save(new TestPhoto().setName(text).setKey(PHOTOS + random() + ".jpg").setWidth(picture.width()).setHeight(picture.height()),
                picture.jpeg(), null);
    }

    /** Who is in it is looked at in each test, as with a photo. */
    private TestPhoto addClip (String name, byte[] body) {
        Look look;
        try {
            look = clips.clean(body);
        } catch (Busy e) {
            throw later("The server is busy. Please try again in a moment.");
        }
        if (look.reason() != null) {
            throw new Error(HttpStatus.UNPROCESSABLE_ENTITY, switch (look.reason()) {
                case "short" -> "This clip is too short. It needs at least 3 seconds.";
                case "small" -> "This clip is too small. It needs at least 340 pixels on the shorter side.";
                default -> "We can't read this clip. Save it as MP4.";
            });
        }
        Clip clip = look.clip();
        return save(new TestPhoto().setName(name).setKind(Photo.CLIP).setKey(PHOTOS + random() + ".mp4").setSmallKey(PHOTOS + random() + ".jpg")
                .setWidth(clip.width()).setHeight(clip.height()).setMillis(clip.millis()), clip.video(), clip.small());
    }

    /** @param small only for a clip */
    private TestPhoto save (TestPhoto photo, byte[] body, byte[] small) {
        photo.setId(random()).setCreated(store.now());
        // The record first, so there is never a file that nobody can delete
        mongoTemplate.insert(photo);
        try {
            if (small != null) {
                files.put(photo.getSmallKey(), small, JPEG);
            }
            files.put(photo.getKey(), body, small == null ? JPEG : MP4);
        } catch (RuntimeException e) {
            try {
                // One may be there already. When it cannot be deleted the record stays, and an admin can do it later
                deleteFiles(photo);
                mongoTemplate.remove(photo);
            } catch (RuntimeException later) {
                e.addSuppressed(later);
            }
            throw e;
        }
        adminLog.write("add test photo", photo.getId());
        return photo;
    }

    public void removePhoto (String id) {
        TestPhoto photo = photo(id);
        deleteFiles(photo);
        mongoTemplate.remove(photo);
        adminLog.write("remove test photo", id);
    }

    private void deleteFiles (TestPhoto photo) {
        if (photo.getSmallKey() != null) {
            files.delete(photo.getSmallKey());
        }
        files.delete(photo.getKey());
    }

    /** Of a clip only a picture of it */
    public File photoFile (String id) {
        TestPhoto photo = photo(id);
        return stored(photo.getSmallKey() == null ? photo.getKey() : photo.getSmallKey(), JPEG);
    }

    private TestPhoto photo (String id) {
        TestPhoto photo = mongoTemplate.findById(id, TestPhoto.class);
        if (photo == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such test photo");
        }
        return photo;
    }

    private File stored (String key, String type) {
        byte[] body = key == null ? null : files.get(key);
        if (body == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such file");
        }
        return new File(body, type);
    }

    // ---- What it costs and whether it can start

    public Price price (String effect, String steps, Map<String, String> options) {
        Map<String, String> chosen = options == null ? Map.of() : options;
        Plan plan = plan(effect, steps, draft -> new Answers(Map.of(), chosen, Map.of(), Map.of()));
        Long cost = plan.job() == null ? null : JobSteps.cost(plan.job());
        RuntimeException no = plan.no() == null ? refusal(plan.job()) : plan.no();
        return new Price(plan.recipe(), cost, left(), page.testsPerDayMicros(), no == null, no == null ? null : no.getMessage());
    }

    private Plan plan (String id, String steps, Function<Effect, Answers> fillIn) {
        if (id == null || steps == null || !Set.of("normal", "backup", "free").contains(steps)) {
            throw new Error("effect must be an id, and steps must be normal, backup or free");
        }
        Checked check = overview.check("effects", id);
        LiveEffect live = content.effect(id).orElse(null);
        String wrong = wrong("Effect " + id + ", ", check.problems());
        if (live == null || wrong != null) {
            return new Plan(null, null, null, check.recipe(), incomplete(wrong == null ? "The recipe is not complete." : wrong));
        }
        Effect effect = live.effect();
        if (effect.getRecipe().getTimeLimitSeconds() < SHORTEST_LIMIT) {
            return new Plan(null, null, null, live.recipe(), incomplete("The recipe needs a time limit of at least " + SHORTEST_LIMIT + " seconds."));
        }
        try {
            Answers answers = fillIn.apply(effect);
            Job job = JobRules.planTest(live, answers, steps).orElse(null);
            if (job == null) {
                return new Plan(null, null, null, live.recipe(), incomplete("This effect has no " + steps + " steps."));
            }
            // Fails here, and not later, when a tier is missing
            JobSteps.cost(job);
            return new Plan(effect, answers, job, live.recipe(), null);
        } catch (NullPointerException | ClassCastException | IndexOutOfBoundsException e) {
            // A half-written draft can miss anything
            return new Plan(null, null, null, live.recipe(), incomplete("Something in the form or the recipe is missing or empty that may not be."));
        }
    }

    /** Only the steps must be right. An effect without a picture or with a long title can be tried out. */
    private static String wrong (String place, List<Problem> problems) {
        return problems.stream().filter(problem -> problem.error() && problem.where().startsWith(place)
                        && STEP.matcher(problem.where().substring(place.length())).matches())
                .map(problem -> "Fix this first: " + problem.where().substring(place.length()) + ": " + problem.what() + ".").findFirst().orElse(null);
    }

    /** @return why this complete job cannot be started now, or null */
    private RuntimeException refusal (Job job) {
        if (workers < 1) {
            return later("This server makes nothing (jobs.workers is 0).");
        }
        if (page.testsPerDayMicros() <= 0) {
            return used("No money is set for tests. The setting is admin.tests-per-day-usd.");
        }
        if (job.getCredits() <= 0) {
            return incomplete("The effect needs a price first.");
        }
        AiModel free = JobSteps.withoutCost(job);
        if (free != null) {
            // It would be paid without being counted, and less than nothing would even bring money back
            return incomplete("The model " + free.getName() + " has no cost for this level. Write it on the page Prices first.");
        }
        List<String> off = publisher.state().getOffModels();
        for (AiModel model : JobRules.models(job, job.getNormal())) {
            Engine engine = engines.of(model.getProvider());
            if (engine == null || !engine.isOn()) {
                return later("This server has no key for the AI company.");
            }
            if (off.contains(model.getId())) {
                return later("The model " + model.getName() + " is switched off. Switch it on first.");
            }
        }
        if ("video".equals(job.getKind()) && !resultCheck.canCheckVideos()) {
            return later("This server cannot look inside videos, because ffmpeg is missing.");
        }
        long cost = JobSteps.cost(job);
        if (cost > left()) {
            return used("There is not enough money left for tests today.");
        }
        return limit.full(USER, cost) == null ? null : used("The daily limit for all AI work leaves no room for this test today.");
    }

    // ---- Starting

    public View start (Wish wish) {
        JobRules.checkId(wish.id());
        String print = ContentJson.fingerprint(Arrays.asList(wish.effect(), wish.steps(), wish.photos(), wish.options(), wish.words(), wish.switches(), wish.recipe()));
        EffectTest known = mongoTemplate.findById(wish.id(), EffectTest.class);
        if (known != null) {
            return again(known, print);
        }
        Plan plan = plan(wish.effect(), wish.steps(), effect -> JobRules.read(effect, new StartJobRequest().setPhotos(wish.photos())
                .setOptions(wish.options()).setWords(wish.words()).setSwitches(wish.switches())));
        if (plan.no() != null) {
            throw plan.no();
        }
        Job job = plan.job();
        long cost = JobSteps.cost(job);
        if (!plan.recipe().equals(wish.recipe()) || !Objects.equals(cost, wish.costMicros())) {
            throw changed("The recipe or its cost was changed. Please look at it again.").with("recipe", plan.recipe()).with("costMicros", cost);
        }
        RuntimeException no = refusal(job);
        if (no != null) {
            throw no;
        }

        EffectTest test = new EffectTest().setId(wish.id()).setEffect(wish.effect()).setSteps(wish.steps()).setRecipe(plan.recipe()).setCostMicros(cost)
                .setPhotos(new LinkedHashMap<>(plan.answers().photos())).setRequest(print).setJob(JobStore.key(USER, wish.id()))
                .setWho(AdminCaller.who()).setAt(store.now());
        try {
            // Before anything is paid: of two clicks, also on two servers, only one gets past this line
            mongoTemplate.insert(test);
        } catch (DuplicateKeyException e) {
            return again(mongoTemplate.findById(wish.id(), EffectTest.class), print);
        }
        job.setId(test.getJob()).setUserCode(USER).setPhoneId(test.getId()).setRequest(print);
        String day;
        try {
            busy();
            jobs.checkWords(plan.answers());
            user();
            // How long the photos stay depends on when the job begins
            jobs.begin(job);
            usePhotos(plan.effect(), job);
            credits.addCreditsOnce(USER, job.getCredits(), "test:" + test.getId());
            day = pay(cost);
        } catch (RuntimeException e) {
            mongoTemplate.remove(test);
            throw e;
        }
        // Again, because looking at the photos took a while
        jobs.begin(job);
        try {
            store.insert(job);
        } catch (DuplicateKeyException e) {
            // Another test began at this very moment. Ours never did, so it cost nothing.
            change(day, null, new Update().inc("spent", -cost).inc("tests", -1));
            mongoTemplate.remove(test);
            throw running();
        }
        adminLog.write("test effect", test.getEffect() + " " + test.getSteps() + " " + test.getId() + ", " + cost + " micros");
        worker.run(job);
        return view(test, plan.recipe());
    }

    private View again (EffectTest known, String print) {
        if (known == null) {
            // The first click was refused just now, and this one would be too
            throw later("This test could not start. Please try again.");
        }
        if (!print.equals(known.getRequest())) {
            throw new Refusal(HttpStatus.CONFLICT, "there", "This test was already started in another way. Please begin a new one.");
        }
        return view(known, recipe(known.getEffect()));
    }

    private void busy () {
        if (store.active(USER) != null) {
            throw running();
        }
    }

    /** Made when it is first needed. Always the same id, so there is never a second one. */
    private void user () {
        if (!mongoTemplate.exists(Query.query(Criteria.where("code").is(USER)), User.class)) {
            User user = new User().setCode(USER).setFirstName("Test").setNoGift(true);
            user.setId(new ObjectId(UserTokenHelper.hash(USER).substring(0, 24)));
            user.setCreated(store.now());
            try {
                mongoTemplate.insert(user);
            } catch (DuplicateKeyException e) {
                // Another server made it at the same moment.
            }
        }
        consent.give(USER, consentVersion);
    }

    /** Each test takes the way of a phone, with a new copy of the photo, so the usual check of photos runs too. */
    private void usePhotos (Effect effect, Job job) {
        for (Map.Entry<String, String> chosen : Map.copyOf(job.getPhotos()).entrySet()) {
            String key = chosen.getKey();
            TestPhoto photo = mongoTemplate.findById(chosen.getValue(), TestPhoto.class);
            byte[] body = photo == null ? null : files.get(photo.getKey());
            if (body == null) {
                throw new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "photo", "This test photo is not there any more. Please choose another one.")
                        .with("key", key).with("reason", "unreadable");
            }
            try {
                String type = Photo.CLIP.equals(photo.getKind()) ? MP4 : JPEG;
                String copy = photos.start(USER, body.length, type).id();
                files.put(mongoTemplate.findById(copy, Photo.class).getRawKey(), body, type);
                photos.done(USER, copy);
                job.getPhotos().put(key, copy);
            } catch (Refusal e) {
                throw e.with("key", key);
            }
        }
        jobs.checkPhotos(USER, effect, job);
    }

    // ---- Money

    private String today () {
        return LocalDate.ofInstant(store.now().toInstant(), ZoneOffset.UTC).toString();
    }

    /** What a test cost more than expected: a step whose answer got lost is paid twice. Counted once, when the test is over. */
    private void countRest () {
        Criteria open = Criteria.where("counted").ne(true).and("at").gt(Date.from(store.now().toInstant().minus(Duration.ofDays(1))));
        for (EffectTest test : mongoTemplate.find(Query.query(open), EffectTest.class)) {
            Job job = store.find(test.getJob());
            if (job == null || job.getStage() != Stage.ENDED) {
                continue;
            }
            long rest = JobSteps.paid(job) - test.getCostMicros();
            boolean isMine = mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(test.getId()).and("counted").ne(true)),
                    Update.update("counted", true), EffectTest.class).getModifiedCount() > 0;
            if (isMine && rest > 0) {
                change(LocalDate.ofInstant(test.getAt().toInstant(), ZoneOffset.UTC).toString(), null, new Update().inc("spent", rest));
            }
        }
    }

    private long left () {
        countRest();
        TestDay day = mongoTemplate.findById(today(), TestDay.class);
        return Math.max(0, page.testsPerDayMicros() - (day == null ? 0 : day.getSpent()));
    }

    /** In one step, so many starts at once cannot pass the limit together. @return the day that counts it */
    private String pay (long cost) {
        String day = today();
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("_id").is(day)), new Update().setOnInsert("spent", 0L).setOnInsert("tests", 0), TestDay.class);
        } catch (DuplicateKeyException e) {
            // Another test made it at the same moment.
        }
        if (!change(day, page.testsPerDayMicros() - cost, new Update().inc("spent", cost).inc("tests", 1))) {
            throw used("There is not enough money left for tests today.");
        }
        return day;
    }

    /** @param atMost what may have been spent before, or null */
    private boolean change (String day, Long atMost, Update update) {
        Criteria which = Criteria.where("_id").is(day);
        return mongoTemplate.findAndModify(Query.query(atMost == null ? which : which.and("spent").lte(atMost)), update,
                FindAndModifyOptions.options().returnNew(true), TestDay.class) != null;
    }

    // ---- Looking at it

    public View read (String id) {
        EffectTest test = require(id);
        return view(test, recipe(test.getEffect()));
    }

    /** The last ones, newest first. */
    public List<View> list (String effect) {
        List<EffectTest> tests = mongoTemplate.find(Query.query(Criteria.where("effect").is(effect)).with(Sort.by(Sort.Direction.DESC, "at")).limit(LIST), EffectTest.class);
        String recipe = tests.isEmpty() ? null : recipe(effect);
        return tests.stream().map(test -> view(test, recipe)).toList();
    }

    /** @param what result or poster */
    public File file (String id, String what) {
        Job job = store.find(require(id).getJob());
        if (!isDone(job)) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such file");
        }
        return switch (what) {
            case "result" -> stored(job.getResultKey(), job.getResultType());
            case "poster" -> stored(job.getPosterKey(), JPEG);
            default -> throw new Error("what must be result or poster");
        };
    }

    private EffectTest require (String id) {
        EffectTest test = mongoTemplate.findById(id, EffectTest.class);
        if (test == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such test");
        }
        return test;
    }

    /** @return the fingerprint of the recipe as it is now, or null while it is not complete or the effect is gone */
    private String recipe (String effect) {
        return content.effect(effect).map(LiveEffect::recipe).orElse(null);
    }

    private static boolean isDone (Job job) {
        return job != null && job.getStage() == Stage.ENDED && job.getOutcome() == Outcome.DONE;
    }

    private View view (EffectTest test, String recipeNow) {
        Job job = store.find(test.getJob());
        boolean isCurrent = test.getRecipe().equals(recipeNow);
        if (job == null) {
            boolean isStarting = store.now().before(Date.from(test.getAt().toInstant().plus(STARTING)));
            return new View(test.getId(), test.getEffect(), test.getSteps(), isStarting ? "running" : "failed", isStarting ? null : "not-started", test.getAt(), 0,
                    test.getCostMicros(), test.getRecipe(), isCurrent, null, null, null, null, test.getVerdict());
        }
        boolean isDone = isDone(job);
        String state = job.getStage() != Stage.ENDED ? "running" : isDone ? "done" : job.getOutcome() == Outcome.REFUSED ? "refused" : "failed";
        String reason = "running".equals(state) || isDone ? null : job.getOutcome() == Outcome.UNPAID ? "credits" : job.whyNot();
        Date until = job.getEnded() == null ? store.now() : job.getEnded();
        return new View(test.getId(), test.getEffect(), test.getSteps(), state, reason, test.getAt(),
                Math.max(0, (until.getTime() - job.getCreated().getTime()) / 1000), test.getCostMicros(), test.getRecipe(), isCurrent, job.getKind(),
                isDone ? job.getWidth() : null, isDone ? job.getHeight() : null,
                isDone && job.getMillis() != null ? (int) Math.round(job.getMillis() / 1000.0) : null, test.getVerdict());
    }

    // ---- What the owner says about it

    /** Now this recipe may be published. */
    public void approve (String id) {
        EffectTest test = require(id);
        if (!"normal".equals(test.getSteps()) || !isDone(store.find(test.getJob()))) {
            throw changed("Only a finished test of the normal steps can be approved.");
        }
        try {
            drafts.approve(test.getEffect(), test.getRecipe());
        } catch (Error e) {
            if (e.getHttpStatus() == HttpStatus.CONFLICT) {
                throw changed("The recipe was changed after this test. Make a new one and look at that.");
            }
            throw e;
        }
        say(id, Verdict.approved);
    }

    public void reject (String id) {
        EffectTest test = require(id);
        if (test.getVerdict() == Verdict.approved) {
            // Or the effect could still go live with what the owner just called not good
            drafts.takeBack(test.getEffect(), test.getRecipe());
        }
        say(id, Verdict.rejected);
        adminLog.write("reject test", test.getEffect() + " " + id);
    }

    private void say (String id, Verdict verdict) {
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(id)), Update.update("verdict", verdict), EffectTest.class);
    }

    /** @param before the photo of this test also becomes the picture from before */
    public Sample useAsSample (String id, boolean fromEnd, boolean before) throws IOException {
        EffectTest test = require(id);
        Job job = store.find(test.getJob());
        if (!isDone(job)) {
            throw new Error(HttpStatus.CONFLICT, "This test has no result");
        }
        // All files are looked for first, so that nothing is changed when one is gone
        byte[] result = stored(job.getResultKey(), null).body();
        byte[] photo = before ? photoFile(firstPhoto(test)).body() : null;
        return samples.result(test.getEffect(), new ByteArrayInputStream(result), fromEnd, photo);
    }

    /** In the order of the form, which the database does not promise to keep. */
    private String firstPhoto (EffectTest test) {
        Effect effect = drafts.read().effects().get(test.getEffect());
        if (effect == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no effect " + test.getEffect());
        }
        return effect.getForm().stream().filter(piece -> "photo".equals(piece.getType())).map(FormPiece::getKey).filter(test.getPhotos()::containsKey)
                .map(test.getPhotos()::get).findFirst().orElseThrow(() -> new Error(HttpStatus.CONFLICT, "This test had no photo"));
    }

    // ---- Refusals

    private static Error incomplete (String text) {
        return new Error(HttpStatus.UNPROCESSABLE_ENTITY, text);
    }

    private static Refusal changed (String text) {
        return new Refusal(HttpStatus.CONFLICT, "changed", text);
    }

    private static Refusal running () {
        return new Refusal(HttpStatus.CONFLICT, "busy", "Another test is running. Please wait until it is finished.");
    }

    private static Refusal used (String text) {
        return new Refusal(HttpStatus.TOO_MANY_REQUESTS, "limit", text);
    }

    private static Refusal later (String text) {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", text);
    }

    private static String random () {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
