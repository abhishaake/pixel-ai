package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentRules;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.credits.Tries;
import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Held;
import com.av.pixel.credits.Wallet.Settled;
import com.av.pixel.engines.DownloadFailed;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engine.Cancelled;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.NotSent;
import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engine.Work;
import com.av.pixel.engines.Engines;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.health.Quiet;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Notices;
import com.av.pixel.photos.ClipCutter;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Music;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.safety.ResultCheck.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * What happens to a job, one stage per turn. A turn can stop at any line, also in the middle of a call to somebody else,
 * and the next one goes on from what is in the database. So everything here is safe to repeat, or is written down
 * before it is done.
 */
@Component
@Slf4j
public class JobSteps {

    /** Everything has ended by then, and the credits are taken or back. */
    public static final Duration WHOLE_JOB = Duration.ofMinutes(30);
    /** After that we no longer hope for a message about work that was perhaps taken. */
    static final Duration WAIT_FOR_MESSAGE = Duration.ofMinutes(2);
    /** Over its time limit, and nobody can say whether work was cancelled or is finished: so long we go on asking. */
    static final Duration WAIT_FOR_CANCEL = Duration.ofMinutes(3);
    /** A company may open a photo for this long. */
    private static final Duration LINK = Duration.ofHours(1);

    static final int MOST_TRIES = 5;
    private static final int[] PAUSES = {2, 10, 30, 60};
    /** With the pauses above this is 20 minutes. */
    static final int MOST_UNKNOWN = 23;
    /** After so many looks a file that cannot be opened counts as broken. */
    static final int MOST_BAD_LOOKS = 3;
    /** The video is ready and good, so it does not wait longer for its music. That is about eight minutes. */
    static final int MOST_WAITS_FOR_MUSIC = 10;
    /** A finished file is paid for. After so many tries, about 100 seconds, the owner hears that it has no place. It goes on up to MOST_UNKNOWN */
    static final int TRIES_BEFORE_ALARM = 5;
    /** The AI company has finished, and its file is not yet safe with us, or not yet given to the user */
    private static final Set<Stage> FINISHED = Set.of(Stage.COLLECTING, Stage.CHECKING, Stage.STORING);
    /** A server cuts so many clips at once, because each is in memory. Many more jobs than that are sent at the same time */
    private static final int CUTS_AT_ONCE = 2;
    private static final Duration WAIT_FOR_CUT = Duration.ofSeconds(30);
    /** Codes of an engine when it said that it finished and then gave us nothing to use */
    private static final Set<String> NO_FILE = Set.of("no-file", "answer-size");
    /** In {@code tries} each answer "could not look" counts this much, so that crashes are still counted apart. */
    private static final int UNKNOWN = 100;

    private static final int LARGEST_VIDEO = 100 * 1024 * 1024;
    private static final int LARGEST_IMAGE = 40 * 1024 * 1024;

    /** So many milliseconds more are not worth another file */
    private static final int JUST_LONGER = 100;

    /** What a tier says when its pictures have no background */
    private static final String TRANSPARENT = "transparent";

    static final String LATER = "later";
    static final String RESULT = "result";

    private final JobStore store;
    private final Wallet wallet;
    private final SpendLimit limit;
    private final Tries tries;
    private final PrivateFiles files;
    private final PhotoService photos;
    private final ClipCutter cutter;
    private final ResultCheck resultCheck;
    private final Music music;
    private final Engines engines;
    private final ContentPublisher content;
    private final Consent consent;
    private final Codes codes;
    private final String callbackUrl;
    private final int pollSeconds;
    private final FreePictures free;
    private final Notices notices;
    private final Quiet quiet = new Quiet();
    private final Semaphore cuts = new Semaphore(CUTS_AT_ONCE, true);

