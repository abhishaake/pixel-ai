package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.MeJob;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.ContentJson;
import com.av.pixel.content.ContentRules;
import com.av.pixel.content.LiveContent;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.LiveContent.LiveModel;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.credits.SpendLimit.Full;
import com.av.pixel.credits.Tries;
import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engines;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobRules.Answers;
import com.av.pixel.library.ItemPage;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.IdeaCheck;
import com.av.pixel.safety.IdeaCheck.Answer;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** What a user can do with items: start one, look at it, delete it. */
@Service
@Slf4j
public class JobService implements MeJob {

    /** Whoever starts a job also sets its credits aside. If that server stops, a worker does it after this time. */
    private static final Duration FIRST_LEASE = Duration.ofSeconds(30);
    private static final long A_MINUTE = 60_000;

    private final JobStore store;
    private final JobWorker worker;
    private final JobViews views;
    private final UserFiles userFiles;
    private final LiveContent content;
    private final Wallet wallet;
    private final SpendLimit limit;
    private final Tries tries;
    private final PhotoService photos;
    private final SafetyCheck safety;
    private final IdeaCheck ideaCheck;
    private final ResultCheck resultCheck;
    private final Engines engines;
    private final Consent consent;
    private final StoppedUsers stopped;
    private final Codes codes;
    private final int adultAge;
    private final FreePictures free;
    private final AtomicLong missingKeySaid = new AtomicLong();

    public JobService (JobStore store, JobWorker worker, JobViews views, UserFiles userFiles, LiveContent content, Wallet wallet, SpendLimit limit,
                       Tries tries, PhotoService photos, SafetyCheck safety, IdeaCheck ideaCheck, ResultCheck resultCheck, Engines engines,
                       Consent consent, StoppedUsers stopped, Codes codes, @Value("${safety.adult-age:20}") int adultAge, FreePictures free) {
        this.store = store;
        this.worker = worker;
        this.views = views;
        this.userFiles = userFiles;
        this.content = content;
        this.wallet = wallet;
        this.limit = limit;
        this.tries = tries;
        this.photos = photos;
        this.safety = safety;
        this.ideaCheck = ideaCheck;
        this.resultCheck = resultCheck;
        this.engines = engines;
        this.consent = consent;
        this.stopped = stopped;
        this.codes = codes;
        this.adultAge = adultAge;
        this.free = free;
    }

    /** @param isNew false when this wish was sent before */
    public record Started (Map<String, Object> job, boolean isNew) {
    }

    public Started start (String userCode, StartJobRequest request) {
        JobRules.checkId(request.getId());
        String id = JobStore.key(userCode, request.getId());
        String print = fingerprint(request);
        Job known = find(userCode, request.getId());
        if (known != null && known.getOutcome() != Outcome.UNPAID) {
            return repeated(userCode, known, print);
        }
        // What was never paid as a guest stays as it is, and the wish begins under the account
        Job before = store.find(id);
        if (before != null && !print.equals(before.getRequest())) {
            throw different();
        }
        busy(userCode);
        if (content.isMakingOff()) {
            throw later();
        }
        // Only for something new: the answer about an old one can still be fetched, and what runs may finish
        consent.require(userCode);
        stopped.require(userCode);
        Job job = plan(userCode, request).setId(id).setUserCode(userCode).setPhoneId(request.getId()).setRequest(print);
        if (job.isFree()) {
            free.take(job, request.getDevices());
        }
        try {
            if (before == null) {
                store.insert(job);
            } else if (!store.restart(job)) {
                throw new DuplicateKeyException("started at the same moment");
            }
        } catch (DuplicateKeyException e) {
            // A double tap, or another item that started at the same moment
            Job same = store.find(id);
            if (same != null && same.getOutcome() != Outcome.UNPAID) {
                return repeated(userCode, same, print);
            }
            if (job.isFree()) {
                free.settled(job);
            }
            busy(userCode);
            throw later();
        }
        worker.run(job);
        return new Started(views.of(paid(userCode, store.find(id))), true);
    }

