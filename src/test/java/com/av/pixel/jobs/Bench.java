package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.LiveContent;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.LiveContent.LiveModel;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.Recipe;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.content.draft.Recipe.Variant;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.credits.Tries;
import com.av.pixel.credits.Wallet;
import com.av.pixel.dao.User;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engines;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.ApplePush;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.photos.ClipCutter;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Music;
import com.av.pixel.safety.IdeaCheck;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** A real database, and everybody else in memory. They keep the promises of their interfaces, and can fail. */
class Bench {

    static final int START = 1000;
    static final String USER = "P1";
    static final int FREE_PER_DAY = 3;

    /** The server stops here. No code of ours can catch it. */
    static class Crash extends java.lang.Error {
        Crash () {
            super("crash", null, false, false);
        }
    }

    /** Counts every step to somebody else, and stops the server at one of them. */
    static class Fuse {
        int count;
        int at = -1;
        /** The step was done, but the answer never came */
        boolean after;
        boolean isBlown;
        /** Then nothing stops, but this happens just before the step */
        Runnable meanwhile;

        Object step (Call call) throws Throwable {
            boolean now = ++count == at;
            if (now && meanwhile != null) {
                meanwhile.run();
                return call.run();
            }
            if (isBlown || now && !after) {
                isBlown = true;
                throw new Crash();
            }
            Object answer = call.run();
            if (now) {
                isBlown = true;
                throw new Crash();
            }
            return answer;
        }
    }

    interface Call {
        Object run () throws Throwable;
    }

    /** One of our servers. All of them see the same world. */
    class Server {
        final Fuse fuse = new Fuse();
        final JobStore store;
        final JobSteps steps;
        final JobWorker worker;
        final JobViews views;
        final JobService service;
        final JobMessages messages;
        final UserFiles userFiles;
        final FreePictures free;
        final NoticeBench.Parts notices;

        Server (String callbackUrl) {
            MongoTemplate weak = mock(MongoTemplate.class, withSettings().stubOnly().defaultAnswer(call -> through(call.getMethod(), mongo, call.getArguments())));
            store = new JobStore(weak, clock);
            Engines engines = new Engines(List.of(weak(Engine.class, engine)));
            ResultCheck check = weak(ResultCheck.class, results);
            PhotoService photoService = weak(PhotoService.class, photos);
            PrivateFiles privateFiles = weak(PrivateFiles.class, files);
            Consent consent = consent(weak, photoService, publisher);
            Codes codes = new Codes(weak);
            free = new FreePictures(weak, codes, weak(DeviceCheck.class, phones), publisher, new Features(weak), FREE_PER_DAY, clock);
            ApplePush apple = !push.isOn() ? push
                    : mock(ApplePush.class, withSettings().stubOnly().defaultAnswer(call -> through(call.getMethod(), push, call.getArguments())));
            notices = new NoticeBench.Parts(weak, store, apple, clock);
            steps = new JobSteps(store, weak(Wallet.class, wallet), weak(SpendLimit.class, limit), weak(Tries.class, tries), privateFiles, photoService,
                    weak(ClipCutter.class, cutter), check, weak(Music.class, music), engines, publisher, consent, codes, callbackUrl, 5, free, notices.notices);
            worker = new JobWorker(store, steps, check, 0);
            views = new JobViews(store, privateFiles, photoService, notices.notices);
            userFiles = new UserFiles(store, privateFiles, photoService, codes);
            service = new JobService(store, worker, views, userFiles, live, weak(Wallet.class, wallet), weak(SpendLimit.class, limit), weak(Tries.class, tries),
                    photoService, weak(SafetyCheck.class, safety), weak(IdeaCheck.class, ideas), check, engines, consent, new StoppedUsers(weak, null, codes, null), codes, 20, free);
            messages = new JobMessages(store, engines);
            // Putting the parts together is no step of the work
            fuse.count = 0;
        }