    public JobSteps (JobStore store, Wallet wallet, SpendLimit limit, Tries tries, PrivateFiles files, PhotoService photos, ClipCutter cutter,
                     ResultCheck resultCheck, Music music, Engines engines, ContentPublisher content, Consent consent, Codes codes,
                     @Value("${jobs.callback-url:}") String callbackUrl, @Value("${jobs.poll-seconds:5}") int pollSeconds, FreePictures free,
                     Notices notices) {
        this.store = store;
        this.wallet = wallet;
        this.limit = limit;
        this.tries = tries;
        this.files = files;
        this.photos = photos;
        this.cutter = cutter;
        this.resultCheck = resultCheck;
        this.music = music;
        this.engines = engines;
        this.content = content;
        this.consent = consent;
        this.codes = codes;
        this.callbackUrl = callbackUrl.strip().replaceAll("/+$", "");
        this.pollSeconds = Math.max(1, pollSeconds);
        this.free = free;
        this.notices = notices;
    }

    /** One turn. The job must have been claimed. */
    void turn (Job job) {
        switch (job.getStage()) {
            // Until we know whether the credits are set aside nothing else may happen, not even the end
            case HOLDING -> hold(job);
            case ENDING -> settle(job);
            case ENDED -> {
            }
            default -> work(job);
        }
    }

    /** After an error. A turn that lost its job changes nothing any more. */
    void failed (Job job, Throwable problem) {
        if (FINISHED.contains(job.getStage()) && isAway(problem)) {
            waitForStorage(job);
            return;
        }
        int count = job.getTries() % UNKNOWN;
        boolean settling = job.getStage() == Stage.HOLDING || job.getStage() == Stage.ENDING;
        if (settling && count == MOST_TRIES) {
            log.error("[CRITICAL] The credits of job {} could not be settled in {} tries. It goes on trying", job.getId(), count);
        }
        store.release(job, !settling && count >= MOST_TRIES ? store.now() : pause(job, count));
    }

    /** The storage or the company's file server cannot be used at the moment. An error of our own code is something else: it stays. */
    private static boolean isAway (Throwable problem) {
        return problem instanceof DownloadFailed || problem instanceof SdkException || problem instanceof UncheckedIOException;
    }

    /**
     * As when a checker is away, it tries for 20 minutes instead of five times: the video is made and paid for. The company
     * keeps its file for an hour, and every job ends after 30 minutes, so the file is still there at the last try.
     */
    private void waitForStorage (Job job) {
        int unknown = job.getTries() / UNKNOWN + 1;
        if (unknown >= MOST_UNKNOWN) {
            log.error("[CRITICAL] The finished file of job {} could not be fetched or stored for 20 minutes", job.getId());
            finish(job, new Update(), Outcome.FAILED, LATER);
            return;
        }
        if (unknown == TRIES_BEFORE_ALARM) {
            alarm("storage", "Finished files cannot be fetched or stored, for example that of job {}, stage {}. It goes on trying for 20 minutes",
                    job.getId(), job.getStage());
        }
        store.again(job, new Update(), job.getStage(), unknown * UNKNOWN, pause(job, unknown));
    }

    /** For what hits many jobs at once: the owner gets one line, and the log all of them. */
    private void alarm (String fault, String line, Object... values) {
        if (quiet.isTime(fault)) {
            log.error("[CRITICAL] " + line, values);
        } else {
            log.warn(line, values);
        }
    }

    private void work (Job job) {
        if (!store.now().before(end(job))) {
            log.warn("Job {} did not end in time, stage {}", job.getId(), job.getStage());
            finish(job, new Update(), Outcome.FAILED, LATER);
        } else if (job.getTries() % UNKNOWN > MOST_TRIES) {
            log.error("[CRITICAL] Job {} failed {} times in stage {}", job.getId(), MOST_TRIES, job.getStage());
            finish(job, new Update(), Outcome.FAILED, LATER);
        } else {
            switch (job.getStage()) {
                case READY -> send(job);
                case SENDING, WAITING -> look(job);
                case COLLECTING -> collect(job);
                case CHECKING -> check(job);
                default -> keepResult(job);
            }
        }
    }

