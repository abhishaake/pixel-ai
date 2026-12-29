package com.av.pixel.photos;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Guests;
import com.av.pixel.credits.Wallet;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.files.PrivateFiles.Upload;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.Job;
import com.av.pixel.photos.ClipCheck.Clip;
import com.av.pixel.photos.ClipCheck.Look;
import com.av.pixel.photos.Photo.State;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.ImageReader.Picture;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Takes photos and clips and keeps only a clean and checked copy. All file names are on the record before a file exists, and the
 * record stays until every link to it has ended, so {@link #clean} finds each file that must go.
 */
@Service
@Slf4j
public class PhotoServiceImpl implements PhotoService {

    static final int MAX_BYTES = 15_000_000;
    /** The newest ones. That is more than any form asks for. */
    static final int MOST_UNUSED = 10;
    static final int MOST_A_DAY = 50;
    static final int MOST_A_DAY_WITHOUT_CREDITS = 15;
    /** They count as photos too. */
    static final int MOST_CLIPS_A_DAY = 10;
    static final int MOST_CLIPS_A_DAY_WITHOUT_CREDITS = 3;
    /** How often the check of the same clip may end without an answer. */
    static final int MOST_TRIES = 3;
    /** The AI models need this many on the shorter side. */
    static final int SHORTEST = 480;

    static final Duration LINK = Duration.ofMinutes(10);
    /** Time to send a photo and have it checked. */
    static final Duration SENDING = Duration.ofHours(1);
    static final Duration KEEP = Duration.ofHours(24);
    /** After this no link and no check that is still running can write a file again. */
    static final Duration SETTLED = Duration.ofHours(2);
    /** For counting the photos of a day. */
    private static final Duration REMEMBER = Duration.ofDays(2);

    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final String JPEG = "image/jpeg";
    private static final String MP4 = "video/mp4";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int AT_ONCE = 6;
    private static final int CLIPS_AT_ONCE = 1;
    /** What the check of one clip costs, counted in photos */
    private static final int CLIP_COUNTS = 10;
    private static final int PATIENCE_SECONDS = 15;

    /** Only in the database: a job needs or needed this photo, so it is not an unused one. */
    private static final String USED = "used";

    private final MongoTemplate mongoTemplate;
    private final PrivateFiles files;
    private final ImageReader images;
    private final ClipCheck clips;
    private final SafetyCheck safety;
    private final Wallet wallet;
    /** A photo sent as a guest still works after sign-in. */
    private final Codes codes;
    /** Checks on all servers in one UTC day. Each one costs money. */
    private final int perDay;
    private final Clock clock;
    private final Patience patience;

    /** Each running check holds a whole photo in memory. */
    private final Semaphore room = new Semaphore(AT_ONCE, true);
    /** A clip takes much longer, so it never keeps a photo waiting. */
    private final Semaphore clipRoom = new Semaphore(CLIPS_AT_ONCE, true);
    /** One check at a time for each user. So nobody can fill the room alone, and the same photo is not paid twice. */
    private final ReentrantLock[] locks = Stream.generate(ReentrantLock::new).limit(1024).toArray(ReentrantLock[]::new);

    @Autowired
    public PhotoServiceImpl (MongoTemplate mongoTemplate, PrivateFiles files, ImageReader images, ClipCheck clips, SafetyCheck safety, Wallet wallet, Codes codes,
                             @Value("${photos.per-day:20000}") int perDay) {
        this(mongoTemplate, files, images, clips, safety, wallet, codes, perDay, Clock.systemUTC(), Thread::sleep);
    }

    PhotoServiceImpl (MongoTemplate mongoTemplate, PrivateFiles files, ImageReader images, ClipCheck clips, SafetyCheck safety, Wallet wallet, Codes codes,
                      int perDay, Clock clock, Patience.Pause pause) {
        this.mongoTemplate = mongoTemplate;
        this.files = files;
        this.images = images;
        this.clips = clips;
        this.safety = safety;
        this.wallet = wallet;
        this.codes = codes;
        this.perDay = perDay;
        this.clock = clock;
        this.patience = new Patience(clock, pause);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createIndexes () {
        try {
            mongoTemplate.indexOps(Photo.class).ensureIndex(new Index("userCode", Sort.Direction.ASC).on("created", Sort.Direction.ASC).named("userCode_created"));
            mongoTemplate.indexOps(Photo.class).ensureIndex(new Index("state", Sort.Direction.ASC).on("keepUntil", Sort.Direction.ASC).named("state_keepUntil"));
        } catch (RuntimeException e) {
            log.error("[CRITICAL] The indexes for photos could not be created: {}", e.getClass().getSimpleName());
        }
    }

    @Override
    public Start start (String userCode, int bytes, String type) {
        boolean isClip = MP4.equals(type);
        String what = isClip ? "video" : "photo";
        if (type == null || !isClip && !TYPES.contains(type) || bytes <= 0) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "form", "This " + what + " cannot be used. Please pick another one.");
        }
        if (bytes > MAX_BYTES) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "form", "This " + what + " is too large. Please pick another one.");
        }
        Photo photo = new Photo().setId(UUID.randomUUID().toString()).setUserCode(userCode).setState(State.SENDING).setKind(isClip ? Photo.CLIP : null)
                .setRawBytes(bytes).setRawKey(PrivateFiles.USER + "up/" + random()).setKey(PrivateFiles.USER + "ph/" + random() + (isClip ? ".mp4" : ".jpg"))
                .setSmallKey(PrivateFiles.USER + "ph/" + random() + ".jpg").setCreated(now()).setKeepUntil(in(SENDING));
        Upload upload = files.upload(photo.getRawKey(), type, bytes, LINK);
        mongoTemplate.insert(photo);
        // Counted after it was added, so that many at once cannot pass together.
        boolean isTest = EffectTests.USER.equals(userCode);
        // Tests have a limit of their own, in money
        boolean tooManyClips = isClip && !isTest && isTooMany(userCode, Photo.CLIP, MOST_CLIPS_A_DAY, MOST_CLIPS_A_DAY_WITHOUT_CREDITS);
        if (tooManyClips || !isTest && isTooMany(userCode, null, MOST_A_DAY, MOST_A_DAY_WITHOUT_CREDITS)) {
            mongoTemplate.remove(photo);
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "You added many " + (tooManyClips ? "videos" : "photos") + " today. Please try again tomorrow.");
        }
        deleteOldest(userCode);
        return new Start(photo.getId(), upload, (int) LINK.toSeconds());
    }

    /** @param kind null for photos and clips together */
    private boolean isTooMany (String userCode, String kind, int most, int mostWithoutCredits) {
        Criteria today = where("userCode").is(userCode).and("created").gte(Date.from(clock.instant().truncatedTo(ChronoUnit.DAYS)));
        long count = mongoTemplate.count(Query.query(kind == null ? today : today.and("kind").is(kind)), Photo.class);
        return count > most || count > mostWithoutCredits && isGuestWithoutCredits(userCode);
    }

    /** Whoever looks at many photos is not sent away: the oldest ones that no job ever used make room. */
    private void deleteOldest (String userCode) {
        Query older = Query.query(unused(userCode)).with(Sort.by(Sort.Direction.DESC, "created", "_id")).skip(MOST_UNUSED);
        List<String> ids = mongoTemplate.find(older, Photo.class).stream().map(Photo::getId).toList();
        if (!ids.isEmpty()) {
            deleteEach(unused(userCode).and("_id").in(ids));
        }
    }

    private boolean isGuestWithoutCredits (String userCode) {
        return Guests.isWithoutCredits(mongoTemplate, wallet, userCode);
    }

    /** When the day is full, only those who can make nothing yet have to wait. */
    private void countCheck (Photo photo) {
        String today = clock.instant().truncatedTo(ChronoUnit.DAYS).toString().substring(0, 10);
        int added = photo.ofClip() ? CLIP_COUNTS : 1;
        int count = addCheck(today, added);
        for (int percent : new int[]{80, 100}) {
            long mark = perDay * (long) percent / 100;
            if (count >= mark && count - added < mark) {
                log.error("[CRITICAL] {}% of the photo checks of {} are used", percent, today);
            }
        }
        if (count > perDay && isGuestWithoutCredits(photo.getUserCode())) {
            throw later(photo);
        }
    }

    private int addCheck (String day, int added) {
        Query query = Query.query(where("_id").is(day));
        Update update = new Update().inc("count", added);
        FindAndModifyOptions options = FindAndModifyOptions.options().upsert(true).returnNew(true);
        try {
            return mongoTemplate.findAndModify(query, update, options, PhotoDay.class).getCount();
        } catch (DuplicateKeyException e) {
            // Another request made it at the same moment, so now it is there
            return mongoTemplate.findAndModify(query, update, options, PhotoDay.class).getCount();
        }
    }

    @Override
    public Photo done (String userCode, String id) {
        ReentrantLock lock = locks[Math.floorMod(userCode.hashCode(), locks.length)];
        enter(lock::tryLock, null);
        try {
            Photo photo = mongoTemplate.findOne(Query.query(where("_id").is(id).and("userCode").in(codes.of(userCode))), Photo.class);
            if (photo == null) {
                throw gone(null);
            }
            return photo.getState() == State.SENDING ? cleanAndCheck(photo) : answer(photo);
        } finally {
            lock.unlock();
        }
    }

    private Photo cleanAndCheck (Photo photo) {
        Semaphore place = photo.ofClip() ? clipRoom : room;
        enter(place::tryAcquire, photo);
        try {
            byte[] raw = files.get(photo.getRawKey());
            if (raw == null) {
                Photo now = mongoTemplate.findById(photo.getId(), Photo.class);
                // Another server was faster, or it was deleted in the meantime
                if (now == null) {
                    throw gone(photo);
                }
                if (now.getState() != State.SENDING) {
                    return answer(now);
                }
                // The phone may send it again to the same link.
                throw refusal("unreadable", "The " + what(photo) + " did not arrive. Please try again.");
            }
            if (photo.ofClip()) {
                countTry(photo);
            }
            countCheck(photo);
            return photo.ofClip() ? checkClip(photo, raw) : checkPhoto(photo, raw);
        } catch (Refusal e) {
            throw e;
        } catch (Busy e) {
            if (photo.ofClip() && !e.hasBegun()) {
                addTry(photo, -1);
            }
            throw later(photo);
        } catch (RuntimeException e) {
            log.error("[CRITICAL] A photo could not be read or saved: {}", e.getClass().getSimpleName());
            throw later(photo);
        } finally {
            place.release();
        }
    }

    /** Before the work, so that it also counts when the server stops in the middle. */
    private void countTry (Photo photo) {
        Photo now = addTry(photo, 1);
        if (now == null) {
            throw gone(photo);
        }
        if (now.getTries() > MOST_TRIES) {
            log.warn("The check of a clip never came to an end, so it is refused");
            throw refuse(photo, gone(photo), new Update());
        }
    }

    private Photo addTry (Photo photo, int count) {
        return move(where("_id").is(photo.getId()).and("state").is(State.SENDING), new Update().inc("tries", count));
    }

    private Photo checkPhoto (Photo photo, byte[] raw) {
        Picture picture;
        try {
            picture = images.read(raw);
        } catch (ImageReader.Unreadable e) {
            throw refuse(photo, gone(photo), new Update().unset("findings").unset("width").unset("height"));
        }
        if (isSmall(picture.width(), picture.height())) {
            throw refuse(photo, small(), new Update().unset("findings").set("width", picture.width()).set("height", picture.height()));
        }
        // UNKNOWN is answered with "later" in the end. The photo stays for another try
        PhotoFindings findings = patience.ask(() -> safety.photo(picture.jpeg()), found -> found.verdict() != Verdict.UNKNOWN);
        if (findings.verdict() == Verdict.REFUSED) {
            throw refuse(photo, unsafe(photo), new Update().set("findings", new PhotoFindings(Verdict.REFUSED, null)));
        }
        return save(photo, picture.jpeg(), picture.small(), new Update().set("width", picture.width()).set("height", picture.height()).set("findings", findings));
    }

    /** What was found in its pictures is not kept, because nobody looks at it again. */
    private Photo checkClip (Photo photo, byte[] raw) {
        Look look = clips.look(raw);
        if (look.reason() != null) {
            throw refuse(photo, clipRefusal(look.reason()), new Update().set("reason", look.reason()));
        }
        Clip clip = look.clip();
        return save(photo, clip.video(), clip.small(), new Update().set("width", clip.width()).set("height", clip.height()).set("millis", clip.millis())
                .set("findings", new PhotoFindings(Verdict.FINE, List.of())));
    }

    private Photo save (Photo photo, byte[] body, byte[] small, Update found) {
        files.put(photo.getKey(), body, photo.ofClip() ? MP4 : JPEG);
        files.put(photo.getSmallKey(), small, JPEG);
        Photo saved = move(where("_id").is(photo.getId()).and("state").is(State.SENDING), found.set("state", State.CHECKED).set("keepUntil", in(KEEP)));
        if (saved == null) {
            Photo now = mongoTemplate.findById(photo.getId(), Photo.class);
            if (now != null && now.getState() == State.CHECKED) {
                // Another server checked it at the same time, and these are its files too
                return now;
            }
            // Deleted in the meantime, for example because the permission was withdrawn
            deleteFiles(photo);
            throw now == null ? gone(photo) : refusedBefore(now);
        }
        try {
            files.delete(photo.getRawKey());
        } catch (RuntimeException e) {
            log.error("The sent photo could not be deleted yet: {}", e.getClass().getSimpleName());
        }
        return saved;
    }

    /** Also when another server found it fine. The files go only after nobody can use the photo any more. */
    private Refusal refuse (Photo photo, Refusal why, Update reason) {
        move(where("_id").is(photo.getId()).and("state").ne(State.DELETED), reason.set("state", State.DELETED));
        deleteFiles(photo);
        return why;
    }

    @Override
    public Photo use (String userCode, String id, Date keepUntil) {
        return move(where("_id").is(id).and("userCode").in(codes.of(userCode)).and("state").is(State.CHECKED).and("keepUntil").gt(now()),
                new Update().max("keepUntil", keepUntil).set(USED, true));
    }

    /** Only an answer is kept. When nobody could look it is asked again the next time. */
    @Override
    public Verdict people (Photo photo) {
        if (photo.getKnown() != null) {
            return photo.getKnown() ? Verdict.REFUSED : Verdict.FINE;
        }
        byte[] jpeg = files.get(photo.getKey());
        Verdict verdict = jpeg == null ? Verdict.UNKNOWN : safety.people(jpeg);
        if (verdict != Verdict.FINE && verdict != Verdict.REFUSED) {
            return Verdict.UNKNOWN;
        }
        move(where("_id").is(photo.getId()).and("state").is(State.CHECKED), new Update().set("known", verdict == Verdict.REFUSED));
        return verdict;
    }

    @Override
    public void deleteUnused (String userCode) {
        List<String> all = codes.of(userCode);
        List<String> needed = mongoTemplate.find(Query.query(where("userCode").in(all).and("active").is(true)), Job.class).stream()
                .flatMap(job -> job.getPhotos().values().stream()).toList();
        deleteEach(where("userCode").in(all).and("state").ne(State.DELETED).and("_id").nin(needed));
    }

    @Override
    public void delete (String userCode, Collection<String> ids) {
        deleteEach(where("userCode").in(codes.of(userCode)).and("state").ne(State.DELETED).and("_id").in(ids));
    }

    @Override
    public void deleteAll (String userCode) {
        deleteEach(where("userCode").in(codes.of(userCode)).and("state").ne(State.DELETED));
    }

    /**
     * Safe on several servers at once. What fails is tried again the next time. fixedRate, because all fixedDelay jobs
     * share one thread here and one that hangs would stop this one too.
     */
    @Scheduled(fixedRate = 600_000, initialDelay = 60_000)
    public void clean () {
        try {
            deleteEach(where("state").ne(State.DELETED).and("keepUntil").lte(now()));
            Date settled = Date.from(clock.instant().minus(SETTLED));
            each(where("state").is(State.DELETED).and("key").exists(true), photo -> {
                if (deleteFiles(photo) && !photo.getCreated().after(settled)) {
                    move(where("_id").is(photo.getId()), new Update().unset("rawKey").unset("key").unset("smallKey"));
                }
            });
            // The link was still open after the check, so the phone could have sent the same photo again.
            each(where("state").is(State.CHECKED).and("rawKey").exists(true).and("created").lte(settled), photo -> {
                files.delete(photo.getRawKey());
                move(where("_id").is(photo.getId()), new Update().unset("rawKey"));
            });
            mongoTemplate.remove(Query.query(where("state").is(State.DELETED).and("key").exists(false)
                    .and("created").lte(Date.from(clock.instant().minus(REMEMBER)))), Photo.class);
        } catch (RuntimeException e) {
            log.error("[CRITICAL] Old photos could not be deleted: {}", e.getClass().getSimpleName());
        }
    }

    /** First nobody can use it any more, then the files go. */
    private void deleteEach (Criteria which) {
        Update deleted = new Update().set("state", State.DELETED).unset("findings").unset("width").unset("height")
                .unset("millis").unset("reason").unset("known");
        for (Photo photo = move(which, deleted); photo != null; photo = move(which, deleted)) {
            deleteFiles(photo);
        }
    }

    private void each (Criteria which, Consumer<Photo> work) {
        for (Photo photo : mongoTemplate.find(Query.query(which), Photo.class)) {
            try {
                work.accept(photo);
            } catch (RuntimeException e) {
                log.error("[CRITICAL] A photo could not be deleted, it is tried again: {}", e.getClass().getSimpleName());
            }
        }
    }

    private boolean deleteFiles (Photo photo) {
        boolean all = true;
        for (String key : Stream.of(photo.getRawKey(), photo.getKey(), photo.getSmallKey()).filter(Objects::nonNull).toList()) {
            try {
                files.delete(key);
            } catch (RuntimeException e) {
                all = false;
                log.error("[CRITICAL] A photo could not be deleted, it is tried again: {}", e.getClass().getSimpleName());
            }
        }
        return all;
    }

    private Photo move (Criteria from, Update to) {
        return mongoTemplate.findAndModify(Query.query(from), to, FindAndModifyOptions.options().returnNew(true), Photo.class);
    }

    private static Criteria unused (String userCode) {
        return where("userCode").is(userCode).and("state").ne(State.DELETED).and(USED).ne(true);
    }

    private interface Entrance {
        boolean tryEnter (long time, TimeUnit unit) throws InterruptedException;
    }

    /** @param photo may be null while nobody knows what it is */
    private static void enter (Entrance entrance, Photo photo) {
        try {
            if (!entrance.tryEnter(PATIENCE_SECONDS, TimeUnit.SECONDS)) {
                throw later(photo);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw later(photo);
        }
    }

    private static boolean isSmall (int width, int height) {
        return Math.min(width, height) < SHORTEST;
    }

    /** What was found out about it before */
    private static Photo answer (Photo photo) {
        if (photo.getState() == State.DELETED) {
            throw refusedBefore(photo);
        }
        return photo;
    }

    /** The same answer again when the first one was lost on the way. */
    private static Refusal refusedBefore (Photo photo) {
        if (photo.ofClip()) {
            return photo.getReason() == null ? gone(photo) : clipRefusal(photo.getReason());
        }
        if (photo.getFindings() != null) {
            return unsafe(photo);
        }
        return photo.getWidth() > 0 ? small() : gone(photo);
    }

    private static Refusal clipRefusal (String reason) {
        return refusal(reason, switch (reason) {
            case ClipCheck.SHORT -> "This video is too short. It needs at least 3 seconds.";
            case ClipCheck.SMALL -> "This video is too small to copy the moves from.";
            case ClipCheck.UNSAFE -> "We cannot use this video. Please pick another one.";
            case ClipCheck.NOBODY -> "We can't see a person clearly. Film one adult from the front, head to feet.";
            case ClipCheck.SEVERAL -> "We can see more than one person. Choose a video with one adult.";
            case ClipCheck.ADULT -> "Only adults can be in this video. Our automatic check thinks someone may be under 18. It can be wrong.";
            case ClipCheck.KNOWN -> "This looks like a well-known person. You can only use yourself or somebody who agreed. The check can be wrong.";
            default -> "We could not open this video. Please pick another one.";
        });
    }

    private static Refusal unsafe (Photo photo) {
        return refusal("unsafe", "We cannot use this " + what(photo) + ". Please pick another one.");
    }

    private static Refusal small () {
        return refusal("small", "This photo is too small. Please pick a larger one.");
    }

    private static Refusal gone (Photo photo) {
        return refusal("unreadable", "We could not open this " + what(photo) + ". Please pick another one.");
    }

    private static Refusal refusal (String reason, String text) {
        return new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "photo", text).with("reason", reason);
    }

    private static Refusal later (Photo photo) {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "We could not check the " + what(photo) + " right now. Please try again in a minute.");
    }

    private static String what (Photo photo) {
        return photo != null && photo.ofClip() ? "video" : "photo";
    }

    private Date now () {
        return Date.from(clock.instant());
    }

    private Date in (Duration time) {
        return Date.from(clock.instant().plus(time));
    }

    private static String random () {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