        private <T> T weak (Class<T> type, T real) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> through(method, real, args)));
        }

        private Object through (java.lang.reflect.Method method, Object real, Object[] args) throws Throwable {
            return fuse.step(() -> {
                try {
                    return method.invoke(real, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        }
    }

    static Consent consent (MongoTemplate mongo, PhotoService photos, ContentPublisher content) {
        DefaultListableBeanFactory parts = new DefaultListableBeanFactory();
        parts.registerSingleton("photos", photos);
        return new Consent(mongo, parts.getBeanProvider(PhotoService.class), content, 1);
    }

    static class MovingClock extends Clock {
        volatile Instant now = Instant.parse("2027-01-10T12:00:00Z");

        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant () {
            return now;
        }
    }

    class FakeWallet implements Wallet {
        final Map<String, Integer> free = new HashMap<>();
        final Map<String, Integer> holds = new LinkedHashMap<>();
        final Map<String, String> settled = new LinkedHashMap<>();
        int taken;
        /** Returned without knowing that they were set aside. That must never be needed. */
        int invented;

        @Override
        public synchronized Held hold (String userCode, String jobKey, int credits) {
            if (holds.containsKey(jobKey)) {
                return Held.HELD;
            }
            if (settled.containsKey(jobKey)) {
                return Held.SETTLED_BEFORE;
            }
            if (free.getOrDefault(userCode, START) < credits) {
                return Held.TOO_FEW;
            }
            free.merge(userCode, START - credits, (now, first) -> now - credits);
            holds.put(jobKey, credits);
            return Held.HELD;
        }

        @Override
        public synchronized Settled take (String userCode, String jobKey) {
            Integer credits = holds.remove(jobKey);
            if (credits == null) {
                return settled.containsKey(jobKey) ? Settled.BEFORE : Settled.NOT_FOUND;
            }
            taken += credits;
            settled.put(jobKey, "taken");
            return Settled.NOW;
        }

        @Override
        public synchronized Settled giveBack (String userCode, String jobKey, int credits) {
            Integer held = holds.remove(jobKey);
            if (held == null) {
                if (settled.containsKey(jobKey)) {
                    return Settled.BEFORE;
                }
                invented += credits;
                held = credits;
            }
            free.merge(userCode, held, Integer::sum);
            settled.put(jobKey, "returned");
            return Settled.NOW;
        }

        @Override
        public synchronized Balance balance (String userCode) {
            return new Balance(free.getOrDefault(userCode, START), holds.values().stream().mapToInt(Integer::intValue).sum());
        }
    }

    static class FakeLimit implements SpendLimit {
        long limit = 20_000_000;
        Full full;
        final Map<String, Long> spent = new HashMap<>();

        @Override
        public synchronized Reserved reserve (String jobKey, String userCode, long micros) {
            if (!spent.containsKey(jobKey) && spent.values().stream().mapToLong(Long::longValue).sum() + micros > limit) {
                return new Reserved(null, Full.DAY);
            }
            spent.putIfAbsent(jobKey, micros);
            return new Reserved("2027-01-10", null);
        }

        @Override
        public synchronized void correct (String jobKey, String day, long micros) {
            spent.computeIfPresent(jobKey, (job, before) -> micros);
        }

        @Override
        public Reserved reserveSmall (String userCode, long micros) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void correctSmall (String day, String userCode, long reservedMicros, long realMicros) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Full full (String userCode, long micros) {
            return full;
        }
    }

    static class FakeTries implements Tries {
        boolean tooMany;
        boolean tooManyIdeas;
        /** Job and what was said about it. Saying it twice counts once. */
        final Map<String, String> ended = new HashMap<>();

        @Override
        public boolean reached (String userCode) {
            return tooMany;
        }

        @Override
        public synchronized void ended (String userCode, String jobKey, boolean refusedForContent, long micros) {
            ended.put(jobKey, refusedForContent + " " + micros);
        }

        @Override
        public boolean idea (String userCode) {
            return !tooManyIdeas;
        }

        @Override
        public boolean better (String userCode, int most) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean help (String userCode) {
            throw new UnsupportedOperationException();
        }
    }

    class FakeFiles implements PrivateFiles {
        final Map<String, byte[]> all = new TreeMap<>();
        final Map<String, String> types = new HashMap<>();

        @Override
        public synchronized void put (String key, byte[] body, String type) {
            assertTrue(key.matches("user/(mk|re|st)/[a-z0-9]{32}\\.(jpg|png|webp|mp4)"), key);
            // A file that no record names could never be deleted
            assertTrue(mongo.getCollection("gen_jobs").find().into(new ArrayList<>()).stream().anyMatch(job -> job.toJson().contains(key)), "written before its name was saved");
            all.put(key, body);
            types.put(key, type);
        }

        @Override
        public synchronized byte[] get (String key) {
            return all.get(key);
        }

        @Override
        public synchronized void delete (String key) {
            assertTrue(key.startsWith(USER));
            all.remove(key);
        }

        @Override
        public String link (String key, Duration lasts) {
            return "https://files.test/" + key;
        }

        @Override
        public String forEngine (String key, String type, Duration lasts) {
            return type + " " + key;
        }

        @Override
        public Upload upload (String key, String type, int bytes, Duration lasts) {
            throw new UnsupportedOperationException();
        }
    }

    class FakePhotos implements PhotoService {
        final Map<String, Photo> all = new HashMap<>();

        void add (String id, Verdict verdict, Face... faces) {
            all.put(id, new Photo().setId(id).setUserCode(USER).setState(Photo.State.CHECKED).setKey("user/ph/" + id + ".jpg").setSmallKey("user/ph/" + id + "-s.jpg")
                    .setFindings(new PhotoFindings(verdict, List.of(faces))).setKeepUntil(Date.from(clock.instant().plus(Duration.ofHours(24)))));
        }

        @Override
        public Start start (String userCode, int bytes, String type) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Photo done (String userCode, String id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public synchronized Photo use (String userCode, String id, Date keepUntil) {
            Photo photo = all.get(id);
            if (photo == null) {
                return null;
            }
            if (keepUntil.after(photo.getKeepUntil())) {
                photo.setKeepUntil(keepUntil);
            }
            return photo;
        }

        /** Photo and how often somebody was paid to look for well-known people in it */
        final Map<String, Integer> asked = new HashMap<>();
        Verdict people = Verdict.FINE;

        void addClip (String id, int millis) {
            add(id, Verdict.FINE);
            all.get(id).setKind(Photo.CLIP).setKey("user/ph/" + id + ".mp4").setMillis(millis);
            files.all.put("user/ph/" + id + ".mp4", ("clip " + id).getBytes());
        }

        @Override
        public synchronized Verdict people (Photo photo) {
            if (photo.getKnown() == null) {
                asked.merge(photo.getId(), 1, Integer::sum);
                if (people == Verdict.UNKNOWN) {
                    return people;
                }
                photo.setKnown(people == Verdict.REFUSED);
            }
            return photo.getKnown() ? Verdict.REFUSED : Verdict.FINE;
        }

        @Override
        public synchronized void deleteUnused (String userCode) {
            Job running = mongo.find(new org.springframework.data.mongodb.core.query.Query(), Job.class).stream()
                    .filter(job -> Boolean.TRUE.equals(job.getActive())).findFirst().orElse(new Job());
            all.keySet().removeIf(id -> !running.getPhotos().containsValue(id));
        }

        @Override
        public synchronized void delete (String userCode, Collection<String> ids) {
            all.keySet().removeAll(ids);
        }

        @Override
        public void deleteAll (String userCode) {
            all.clear();
        }
    }

    static class FakeSafety implements SafetyCheck {
        Verdict words = Verdict.FINE;
        final List<String> read = new CopyOnWriteArrayList<>();

        @Override
        public PhotoFindings photo (byte[] jpeg) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict picture (byte[] jpeg, boolean strict) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict people (byte[] jpeg) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict words (String text) {
            read.add(text);
            return words;
        }
    }

    static class FakeIdeas implements IdeaCheck {
        Answer answer = Answer.FINE;
        final List<String> read = new CopyOnWriteArrayList<>();

        @Override
        public synchronized Answer look (String words) {
            read.add(words);
            return answer;
        }
    }

    static class FakeResults implements ResultCheck {
        boolean canCheckVideos = true;
        /** What it says next. FINE when there is nothing. */
        final Deque<Verdict> next = new ArrayDeque<>();
        Verdict always = Verdict.FINE;
        /** With UNKNOWN: it is the fault of the file */
        boolean isBroken;
        final List<String> kinds = new CopyOnWriteArrayList<>();

        @Override
        public boolean canCheckVideos () {
            return canCheckVideos;
        }

        @Override
        public synchronized Result check (byte[] file, String kind, boolean noKnownPeople, boolean strict, boolean transparent) {
            kinds.add(kind + (noKnownPeople ? " without known people" : "") + (strict ? " strictly" : "") + (transparent ? " without background" : ""));
            Verdict verdict = next.isEmpty() ? always : next.poll();
            boolean video = "video".equals(kind);
            return new Result(verdict, verdict == Verdict.FINE ? "poster".getBytes() : null, video ? "video/mp4" : "image/png", 720, 1280, video ? 5042 : null, verdict == Verdict.UNKNOWN && isBroken);
        }
    }

    static class FakeCutter implements ClipCutter {
        /** So many times there is no room */
        int busy;
        boolean cannotRead;
        final List<Integer> cuts = new CopyOnWriteArrayList<>();

        @Override
        public synchronized byte[] cut (byte[] clip, int seconds) {
            if (busy > 0) {
                busy--;
                throw new Busy();
            }
            cuts.add(seconds);
            return cannotRead ? null : (new String(clip) + " cut to " + seconds).getBytes();
        }
    }

    static class FakeMusic implements Music {
        /** So many times there is no room */
        int busy;
        boolean cannotRead;
        final List<Integer> lengths = new CopyOnWriteArrayList<>();

        @Override
        public synchronized byte[] under (byte[] video, byte[] music, int millis) {
            lengths.add(millis);
            if (busy > 0) {
                busy--;
                throw new Busy();
            }
            return cannotRead ? null : (new String(video, StandardCharsets.ISO_8859_1) + " with " + new String(music)).getBytes(StandardCharsets.ISO_8859_1);
        }
    }

    /** Apple. The part of a token before the dot names the phone. */
    static class FakePhones implements DeviceCheck {
        boolean isOn = true;
        /** What it says next instead of the truth */
        final Deque<Bit> next = new ArrayDeque<>();
        /** So many marks do not arrive */
        int losesMarks;
        final Set<String> marked = ConcurrentHashMap.newKeySet();
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        /** Called after a phone was looked up and before we hear the answer */
        Runnable whileAsking = () -> {
        };

        @Override
        public boolean isOn () {
            return isOn;
        }

        @Override
        public Bit ask (String token) {
            asked.add(token);
            Bit said = next.isEmpty() ? null : next.poll();
            Bit bit = said != null ? said : marked.contains(token.split("\\.")[0]) ? Bit.USED : Bit.NEW;
            whileAsking.run();
            return bit;
        }

        @Override
        public boolean mark (String token) {
            if (losesMarks > 0) {
                losesMarks--;
                return false;
            }
            marked.add(token.split("\\.")[0]);
            return true;
        }

        @Override
        public Bit askFriend (String token) {
            throw new IllegalStateException("not asked by jobs");
        }

        @Override
        public boolean markFriend (String token) {
            throw new IllegalStateException("not marked by jobs");
        }
    }

    /** Takes 20 seconds for everything, unless told otherwise. */
    class FakeEngine implements Engine {
        record Request (String id, Work work, Instant ready) {
        }

        final Map<String, Request> requests = new LinkedHashMap<>();
        final List<String> cancelled = new CopyOnWriteArrayList<>();
        final List<String> tooLate = new CopyOnWriteArrayList<>();
        /** What becomes of the requests at one address. FINISHED when nothing is said. */
        final Map<String, Look> looks = new HashMap<>();
        /** Thrown before anything is taken, one for each call */
        final Deque<NotSent> refuses = new ArrayDeque<>();
        /** Called while we still wait for the answer */
        java.util.function.Consumer<Request> whileSending = request -> {
        };
        /** Takes it, but the answer gets lost */
        int losesAnswers;
        /** Nobody knows what became of a cancel */
        boolean losesCancels;
        Duration time = Duration.ofSeconds(20);
        boolean isOn = true;
        boolean isAway;
        int downloads;
        RuntimeException downloadFails;
        boolean givesText;

        @Override
        public String provider () {
            return "fal";
        }

        @Override
        public boolean isOn () {
            return isOn;
        }

        @Override
        public synchronized Sent send (Work work) throws NotSent {
            if (!refuses.isEmpty()) {
                throw refuses.poll();
            }
            Request request = new Request("r" + (requests.size() + 1), work, clock.instant().plus(time));
            requests.put(request.id(), request);
            whileSending.accept(request);
            if (losesAnswers > 0) {
                losesAnswers--;
                throw new NotSent(NotSent.Why.UNKNOWN, "no-answer");
            }
            return new Sent(request.id(), "s/" + request.id(), "x/" + request.id(), "c/" + request.id());
        }

        boolean isReady (Request request) {
            return !clock.instant().isBefore(request.ready());
        }

        @Override
        public Sent find (String endpoint, String requestId) {
            return requestId.matches("[A-Za-z0-9-]+") ? new Sent(requestId, "s/" + requestId, "x/" + requestId, "c/" + requestId) : null;
        }

        @Override
        public synchronized Look look (Sent sent, String resultField) {
            Request request = requests.get(sent.requestId());
            if (isAway || !isReady(request) && !cancelled.contains(request.id())) {
                return new Look(State.WAITING, null, null, true);
            }
            if (cancelled.contains(request.id())) {
                return new Look(State.BROKEN, null, "client_cancelled", true);
            }
            return looks.getOrDefault(request.work().endpoint(), new Look(State.FINISHED, "file:" + request.work().endpoint() + ":" + request.id(), null, true));
        }

        @Override
        public synchronized Cancelled cancel (Sent sent) {
            if (losesCancels) {
                return Cancelled.UNKNOWN;
            }
            if (isReady(requests.get(sent.requestId()))) {
                tooLate.add(sent.requestId());
                return Cancelled.TOO_LATE;
            }
            cancelled.add(sent.requestId());
            return Cancelled.YES;
        }

        @Override
        public synchronized byte[] download (String file, int atMostBytes) {
            downloads++;
            if (downloadFails != null) {
                throw downloadFails;
            }
            return givesText ? "{\"error\": \"none\"}".getBytes() : file.contains("video") ? MP4 : PNG;
        }

        /** Requests for one address */
        long count (String endpoint) {
            return requests.values().stream().filter(request -> request.work().endpoint().equals(endpoint)).count();
        }
    }

    static final byte[] MP4 = "\0\0\0\u0018ftypmp42 video".getBytes(StandardCharsets.ISO_8859_1);
    static final byte[] PNG = "\u0089PNG\r\n\u001a\n a picture".getBytes(StandardCharsets.ISO_8859_1);

    static final String PAINT = "secret-supplier/painter/edit";
    static final String SKETCH = "secret-supplier/sketcher/edit";
    static final String MOVE = "secret-supplier/mover/video";
    static final String OTHER = "secret-supplier/other/video";
    static final String DREAM = "secret-supplier/dreamer/video";

    final MovingClock clock = new MovingClock();
    final MongoClient client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
    final MongoTemplate mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
    final Map<String, Effect> effects = new HashMap<>();
    final Map<String, AiModel> models = new HashMap<>();
    /** Files of ours that the recipes name */
    final Map<String, String> clips = new HashMap<>();
    final ContentState state = new ContentState();
    final ContentPublisher publisher = mock(ContentPublisher.class, withSettings().stubOnly());
    final LiveContent live = mock(LiveContent.class, withSettings().stubOnly());

    FakeWallet wallet = new FakeWallet();
    FakeLimit limit = new FakeLimit();
    FakeTries tries = new FakeTries();
    FakeFiles files = new FakeFiles();
    FakePhotos photos = new FakePhotos();
    FakeSafety safety = new FakeSafety();
    FakeIdeas ideas = new FakeIdeas();
    FakeResults results = new FakeResults();
    FakeCutter cutter = new FakeCutter();
    FakeMusic music = new FakeMusic();
    FakeEngine engine = new FakeEngine();
    FakePhones phones = new FakePhones();
    /** Without a key, so there are no messages */
    ApplePush push = NoticeBench.withoutKey();

    Bench () {
        models.put("painter", model("painter", "image", PAINT, 50_000));
        models.put("sketcher", model("sketcher", "image", SKETCH, 15_000));
        models.put("mover", model("mover", "video", MOVE, 230_000));
        models.put("other", model("other", "video", OTHER, 300_000));
        when(publisher.state()).thenAnswer(call -> state);
        when(live.isMakingOff()).thenAnswer(call -> state.isOffMaking());
        // The same choice as LiveContent makes
        when(live.effect(anyString())).thenAnswer(call -> {
            Effect effect = effects.get(call.<String>getArgument(0));
            if (effect == null || state.getOffEffects().contains(effect.getId())) {
                return Optional.empty();
            }
            Recipe recipe = effect.getRecipe();
            boolean works = recipe.getSteps().stream().noneMatch(step -> state.getOffModels().contains(step.getModel()));
            return works || !recipe.getBackup().isEmpty()
                    ? Optional.of(new LiveEffect(7, "print", effect, works ? recipe.getSteps() : recipe.getBackup(),
                            !state.isOffFree() && recipe.getFree().stream().noneMatch(step -> state.getOffModels().contains(step.getModel())) ? recipe.getFree() : List.of(), models, clips)) : Optional.empty();
        });
        when(live.model(anyString())).thenAnswer(call -> Optional.ofNullable(models.get(call.<String>getArgument(0)))
                .filter(model -> model.isShown() && !state.getOffModels().contains(model.getId())).map(model -> new LiveModel(7, model)));
        effect("one", false, step("mover", "photo"));
        effect("two", false, step("painter", "photo"), step("mover", "step1"));
        effect("one-backup", true, step("mover", "photo"));
        effect("two-backup", true, step("painter", "photo"), step("mover", "step1"));
        effect("picture", true, step("painter", "photo"));
        effects.get("picture").setKind("image").setFree(true).getRecipe().setFree(List.of(step("sketcher", "photo")));
        when(publisher.offersFree()).thenAnswer(call -> !state.isOffFree());
        photos.add("p1", Verdict.FINE, new Face(25, 35, .3));
        mongo.insert(new User().setCode(USER));
        agree();
    }

    void agree () {
        consent(mongo, photos, publisher).give(USER, 1);
    }

    void withdraw () {
        consent(mongo, photos, publisher).withdraw(USER);
    }

    private static AiModel model (String id, String kind, String endpoint, long cost) {
        return new AiModel().setId(id).setKind(kind).setProvider("fal").setEndpoint(endpoint).setPhotoField("image_url")
                .setTiers(List.of(new AiModel.Tier().setId("small").setCostMicros(cost / 2), new AiModel.Tier().setId("normal").setCostMicros(cost)));
    }

    private static Step step (String model, String image) {
        return new Step().setModel(model).setTier("normal").setPrompt("SECRET-PROMPT {{name}}").setImages(List.of(image));
    }

    private void effect (String id, boolean backup, Step... steps) {
        effects.put(id, new Effect().setId(id).setTitle("Title of " + id).setKind("video").setCredits(200).setForm(List.of(
                new FormPiece().setType("photo").setKey("photo").setSubject("person"),
                new FormPiece().setType("words").setKey("name").setMax(20).setOptional(true),
                new FormPiece().setType("quality").setKey("size").setOptions(List.of(new Option().setId("small").setCredits(140), new Option().setId("standard").setCredits(200)))))
                .setRecipe(new Recipe().setSteps(List.of(steps)).setBackup(backup ? List.of(step("other", "photo")) : List.of()).setTimeLimitSeconds(300)
                        .setVariants(List.of(new Variant().setKey("size").setOption("small").setStep(steps.length).setTier("small")))));
    }

    /** Two more effects with a clip that the user adds, and such a clip. The models take five seconds. */
    void dance (int millis) {
        for (String id : List.of("mover", "other")) {
            models.get(id).setClipField("video_url").getTiers().forEach(tier -> tier.setSeconds(5));
        }
        for (String id : List.of("dance", "dance-backup")) {
            effect(id, id.endsWith("backup"), step("mover", "photo").setClip("moves"));
            Effect effect = effects.get(id).setAdultsOnly(true);
            List<FormPiece> form = new ArrayList<>(effect.getForm());
            form.add(new FormPiece().setType("clip").setKey("moves").setSubject("person").setMax(5));
            effect.setForm(form).getRecipe().getBackup().forEach(step -> step.setClip("moves"));
        }
        photos.addClip("c1", millis);
    }

    /** The video of this effect gets our music. */
    void withMusic (String effect) {
        effects.get(effect).getRecipe().setMusic("ref/music/beat");
        clips.put("ref/music/beat", BEAT);
        files.all.put(BEAT, "a beat".getBytes());
    }

    static final String BEAT = "media/ref/music/beat-x.mp4";

    /** Somebody has to agree before this effect begins. */
    void ask (String effect) {
        List<FormPiece> form = new ArrayList<>(effects.get(effect).getForm());
        form.add(new FormPiece().setType("switch").setKey("agreed").setLabel("This is me, or they agreed").setOptional(false));
        form.add(new FormPiece().setType("switch").setKey("snow").setLabel("Snow"));
        effects.get(effect).setForm(form);
    }

    static StartJobRequest danceRequest (String effect) {
        return request(effect).setPhotos(Map.of("photo", "p1", "moves", "c1"));
    }

    Server server () {
        return new Server("");
    }

    /** With messages when something is finished */
    Server heardServer () {
        return new Server("https://us.test/");
    }

    static StartJobRequest request (String effect) {
        return new StartJobRequest().setId(UUID.randomUUID().toString()).setEffect(effect).setPhotos(Map.of("photo", "p1"))
                .setOptions(Map.of("size", "standard")).setWords(Map.of("name", "SECRET-WORD")).setCredits(200);
    }

    static StartJobRequest freeRequest (String phone) {
        return request("picture").setFree(true).setCredits(0).setDevices(List.of(phone + ".one", phone + ".two"));
    }

    /** A model for own ideas that can do everything: words alone, up to three photos, two shapes, two prices. */
    AiModel dreamer () {
        AiModel model = new AiModel().setId("dreamer").setKind("video").setProvider("fal").setShown(true).setReady(true).setEndpoint(MOVE).setTextEndpoint(DREAM)
                .setPhotoField("image_urls").setMaxPhotos(3).setMaxWords(300)
                .setShapes(List.of(new AiModel.Shape().setId("tall").setLabel("Tall").setSettings(Map.of("aspect_ratio", "9:16")),
                        new AiModel.Shape().setId("wide").setLabel("Wide").setSettings(Map.of("aspect_ratio", "16:9"))))
                .setTiers(List.of(new AiModel.Tier().setId("short").setCredits(140).setCostMicros(100_000).setSettings(Map.of("duration", "5")),
                        new AiModel.Tier().setId("hidden").setCostMicros(400_000)));
        models.put(model.getId(), model);
        return model;
    }

    /** From words alone */
    static StartJobRequest idea (String words) {
        return new StartJobRequest().setId(UUID.randomUUID().toString()).setModel("dreamer").setTier("short").setShape("tall")
                .setWords(Map.of("idea", words)).setCredits(140);
    }

    /** @return the key of the started job */
    static String start (Server server, String effect) {
        StartJobRequest request = effect.startsWith("dance") ? danceRequest(effect) : request(effect);
        server.service.start(USER, request);
        return JobStore.key(USER, request.getId());
    }

    Job job (String id) {
        return mongo.findById(id, Job.class);
    }

    Document raw (String id) {
        return mongo.getCollection("gen_jobs").find(new Document("_id", id)).first();
    }

    void pass (Duration time) {
        clock.now = clock.now.plus(time);
    }

    void pass (int seconds) {
        pass(Duration.ofSeconds(seconds));
    }

    /** One turn after another. When nothing is due the clock jumps to the next moment something happens. */
    Job finish (Server server, String id) {
        return until(server, id, Stage.ENDED);
    }

    Job until (Server server, String id, Stage stage) {
        TreeSet<Instant> heard = new TreeSet<>();
        for (int i = 0; i < 1000; i++) {
            Job job = job(id);
            if (job == null || job.getStage() == stage) {
                return job;
            }
            deliver(server, heard);
            if (!server.worker.turn()) {
                job = job(id);
                Instant next = job.getDue().toInstant();
                if (job.getLeaseUntil() != null && job.getLeaseUntil().toInstant().isAfter(next)) {
                    next = job.getLeaseUntil().toInstant();
                }
                for (FakeEngine.Request request : engine.requests.values()) {
                    boolean isHeard = request.work().callback() != null && !heard.contains(request.ready());
                    if (isHeard && request.ready().isAfter(clock.now) && request.ready().isBefore(next)) {
                        next = request.ready();
                    }
                }
                clock.now = next.isAfter(clock.now) ? next : clock.now;
            }
        }
        throw new AssertionError("job " + id + " does not come to " + stage + ": " + job(id).getStage());
    }

    private void deliver (Server server, TreeSet<Instant> heard) {
        for (FakeEngine.Request request : List.copyOf(engine.requests.values())) {
            if (request.work().callback() != null && engine.isReady(request) && heard.add(request.ready())) {
                tell(server, request.work().callback(), request.id());
            }
        }
    }

    /** What the address in the callback leads to. */
    static void tell (Server server, String callback, String requestId) {
        assertTrue(callback.startsWith("https://us.test/api/v2/callbacks/fal/"), callback);
        String[] parts = callback.split("/");
        server.messages.finished(parts[parts.length - 2], parts[parts.length - 1], requestId);
    }

    /** The promise about money, for a job that is over. */
    void isSettled (Job job) {
        assertTrue(job.getStage() == Stage.ENDED && job.getActive() == null && job.getLeaseUntil() == null, "not ended: " + job.getStage());
        boolean done = job.getOutcome() == Outcome.DONE;
        assertTrue(wallet.holds.isEmpty(), "credits are still set aside");
        assertTrue(wallet.invented == 0, "credits were returned that nobody had set aside");
        assertTrue(wallet.balance(USER).credits() == START - (done ? job.getCredits() : 0), "balance " + wallet.balance(USER).credits() + " after " + job.getOutcome());
        assertTrue(wallet.taken == (done ? job.getCredits() : 0), "taken " + wallet.taken);
        long real = job.getAttempts().stream().mapToLong(Job.Attempt::getCostMicros).sum();
        assertTrue(job.getSpendDay() == null || limit.spent.get(job.getId()) == real, "the day counts " + limit.spent.get(job.getId()) + " instead of " + real);
    }

    /** Everybody else starts again, only the server code and the database stay. */
    void reset () {
        mongo.remove(new org.springframework.data.mongodb.core.query.Query(), Job.class);
        wallet = new FakeWallet();
        limit = new FakeLimit();
        tries = new FakeTries();
        files = new FakeFiles();
        safety = new FakeSafety();
        ideas = new FakeIdeas();
        results = new FakeResults();
        cutter = new FakeCutter();
        music = new FakeMusic();
        engine = new FakeEngine();
        phones = new FakePhones();
        mongo.dropCollection(FreeDay.class);
        mongo.dropCollection("outbox");
        mongo.dropCollection("activities");
        mongo.dropCollection("features");
        mongo.updateMulti(new org.springframework.data.mongodb.core.query.Query(), new Update().unset("freeJob").unset("freeDevice").unset("freeAt").unset("freeRefused"), User.class);
        photos = new FakePhotos();
        photos.add("p1", Verdict.FINE, new Face(25, 35, .3));
        agree();
        state.getOffEffects().clear();
        state.getOffModels().clear();
        state.setOffFree(false).setOffMaking(false);
    }

    void close () {
        mongo.getDb().drop();
        client.close();
    }
}