    private void hold (Job job) {
        // Asked after the job was written, and a join looks for jobs after it closed the guest. So one of the two sees the other
        if (!codes.isOpen(job.getUserCode())) {
            // Only what an earlier turn set aside. The wallet knows that a job in this stage may have nothing
            if (job.isFree()) {
                free.settled(job);
            } else {
                wallet.giveBack(job.getUserCode(), job.getId(), job.getCredits());
            }
            end(job, new Update().set("outcome", Outcome.UNPAID));
            return;
        }
        if (job.isFree()) {
            if (free.hold(job)) {
                store.next(job, new Update(), Stage.READY, store.now());
            } else {
                free.settled(job);
                end(job, new Update().set("outcome", Outcome.UNPAID));
            }
            return;
        }
        Held held = wallet.hold(job.getUserCode(), job.getId(), job.getCredits());
        switch (held) {
            case HELD -> store.next(job, new Update(), Stage.READY, store.now());
            case TOO_FEW -> end(job, new Update().set("outcome", Outcome.UNPAID));
            case SETTLED_BEFORE -> {
                log.error("[CRITICAL] The credits of job {} were settled before it began", job.getId());
                store.decide(job, new Update(), Outcome.FAILED, LATER);
            }
        }
    }

    private void send (Job job) {
        if (attempts(job).stream().anyMatch(JobSteps::isOpen)) {
            // Work that seemed lost was found again, so nothing needs to be paid twice
            store.next(job, new Update(), Stage.WAITING, store.now());
            return;
        }
        ContentState state = content.state();
        if (state.getOffEffects().contains(job.getEffect())) {
            finish(job, new Update(), Outcome.FAILED, LATER);
            return;
        }
        List<Step> steps = steps(job);
        if (steps.subList(job.getStep(), steps.size()).stream().anyMatch(step -> state.getOffModels().contains(step.getModel()))) {
            backup(job, new Update(), LATER);
            return;
        }
        Step step = steps.get(job.getStep());
        AiModel model = job.getModels().get(step.getModel());
        Engine engine = engine(model);
        if (engine == null || !engine.isOn()) {
            log.error("[CRITICAL] No key for the AI company that job {} needs", job.getId());
            backup(job, new Update(), LATER);
            return;
        }
        Map<String, String> pictures = pictures(job, step);
        if (pictures == null) {
            log.warn("A photo of job {} is gone", job.getId());
            finish(job, new Update(), Outcome.FAILED, LATER);
            return;
        }
        String clip;
        try {
            clip = step.getClip() == null ? null : clipFile(job, step, model);
        } catch (Busy e) {
            busy(job);
            return;
        }
        if (step.getClip() != null && clip == null) {
            finish(job, new Update(), Outcome.FAILED, LATER);
            return;
        }
        JobInput input = JobInput.of(step, model, pictures::get, name -> files.forEngine(clip, FileType.MP4.type(), LINK));

        // The whole job once: a job that has begun is not stopped half way because the day became expensive
        String day = job.getSpendDay();
        if (day == null) {
            day = limit.reserve(job.getId(), job.getUserCode(), cost(job)).day();
            if (day == null) {
                finish(job, new Update(), Outcome.FAILED, LATER);
                return;
            }
        }
        Attempt attempt = new Attempt().setPath(job.getPath()).setStep(job.getStep()).setNumber(job.getAttempts().size() + 1)
                .setSecret(UserTokenHelper.generateToken()).setState(Attempt.State.SENDING).setCostMicros(cost(job, step)).setSentAt(store.now());
        // Written down before the call, so nobody sends it again without knowing about this one
        store.keep(job, new Update().push("attempts", attempt).set("spendDay", day).set("stage", Stage.SENDING));
        job.getAttempts().add(attempt);
        job.setStage(Stage.SENDING).setSpendDay(day);
        String callback = callbackUrl.isEmpty() ? null : JobMessages.address(callbackUrl, model.getProvider(), job.getId(), attempt.getSecret());
        Sent sent;
        try {
            sent = engine.send(new Work(input.endpoint(), input.input(), callback, Duration.ofSeconds(job.getLimitSeconds())));
        } catch (NotSent e) {
            notSent(job, attempt, e);
            return;
        }
        store.sent(job.getId(), attempt.getSecret(), sent);
        store.next(job, new Update(), Stage.WAITING, soon(job, Duration.ofSeconds(pollSeconds)));
    }

    /** This server has no place to cut a clip just now. As when a checker is away, it tries for 20 minutes. */
    private void busy (Job job) {
        int unknown = job.getTries() / UNKNOWN + 1;
        if (unknown >= MOST_UNKNOWN) {
            log.error("[CRITICAL] The clip of job {} could not be cut for 20 minutes", job.getId());
            finish(job, new Update(), Outcome.FAILED, LATER);
        } else {
            store.again(job, new Update(), Stage.READY, unknown * UNKNOWN, pause(job, unknown));
        }
    }