    /** Everything that can say no, before anything is written or taken. */
    private Job plan (String userCode, StartJobRequest request) {
        if (tries.reached(userCode)) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "Too many items did not work today. Please try again tomorrow.");
        }
        if ((request.getEffect() == null) == (request.getModel() == null) || request.getCredits() == null) {
            throw JobRules.form();
        }
        return request.getModel() == null ? planEffect(userCode, request) : planIdea(userCode, request);
    }

    private Job planEffect (String userCode, StartJobRequest request) {
        LiveEffect live = content.effect(request.getEffect()).orElseThrow(JobService::off);
        Effect effect = live.effect();
        Answers answers = JobRules.read(effect, request);
        Job job = JobRules.plan(live, answers).setAgreed(JobRules.agreed(effect, store.now()));
        checkPrice(userCode, request, job, live, answers);
        checkWords(answers);
        begin(job);
        checkPhotos(userCode, effect, job);
        return job;
    }

    void checkPhotos (String userCode, Effect effect, Job job) {
        Map<String, Photo> people = new LinkedHashMap<>();
        for (FormPiece piece : effect.getForm()) {
            if (!job.getPhotos().containsKey(piece.getKey())) {
                continue;
            }
            boolean isClip = ContentRules.CLIP.equals(piece.getType());
            // Whoever is in a clip was looked at when it came. Here it would be decided in another way
            Photo photo = checkPhoto(userCode, piece.getKey(), job, isClip, findings -> isClip ? findings.verdict() == Verdict.REFUSED ? "unsafe" : null
                    : JobRules.photoProblem(effect, piece, findings, adultAge));
            if (!isClip && "person".equals(piece.getSubject())) {
                people.put(piece.getKey(), photo);
            }
        }
        if (JobRules.has(effect.getChecks(), ContentRules.NOT_FAMOUS)) {
            // Last, because each question costs money
            people.forEach((key, photo) -> checkPeople(key, photo));
        }
    }

    private void checkPeople (String key, Photo photo) {
        switch (photos.people(photo)) {
            case FINE -> {
            }
            case REFUSED -> throw photo(key, "known", "This looks like a well-known person. You can only use yourself or somebody who agreed. The check can be wrong.");
            case UNKNOWN -> throw later();
        }
    }

    private Job planIdea (String userCode, StartJobRequest request) {
        LiveModel live = content.model(request.getModel()).orElseThrow(JobService::off);
        Tier tier = live.model().tier(request.getTier());
        if (tier == null || tier.getCredits() == null) {
            throw off();
        }
        Answers answers = JobRules.read(live.model(), request);
        Job job = JobRules.plan(live, tier, answers, request.getShape());
        checkPrice(userCode, request, job, null, answers);
        checkIdea(userCode, answers.words().get(JobRules.IDEA));
        begin(job);
        answers.photos().keySet().forEach(key -> checkPhoto(userCode, key, job, false, findings -> JobRules.photoProblem(findings, adultAge)));
        return job;
    }

    /** Whether it can be made at all, for the price the app showed. @param live null for an own idea, which is never free */
    private void checkPrice (String userCode, StartJobRequest request, Job job, LiveEffect live, Answers answers) {
        if (job.getCredits() <= 0) {
            log.error("[CRITICAL] {} has no price", job.what());
            throw off();
        }
        if (Boolean.TRUE.equals(request.getFree())) {
            if (request.getCredits() != 0) {
                throw JobRules.form();
            }
            if (live == null || live.free().isEmpty()) {
                throw JobRules.price(job.getCredits());
            }
            JobRules.makeFree(job, live, answers);
        } else if (job.getCredits() != request.getCredits()) {
            throw JobRules.price(job.getCredits());
        }
        if ("video".equals(job.getKind()) && !resultCheck.canCheckVideos() || !hasEngines(job)) {
            throw later();
        }
        Full full = limit.full(userCode, JobSteps.cost(job));
        if (full == Full.USER) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "That's all for today. Please come back tomorrow.");
        }
        if (full != null) {
            throw later();
        }
    }

    void begin (Job job) {
        job.setCreated(store.now()).setStage(Stage.HOLDING).setActive(true).setDue(store.now()).setLeaseUntil(store.in(FIRST_LEASE)).setTurn(1).setTries(1);
    }

    private boolean hasEngines (Job job) {
        boolean all = JobRules.models(job, job.getPath() == Path.BACKUP ? job.getBackup() : job.getNormal()).stream().allMatch(model -> {
            Engine engine = engines.of(model.getProvider());
            return engine != null && engine.isOn();
        });
        long now = store.now().getTime();
        long before = missingKeySaid.get();
        if (!all && now - before >= A_MINUTE && missingKeySaid.compareAndSet(before, now)) {
            log.error("[CRITICAL] This server has no key for an AI company that {} needs. Nobody can make it", job.what());
        }
        return all;
    }

    void checkWords (Answers answers) {
        answers.words().forEach((key, text) -> {
            if (text.isEmpty()) {
                return;
            }
            Verdict verdict = safety.words(text);
            if (verdict == Verdict.REFUSED) {
                throw JobRules.words(key);
            }
            if (verdict != Verdict.FINE) {
                throw later();
            }
        });
    }

    private void checkIdea (String userCode, String idea) {
        if (IdeaCheck.isTooLong(idea)) {
            throw JobRules.form();
        }
        if (!tries.idea(userCode)) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "That's all for today. Please come back tomorrow.");
        }
        Answer answer = ideaCheck.look(idea);
        if (answer != Answer.FINE) {
            throw answer == Answer.UNKNOWN ? later() : JobRules.idea(answer);
        }
    }

    /** @param rule says what is wrong with it, or null */
    private Photo checkPhoto (String userCode, String key, Job job, boolean isClip, Function<PhotoFindings, String> rule) {
        Photo photo = photos.use(userCode, job.getPhotos().get(key), JobSteps.keepPhotos(job));
        if (photo != null && photo.ofClip() != isClip) {
            // A photo in the place of a clip, or the other way round
            throw JobRules.form();
        }
        if (photo != null && (photo.getFindings() == null || photo.getFindings().verdict() == Verdict.UNKNOWN)) {
            throw later();
        }
        String problem = photo == null ? "unreadable" : rule.apply(photo.getFindings());
        if (problem != null) {
            throw photo(key, problem, switch (problem) {
                case "unsafe" -> isClip ? "We can't use this video. Please choose another one." : "We can't use this photo. Please choose another one.";
                case "face" -> "This effect needs a photo with a clear face.";
                case "faces" -> "We can see more than one face. Choose a photo of one person.";
                case "person" -> "This effect is for pets and things. Choose a photo without people.";
                case "adult" -> job.getModel() == null ? "This effect is only for photos of adults." : "You can only use photos of adults here.";
                default -> "We can't open this " + (isClip ? "video" : "photo") + " any more. Please choose it again.";
            });
        }
        job.setWithFace(job.isWithFace() || photo.getFindings().faces() != null && !photo.getFindings().faces().isEmpty());
        return photo;
    }

    private static Refusal photo (String key, String reason, String text) {
        return new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "photo", text).with("key", key).with("reason", reason);
    }

    private Started repeated (String userCode, Job job, String print) {
        if (!print.equals(job.getRequest())) {
            throw different();
        }
        return new Started(views.of(paid(userCode, held(job))), false);
    }

    /** The other request of a double tap sets the credits aside just now. Its answer is ours too. */
    private Job held (Job job) {
        Job now = job;
        for (int i = 0; i < 40 && now.getStage() == Stage.HOLDING; i++) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return now;
            }
            now = store.find(job.getId());
        }
        return now;
    }

    private Job paid (String userCode, Job job) {
        if (job.getOutcome() != Outcome.UNPAID) {
            return job;
        }
        if (job.isFree()) {
            // The free picture was used in between. Sent again, it is refused with the normal price.
            throw later();
        }
        Balance balance = wallet.balance(userCode);
        throw new Refusal(HttpStatus.PAYMENT_REQUIRED, "credits", "You need more credits for this.")
                .with("needs", job.getCredits()).with("credits", balance.credits());
    }

    private void busy (String userCode) {
        Job active = store.active(userCode);
        if (active != null) {
            throw new Refusal(HttpStatus.CONFLICT, "busy", "Something is still being made. You can start the next one after it.")
                    .with("job", views.of(active));
        }
    }

    /** One page of the Library. @param kind video, image or null for both */
    public ItemPage list (String userCode, String kind, String before) {
        ItemPage.checkKind(kind);
        List<Job> jobs = store.page(codes.of(userCode), kind, JobCursor.read(before), ItemPage.SIZE + 1);
        List<Job> page = jobs.subList(0, Math.min(ItemPage.SIZE, jobs.size()));
        return new ItemPage(page.stream().map(views::inList).toList(), jobs.size() > page.size() ? JobCursor.of(page.getLast()).text() : null);
    }

    /** Throws when this user has no such item. */
    public void require (String userCode, String phoneId) {
        Job job = find(userCode, phoneId);
        if (job == null || job.getDeleted() != null) {
            throw Refusal.missing();
        }
    }

    /** @return the item, or null when it has ended. Throws when this user has no such item. */
    public Job running (String userCode, String phoneId) {
        Job job = find(userCode, phoneId);
        if (job == null || job.getDeleted() != null || job.getOutcome() == Outcome.UNPAID) {
            throw Refusal.missing();
        }
        return job.getStage() == Stage.ENDED ? null : job;
    }

    public Map<String, Object> read (String userCode, String phoneId) {
        return views.of(mine(userCode, phoneId));
    }

    public void seen (String userCode, String phoneId) {
        store.seen(mine(userCode, phoneId).getId());
    }

    public void delete (String userCode, String phoneId) {
        Job job = find(userCode, phoneId);
        if (job == null || job.getOutcome() == Outcome.UNPAID) {
            throw Refusal.missing();
        }
        userFiles.delete(job);
    }

    /** Without the user part, because that is where it is put in. */
    @Override
    public Object current (String userCode) {
        Job job = store.active(userCode);
        if (job == null) {
            job = store.unseen(codes.of(userCode));
        }
        return job == null ? null : views.of(job);
    }

    /** What our team sees of an item that somebody wrote to us about. */
    public record About (String title, String effect, Outcome outcome, String reason, int credits, Date at) {
    }

    /** @return null when it is not there any more */
    public About about (String userCode, String phoneId) {
        Job job = find(userCode, phoneId);
        return job == null || job.getDeleted() != null ? null
                : new About(job.getTitle(), job.getEffect(), job.getOutcome(), job.whyNot(), job.getCredits(), job.getCreated());
    }

    private Job mine (String userCode, String phoneId) {
        Job job = find(userCode, phoneId);
        if (job == null || job.getDeleted() != null) {
            throw Refusal.missing();
        }
        return paid(userCode, job);
    }

    /** Also what somebody started as a guest and then signed in. What was never paid comes last. */
    private Job find (String userCode, String phoneId) {
        return codes.of(userCode).stream().map(code -> store.find(JobStore.key(code, phoneId))).filter(Objects::nonNull)
                .min(Comparator.comparing(job -> job.getOutcome() == Outcome.UNPAID)).orElse(null);
    }

    private static String fingerprint (StartJobRequest request) {
        Map<String, Object> parts = new LinkedHashMap<>();
        parts.put("photos", request.getPhotos());
        parts.put("options", request.getOptions());
        parts.put("words", request.getWords());
        parts.put("switches", request.getSwitches());
        parts.values().removeIf(part -> part == null || ((Map<?, ?>) part).isEmpty());
        List<Object> all = new ArrayList<>(Arrays.asList(request.getEffect(), request.getCredits(), Boolean.TRUE.equals(request.getFree()), parts));
        if (request.getModel() != null) {
            all.addAll(Arrays.asList(request.getModel(), request.getTier(), request.getShape()));
        }
        return ContentJson.fingerprint(all);
    }

    private static Refusal off () {
        return new Refusal(HttpStatus.CONFLICT, "off", "This is not available right now. Please choose something else.");
    }

    private static Refusal different () {
        return new Refusal(HttpStatus.CONFLICT, "different", "This item was already started in another way. Please try again.");
    }

    private static Refusal later () {
        return JobRules.later();
    }
}