    private void notSent (Job job, Attempt attempt, NotSent e) {
        switch (e.why()) {
            case UNKNOWN -> waitForMessage(job, new Update(), attempt);
            case REFUSED -> finish(job, close(job, new Update(), attempt, e.getMessage(), true), Outcome.REFUSED, RESULT);
            case ACCOUNT -> {
                log.error("[CRITICAL] The AI company does not accept our key or balance: {}", e.getMessage());
                finish(job, close(job, new Update(), attempt, e.getMessage(), false), Outcome.FAILED, LATER);
            }
            case NEVER -> {
                log.error("[CRITICAL] The AI company does not take what we send for {}: {}", job.what(), e.getMessage());
                backup(job, close(job, new Update(), attempt, e.getMessage(), false), null);
            }
            case TRY_AGAIN -> {
                Update change = close(job, new Update(), attempt, e.getMessage(), false);
                int count = job.getTries() % UNKNOWN;
                if (count >= MOST_TRIES) {
                    log.error("[CRITICAL] The AI company took nothing in {} tries: {}", MOST_TRIES, e.getMessage());
                    backup(job, change, LATER);
                } else {
                    store.again(job, change, Stage.READY, job.getTries(), pause(job, count));
                }
            }
        }
    }

    /**
     * Looks at everything that was sent for this step. Usually that is one attempt. It is two after an answer that got
     * lost, and then the first that is finished counts.
     */
    private void look (Job job) {
        Update change = new Update();
        Attempt unsure = null;
        boolean isOpen = false;
        boolean isBroken = false;
        List<Attempt> mine = attempts(job);
        for (Attempt attempt : mine) {
            if (attempt.getState() == Attempt.State.FAILED) {
                continue;
            }
            if (attempt.getState() == Attempt.State.FINISHED) {
                store.next(job, change, Stage.COLLECTING, store.now());
                return;
            }
            if (attempt.getSent() == null) {
                if (attempt.getState() == Attempt.State.SENDING && store.now().before(plus(attempt.getSentAt(), WAIT_FOR_MESSAGE))) {
                    unsure = attempt;
                } else {
                    set(job, change, attempt, "state", Attempt.State.LOST);
                }
                continue;
            }
            if (mine.size() > 1) {
                store.renew(job);
            }
            Look look = lookAt(job, attempt);
            switch (look.state()) {
                case WAITING -> isOpen = true;
                case FINISHED -> {
                    set(job, change, attempt, "state", Attempt.State.FINISHED);
                    set(job, change, attempt, "file", look.file());
                    attempt.setState(Attempt.State.FINISHED);
                    store.next(job, change, Stage.COLLECTING, store.now());
                    cancelOpen(job);
                    return;
                }
                case REFUSED -> {
                    finish(job, close(job, change, attempt, look.code(), look.paid()), Outcome.REFUSED, RESULT);
                    return;
                }
                case BROKEN, GONE -> {
                    close(job, change, attempt, look.code(), look.paid());
                    if (NO_FILE.contains(look.code())) {
                        alarm("no-file", "The AI company says that it finished job {}, but we find no file in its answer: {}", job.getId(), look.code());
                    } else {
                        log.warn("Job {} step {} did not work: {}", job.getId(), job.getStep() + 1, look.code());
                    }
                    isBroken = true;
                }
            }
        }
        if (isOpen) {
            store.next(job, change, Stage.WAITING, soon(job, Duration.ofSeconds(pollSeconds)));
        } else if (unsure != null) {
            waitForMessage(job, change, unsure);
        } else if (!isBroken && mine.stream().filter(JobSteps::mayHaveArrived).count() == 1) {
            log.warn("Nobody knows whether step {} of job {} was taken. It is sent once more", job.getStep() + 1, job.getId());
            store.next(job, change, Stage.READY, store.now());
        } else {
            if (!isBroken) {
                alarm("no-answer", "The AI company gave no answer that we understand to what was sent for job {}, two times", job.getId());
            }
            backup(job, change, isBroken ? null : LATER);
        }
    }

    /** Asks first and only then looks at the clock: it can have finished while nobody was looking. */
    private Look lookAt (Job job, Attempt attempt) {
        AiModel model = job.getModels().get(steps(job).get(job.getStep()).getModel());
        Engine engine = engine(model);
        Look look = engine.look(attempt.getSent(), model.getResultField());
        if (look.state() != Engine.State.WAITING || store.now().before(plus(attempt.getSentAt(), Duration.ofSeconds(job.getLimitSeconds())))) {
            return look;
        }
        store.renew(job);
        Cancelled cancelled = engine.cancel(attempt.getSent());
        if (cancelled == Cancelled.TOO_LATE) {
            return engine.look(attempt.getSent(), model.getResultField());
        }
        Duration longest = Duration.ofSeconds(job.getLimitSeconds()).plus(WAIT_FOR_CANCEL);
        if (cancelled == Cancelled.UNKNOWN && store.now().before(plus(attempt.getSentAt(), longest))) {
            // It may be finished, and then we have paid for it
            return look;
        }
        if (look.code() != null) {
            alarm("no-look", "The AI company gives no answer that we understand about work it took, for example job {}: {}", job.getId(), look.code());
        }
        return new Look(Engine.State.BROKEN, null, "time-limit", true);
    }

    private void waitForMessage (Job job, Update change, Attempt attempt) {
        store.next(job, change, Stage.SENDING, earlier(plus(attempt.getSentAt(), WAIT_FOR_MESSAGE), end(job)));
        store.wakeIfFound(job.getId(), attempt.getSecret());
    }

    /** The company keeps the file only for a short time, so it is copied before anything else happens with it. */
    private void collect (Job job) {
        Attempt attempt = finished(job);
        AiModel model = job.getModels().get(steps(job).get(job.getStep()).getModel());
        byte[] body;
        try {
            body = engine(model).download(attempt.getFile(), "video".equals(model.getKind()) ? LARGEST_VIDEO : LARGEST_IMAGE);
        } catch (DownloadFailed e) {
            if (e.isWorthTryingAgain()) {
                throw e;
            }
            log.error("[CRITICAL] The finished file of job {} cannot be copied: {}", job.getId(), e.getMessage());
            backup(job, close(job, new Update(), attempt, e.getMessage(), true), LATER);
            return;
        }
        FileType type = FileType.of(body);
        if (type == null) {
            alarm("file-type", "The AI company gave a file for job {} step {} that is no picture or video we know", job.getId(), job.getStep() + 1);
            backup(job, close(job, new Update(), attempt, "file-type", true), null);
            return;
        }
        // The names are saved before the files, so a file can never be there without anybody knowing it
        String key = job.getMade().get(made(job.getStep()));
        Update names = new Update();
        if (key == null) {
            key = name("mk", type.ending());
            names.set("made." + made(job.getStep()), key);
        }
        if (isLast(job) && job.getPosterKey() == null) {
            names.set("posterKey", name("re", ".jpg"));
        }
        store.keep(job, names);
        files.put(key, body, type.type());
        store.next(job, new Update(), Stage.CHECKING, store.now());
    }

    private void check (Job job) {
        String key = job.getMade().get(made(job.getStep()));
        Step step = steps(job).get(job.getStep());
        AiModel model = job.getModels().get(step.getModel());
        Result result = resultCheck.check(read(key), model.getKind(), isAboutNobody(job) || JobRules.has(job.getChecks(), ContentRules.NOT_FAMOUS),
                JobRules.has(job.getChecks(), ContentRules.STRICT), TRANSPARENT.equals(model.tier(step.getTier()).getSettings().get("background")));
        switch (result.verdict()) {
            case UNKNOWN -> {
                int unknown = job.getTries() / UNKNOWN + 1;
                int bad = job.getBadLooks() + (result.isBroken() ? 1 : 0);
                if (bad >= MOST_BAD_LOOKS) {
                    log.error("Job {} step {} gave a file that cannot be used", job.getId(), job.getStep() + 1);
                    backup(job, close(job, new Update(), finished(job), "file-broken", true), null);
                } else if (unknown >= MOST_UNKNOWN) {
                    log.error("[CRITICAL] The result of job {} could not be checked for 20 minutes", job.getId());
                    finish(job, new Update(), Outcome.FAILED, LATER);
                } else {
                    store.again(job, new Update().set("badLooks", bad), Stage.CHECKING, unknown * UNKNOWN, pause(job, unknown));
                }
            }
            case REFUSED -> finish(job, new Update(), Outcome.REFUSED, RESULT);
            case FINE -> {
                if (!isLast(job)) {
                    store.next(job, new Update().set("step", job.getStep() + 1), Stage.READY, store.now());
                    return;
                }
                if (result.poster() != null) {
                    store.renew(job);
                    files.put(job.getPosterKey(), result.poster(), "image/jpeg");
                }
                String ending = key.substring(key.lastIndexOf('.'));
                store.next(job, new Update().set("resultKey", name("re", ending)).set("resultType", FileType.ending(ending).type())
                        .set("width", result.width()).set("height", result.height()).set("millis", result.millis()), Stage.STORING, store.now());
            }
        }
    }

    /** Nobody gave us a photo of the people in it, so they must be nobody we know. A photo of a wall changes nothing. */
    private static boolean isAboutNobody (Job job) {
        return job.getModel() != null && !job.isWithFace();
    }

    private void keepResult (Job job) {
        // This one stays as it came, so another try gives the same
        byte[] body = read(job.getMade().get(made(job.getStep())));
        if (job.getMusic() != null) {
            try {
                body = withMusic(job, body);
            } catch (Busy e) {
                int waits = job.getMusicWaits() + 1;
                Date next = pause(job, waits);
                if (waits < MOST_WAITS_FOR_MUSIC && next.before(end(job))) {
                    // What was counted for the storage stays. Only this try was none
                    store.again(job, new Update().set("musicWaits", waits), Stage.STORING, job.getTries() / UNKNOWN * UNKNOWN, next);
                    return;
                }
                log.error("[CRITICAL] This server was too busy to add the music to job {}. The video is given without it", job.getId());
            }
        }
        store.renew(job);
        files.put(job.getResultKey(), body, job.getResultType());
        finish(job, new Update(), Outcome.DONE, null);
    }

    /** @return the video as it is when the music cannot be added: it is good, and the user should not lose it for that */
    private byte[] withMusic (Job job, byte[] video) {
        store.renew(job);
        byte[] sound = files.get(job.getMusic());
        byte[] both = sound == null || job.getMillis() == null ? null : music.under(video, sound, job.getMillis());
        if (both == null) {
            log.error("[CRITICAL] The music of job {} {}. The video is given without it", job.getId(), sound == null ? "is gone" : "cannot be added");
        }
        return both == null ? video : both;
    }

    /** The outcome is decided. Every line may run again. */
    private void settle (Job job) {
        boolean isDone = job.getOutcome() == Outcome.DONE;
        long micros = paid(job);
        if (job.isFree()) {
            free.settled(job);
        } else if (isDone) {
            if (wallet.take(job.getUserCode(), job.getId()) == Settled.NOT_FOUND) {
                log.error("[CRITICAL] The credits set aside for job {} were gone when it was delivered", job.getId());
            }
        } else {
            wallet.giveBack(job.getUserCode(), job.getId(), job.getCredits());
        }
        // Also without a day: a server can stop between counting the job and writing that down
        limit.correct(job.getId(), job.getSpendDay(), micros);
        if (!isDone && job.getAttempts().stream().anyMatch(JobSteps::mayHaveArrived)) {
            tries.ended(job.getUserCode(), job.getId(), job.getOutcome() == Outcome.REFUSED, micros);
        }
        // In the same write as the end, so a server that stops here cannot lose the message. Nobody waits for a test of an effect
        boolean tells = !EffectTests.USER.equals(job.getUserCode()) && notices.tellsJobs();
        end(job, tells ? new Update().set("tell", true) : new Update());
        if (tells) {
            notices.wake();
        }
    }

    /** When the permission is taken back, the job that runs keeps its photos until here. */
    private void end (Job job, Update change) {
        boolean mayKeep = consent.has(job.getUserCode());
        if (!mayKeep) {
            photos.delete(job.getUserCode(), job.getPhotos().values());
        }
        store.end(job, change);
        if (mayKeep && !consent.has(job.getUserCode())) {
            // Taken back at this very moment, while the job still counted as running
            photos.delete(job.getUserCode(), job.getPhotos().values());
        }
    }

    private static Attempt finished (Job job) {
        return attempts(job).stream().filter(attempt -> attempt.getState() == Attempt.State.FINISHED).findFirst().orElseThrow();
    }

    private static boolean isOpen (Attempt attempt) {
        return attempt.getSent() != null && attempt.getState() != Attempt.State.FINISHED && attempt.getState() != Attempt.State.FAILED;
    }

    /** Then it can cost money, whatever came of it. */
    private static boolean mayHaveArrived (Attempt attempt) {
        return attempt.getSent() != null || attempt.getState() != Attempt.State.FAILED || attempt.getCostMicros() > 0;
    }

    private void finish (Job job, Update change, Outcome outcome, String reason) {
        store.decide(job, change, outcome, reason);
        cancelOpen(job);
    }

    /** The second list of steps starts from the beginning, because it may use other steps. That happens once. */
    private void backup (Job job, Update change, String reason) {
        if (job.getPath() != Path.NORMAL || job.getBackup().isEmpty()) {
            finish(job, change, Outcome.FAILED, reason);
            return;
        }
        Map<String, String> made = new LinkedHashMap<>();
        // Only kept until the files are deleted
        job.getMade().forEach((name, key) -> made.put("normal-" + name, key));
        store.next(job, change.set("path", Path.BACKUP).set("step", 0).set("made", made), Stage.READY, store.now());
        cancelOpen(job);
    }

    /** Only saves money, so nothing waits for it and an error does not matter. */
    private void cancelOpen (Job job) {
        for (Attempt attempt : job.getAttempts()) {
            if (isOpen(attempt)) {
                try {
                    List<Step> steps = attempt.getPath() == Path.BACKUP ? job.getBackup() : job.getNormal();
                    engine(job.getModels().get(steps.get(attempt.getStep()).getModel())).cancel(attempt.getSent());
                } catch (RuntimeException e) {
                    log.warn("An attempt of job {} could not be cancelled: {}", job.getId(), e.getClass().getSimpleName());
                }
            }
        }
    }

    /** @param paid false when this attempt surely costs nothing */
    private Update close (Job job, Update change, Attempt attempt, String code, boolean paid) {
        set(job, change, attempt, "state", Attempt.State.FAILED);
        set(job, change, attempt, "code", code);
        attempt.setState(Attempt.State.FAILED);
        if (!paid) {
            set(job, change, attempt, "costMicros", 0L);
        }
        return change;
    }

    private static void set (Job job, Update change, Attempt attempt, String field, Object value) {
        change.set("attempts." + job.getAttempts().indexOf(attempt) + "." + field, value);
    }

    /** @return the address of each picture of this step, or null when a photo is no longer there */
    private Map<String, String> pictures (Job job, Step step) {
        Map<String, String> pictures = new HashMap<>();
        List<String> names = step.getEndImage() == null ? step.getImages()
                : Stream.concat(step.getImages().stream(), Stream.of(step.getEndImage())).toList();
        for (String name : names) {
            String made = job.getMade().get(name);
            if (made != null) {
                pictures.put(name, files.forEngine(made, FileType.ending(made).type(), LINK));
                continue;
            }
            Photo photo = photos.use(job.getUserCode(), job.getPhotos().get(name), keepPhotos(job));
            if (photo == null) {
                return null;
            }
            pictures.put(name, files.forEngine(photo.getKey(), FileType.JPEG.type(), LINK));
        }
        return pictures;
    }

    /**
     * The clip of this step. One of the user is cut to the seconds that were paid for, because the company takes money for each second.
     * Throws {@link Busy} when that has to wait.
     *
     * @return its file, or null when it is gone or cannot be read
     */
    private String clipFile (Job job, Step step, AiModel model) {
        if (!ContentRules.isFormClip(step.getClip())) {
            return job.getClips().get(step.getClip());
        }
        Photo clip = photos.use(job.getUserCode(), job.getPhotos().get(step.getClip()), keepPhotos(job));
        if (clip == null) {
            log.warn("The clip of job {} is gone", job.getId());
            return null;
        }
        Integer seconds = model.tier(step.getTier()).getSeconds();
        if (seconds == null || clip.getMillis() <= seconds * 1000 + JUST_LONGER) {
            return clip.getKey();
        }
        // No form key begins with step, see ContentRules. So this is never taken for a clip or photo of the form
        String name = made(job.getStep()) + "clip";
        String key = job.getMade().get(name);
        if (key != null && files.get(key) != null) {
            return key;
        }
        byte[] cut = cut(job, clip, seconds);
        if (cut == null) {
            log.error("[CRITICAL] The clip of job {} cannot be cut", job.getId());
            return null;
        }
        if (key == null) {
            key = name("st", FileType.MP4.ending());
            // Also in what we hold: a change to the backup writes all these names again
            job.getMade().put(name, key);
        }
        // The name before the file, as with a result
        store.keep(job, new Update().set("made." + name, key));
        files.put(key, cut, FileType.MP4.type());
        return key;
    }

    private byte[] cut (Job job, Photo clip, int seconds) {
        boolean inside = false;
        try {
            inside = cuts.tryAcquire(WAIT_FOR_CUT.toMillis(), TimeUnit.MILLISECONDS);
            if (!inside) {
                throw new Busy(false);
            }
            store.renew(job);
            byte[] whole = files.get(clip.getKey());
            store.renew(job);
            return whole == null ? null : cutter.cut(whole, seconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy(false);
        } finally {
            if (inside) {
                cuts.release();
            }
        }
    }

    /** A day after the latest moment at which the job can end, so that somebody can try again with the same photo. */
    static Date keepPhotos (Job job) {
        return plus(end(job), JobStore.KEEP_FILES);
    }

    private byte[] read (String key) {
        byte[] body = files.get(key);
        if (body == null) {
            throw new IllegalStateException("a file of the job is missing");
        }
        return body;
    }

    private Engine engine (AiModel model) {
        return engines.of(model.getProvider());
    }

    private static List<Step> steps (Job job) {
        return job.getPath() == Path.BACKUP ? job.getBackup() : job.getNormal();
    }

    private static boolean isLast (Job job) {
        return job.getStep() == steps(job).size() - 1;
    }

    private static List<Attempt> attempts (Job job) {
        return job.getAttempts().stream().filter(attempt -> attempt.getPath() == job.getPath() && attempt.getStep() == job.getStep()).toList();
    }

    /** @return the first model of this job whose level has no proper cost, or null */
    static AiModel withoutCost (Job job) {
        return steps(job).stream().filter(step -> cost(job, step) <= 0).map(step -> job.getModels().get(step.getModel())).findFirst().orElse(null);
    }

    /** What the job has cost us so far */
    static long paid (Job job) {
        return job.getAttempts().stream().mapToLong(Attempt::getCostMicros).sum();
    }

    /** What the whole job costs us when all goes well */
    static long cost (Job job) {
        return steps(job).stream().mapToLong(step -> cost(job, step)).sum();
    }

    private static long cost (Job job, Step step) {
        return job.getModels().get(step.getModel()).tier(step.getTier()).getCostMicros();
    }

    private static String made (int step) {
        return "step" + (step + 1);
    }

    /** Says nothing about the user or the content. */
    private static String name (String folder, String ending) {
        return PrivateFiles.USER + folder + "/" + UUID.randomUUID().toString().replace("-", "") + ending;
    }

    static Date end (Job job) {
        return plus(job.getCreated(), WHOLE_JOB);
    }

    private Date pause (Job job, int count) {
        return soon(job, Duration.ofSeconds(PAUSES[Math.clamp(count - 1, 0, PAUSES.length - 1)]));
    }

    private Date soon (Job job, Duration time) {
        Date then = store.in(time);
        // Credits that are being settled may be late, everything else is woken up at the end
        return store.now().before(end(job)) ? earlier(then, end(job)) : then;
    }

    private static Date earlier (Date one, Date two) {
        return one.before(two) ? one : two;
    }

    private static Date plus (Date date, Duration time) {
        return Date.from(date.toInstant().plus(time));
    }
}
