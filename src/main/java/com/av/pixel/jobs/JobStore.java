package com.av.pixel.jobs;

import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.mongodb.client.result.UpdateResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * All changes of a job. Each is one step in the database. A worker may only write while its turn lasts: whoever claims
 * the job next gets a higher turn, and from then on nothing that an older one writes counts.
 */
@Component
@Slf4j
public class JobStore {

    static final Duration LEASE = Duration.ofMinutes(3);
    /** Raw and middle files, for finding out what went wrong */
    static final Duration KEEP_FILES = Duration.ofHours(24);
    private static final Duration SHOW_FAILED = Duration.ofDays(7);

    /** Everybody in turn */
    static final String WAITS_LONGEST = "due";
    /** Who came first is finished first, instead of all waiting for the last one */
    static final String CREATED_FIRST = "created";

    private static final FindAndModifyOptions NEW = FindAndModifyOptions.options().returnNew(true);

    private final MongoTemplate mongoTemplate;
    private final Clock clock;
    private volatile boolean hasIndexes;

    @Autowired
    public JobStore (MongoTemplate mongoTemplate) {
        this(mongoTemplate, Clock.systemUTC());
    }

    JobStore (MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /** Somebody else has the job now. */
    static class TurnLost extends RuntimeException {
        TurnLost () {
            super("turn lost", null, false, false);
        }
    }

    Date now () {
        return Date.from(clock.instant());
    }

    Date in (Duration time) {
        return Date.from(clock.instant().plus(time));
    }

    static String key (String userCode, String phoneId) {
        return userCode + ":" + phoneId;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void prepare () {
        try {
            createIndexes();
        } catch (RuntimeException e) {
            log.error("[CRITICAL] The indexes of the jobs could not be created: {}", e.getClass().getSimpleName());
        }
    }

    /** One job at a time per user is a promise of the first one, so no job is written before it is there. */
    private void createIndexes () {
        if (hasIndexes) {
            return;
        }
        PartialIndexFilter active = PartialIndexFilter.of(Criteria.where("active").is(true));
        var indexes = mongoTemplate.indexOps(Job.class);
        indexes.ensureIndex(new Index("userCode", Sort.Direction.ASC).named("one_active_per_user").unique().partial(active));
        indexes.ensureIndex(new Index("due", Sort.Direction.ASC).named("due_active").partial(active));
        indexes.ensureIndex(new Index("userCode", Sort.Direction.ASC).on("ended", Sort.Direction.DESC).named("user_ended"));
        indexes.ensureIndex(new Index("effect", Sort.Direction.ASC).on("ended", Sort.Direction.DESC).named("effect_ended"));
        indexes.ensureIndex(new Index("model", Sort.Direction.ASC).on("ended", Sort.Direction.DESC).named("model_ended")
                .partial(PartialIndexFilter.of(Criteria.where("model").exists(true))));
        indexes.ensureIndex(new Index("userCode", Sort.Direction.ASC).on("created", Sort.Direction.DESC).on("_id", Sort.Direction.DESC).named("user_created"));
        indexes.ensureIndex(new Index("ended", Sort.Direction.DESC).named("ended"));
        indexes.ensureIndex(new Index("keepUntil", Sort.Direction.ASC).named("keepUntil_1").sparse());
        // For the numbers of the admin page
        indexes.ensureIndex(new Index("outcome", Sort.Direction.ASC).on("ended", Sort.Direction.DESC).named("outcome_ended"));
        indexes.ensureIndex(new Index("tell", Sort.Direction.ASC).named("tell_1").sparse());
        hasIndexes = true;
    }

    /** @throws org.springframework.dao.DuplicateKeyException when it is there, or when the user has another active one */
    void insert (Job job) {
        createIndexes();
        mongoTemplate.insert(job);
    }

    /** The same wish again after there were too few credits. @return false when it is no longer waiting for that */
    boolean restart (Job job) {
        createIndexes();
        return mongoTemplate.findAndReplace(Query.query(id(job.getId()).and("stage").is(Stage.ENDED).and("outcome").is(Outcome.UNPAID)), job) != null;
    }

    public Job find (String id) {
        return mongoTemplate.findById(id, Job.class);
    }

    Job active (String userCode) {
        return mongoTemplate.findOne(Query.query(Criteria.where("userCode").is(userCode).and("active").is(true)), Job.class);
    }

    /** The newest that ended, if somebody still has to look at it. */
    Job unseen (Collection<String> codes) {
        Job last = mongoTemplate.findOne(Query.query(Criteria.where("userCode").in(codes).and("stage").is(Stage.ENDED)
                .and("outcome").ne(Outcome.UNPAID).and("deleted").is(null)).with(Sort.by(Sort.Direction.DESC, "ended")), Job.class);
        return last == null || last.getSeen() != null ? null : last;
    }

    List<Job> allOf (String userCode) {
        return mongoTemplate.find(Query.query(Criteria.where("userCode").is(userCode)), Job.class);
    }

    /** The last ones of the same effect or model that were delivered, only with their times. */
    List<Job> lastDone (Job like, int most) {
        Criteria same = like.getEffect() == null ? Criteria.where("model").is(like.getModel()) : Criteria.where("effect").is(like.getEffect());
        Query query = Query.query(same.and("outcome").is(Outcome.DONE).and("ended").ne(null))
                .with(Sort.by(Sort.Direction.DESC, "ended")).limit(most);
        query.fields().include("created", "ended");
        return mongoTemplate.find(query, Job.class);
    }

    void seen (String id) {
        mongoTemplate.updateFirst(Query.query(id(id).and("stage").is(Stage.ENDED).and("seen").is(null)), Update.update("seen", now()), Job.class);
    }

    /** What ended without anybody having made a message for it. */
    public List<Job> toTell (int most) {
        Query query = Query.query(Criteria.where("tell").is(true)).limit(most);
        query.fields().include("userCode", "outcome", "ended");
        return mongoTemplate.find(query, Job.class);
    }

    /** The message is written down. */
    public void told (String id) {
        mongoTemplate.updateFirst(Query.query(id(id)), new Update().unset("tell"), Job.class);
    }

    public List<Job> all (Collection<String> ids) {
        return mongoTemplate.find(Query.query(Criteria.where("_id").in(ids)), Job.class);
    }

    /** Gives the job that waits longest to this worker, whatever its stage. */
    Job claim () {
        return claim(EnumSet.allOf(Stage.class), WAITS_LONGEST);
    }

    /**
     * Counts as a try, so a crash counts too.
     *
     * @param first {@link #WAITS_LONGEST} or {@link #CREATED_FIRST}
     */
    Job claim (Collection<Stage> stages, String first) {
        Date now = now();
        return mongoTemplate.findAndModify(Query.query(Criteria.where("active").is(true).and("stage").in(stages).and("due").lte(now)
                        .orOperator(Criteria.where("leaseUntil").is(null), Criteria.where("leaseUntil").lte(now)))
                        .with(Sort.by(Sort.Direction.ASC, first)),
                new Update().inc("turn", 1).inc("tries", 1).set("leaseUntil", in(LEASE)), NEW, Job.class);
    }

    /** Before long work. Also the way to find out that somebody else took over. */
    void renew (Job job) {
        keep(job, new Update());
    }

    /** Writes in the middle of a turn. */
    void keep (Job job, Update change) {
        write(mine(job), change.set("leaseUntil", in(LEASE)));
    }

    /** Ends the turn: the next stage begins with all its tries. */
    void next (Job job, Update change, Stage stage, Date due) {
        write(mine(job), change.set("stage", stage).set("tries", 0).unset("badLooks").set("due", due).unset("leaseUntil"));
    }

    /** Ends the turn, but the tries stay counted. */
    void again (Job job, Update change, Stage stage, int tries, Date due) {
        write(mine(job), change.set("stage", stage).set("tries", tries).set("due", due).unset("leaseUntil"));
    }

    /** After an error: another try later, from what is written. */
    void release (Job job, Date due) {
        write(mine(job), new Update().set("due", due).unset("leaseUntil"));
    }

    /** Decides how it ended. That happens once. */
    void decide (Job job, Update change, Outcome outcome, String reason) {
        write(mine(job, id(job.getId()).and("outcome").is(null)),
                change.set("outcome", outcome).set("reason", reason).set("stage", Stage.ENDING).set("tries", 0).set("due", now()).unset("leaseUntil"));
    }

    /** The credits are settled. Now the user can start another one. */
    void end (Job job, Update change) {
        write(mine(job), change.set("stage", Stage.ENDED).set("ended", now()).set("keepUntil", in(KEEP_FILES)).unset("active").unset("due").unset("leaseUntil"));
    }

    /**
     * Keeps the addresses of work that was taken. Also when our turn is over, because it costs money. When only the id
     * was known from a message, the addresses of the company are better.
     */
    void sent (String id, String secret, Sent sent) {
        Criteria unknown = new Criteria().andOperator(Criteria.where("secret").is(secret),
                new Criteria().orOperator(Criteria.where("sent").is(null), Criteria.where("sent.requestId").is(sent.requestId())));
        mongoTemplate.updateFirst(Query.query(id(id).and("attempts").elemMatch(unknown)),
                new Update().set("attempts.$.sent", sent).set("attempts.$.state", Attempt.State.SENT), Job.class);
    }

    /** A message brought the id of an attempt whose answer we do not have. Only that attempt, and only once. */
    void found (String id, String secret, Sent sent) {
        Criteria unknown = Criteria.where("secret").is(secret).and("sent").is(null).and("state").in(Attempt.State.SENDING, Attempt.State.LOST);
        mongoTemplate.updateFirst(Query.query(id(id).and("active").is(true).and("attempts").elemMatch(unknown)),
                new Update().set("attempts.$.sent", sent).set("attempts.$.state", Attempt.State.SENT).set("due", now()), Job.class);
    }

    /** Looks at once instead of at the next usual moment. */
    void wake (String id, String secret, String requestId) {
        mongoTemplate.updateFirst(Query.query(id(id).and("active").is(true)
                        .and("attempts").elemMatch(Criteria.where("secret").is(secret).and("sent.requestId").is(requestId))),
                Update.update("due", now()), Job.class);
    }

    /** The message can come while we write that we wait for it. Then our write hid it. */
    void wakeIfFound (String id, String secret) {
        mongoTemplate.updateFirst(Query.query(id(id).and("stage").is(Stage.SENDING)
                        .and("attempts").elemMatch(Criteria.where("secret").is(secret).and("sent").ne(null))),
                Update.update("due", now()), Job.class);
    }

    /**
     * Words, prompts and links go at once, the files right after. Until then the ids of the photos stay, so that nobody
     * loses them. What stays is what we need for the credits. @return null while it is active
     */
    Job forget (String id) {
        return mongoTemplate.findAndModify(Query.query(id(id).and("stage").is(Stage.ENDED)),
                withoutWords(new Update().set("deleted", now()).set("keepUntil", now()).unset("request").unset("title")), NEW, Job.class);
    }

    /** What somebody wrote, how we asked for it and where the company keeps it. */
    private static Update withoutWords (Update change) {
        return change.unset("normal").unset("backup").unset("models").unset("clips").unset("music")
                .unset("attempts.$[].file").unset("attempts.$[].sent").unset("attempts.$[].secret");
    }

    /** Photos of all items that the user did not delete. */
    Set<String> photosOf (Collection<String> codes) {
        Query query = Query.query(Criteria.where("userCode").in(codes).and("deleted").is(null).and("outcome").ne(Outcome.UNPAID));
        query.fields().include("photos");
        return mongoTemplate.find(query, Job.class).stream().flatMap(job -> job.getPhotos().values().stream()).collect(Collectors.toSet());
    }

    /** Only while it did not begin again. */
    void remove (String id) {
        mongoTemplate.remove(Query.query(id(id).and("stage").is(Stage.ENDED).and("outcome").is(Outcome.UNPAID)), Job.class);
    }

    /** Ended jobs whose files and words may go. */
    List<Job> outOfDate () {
        return mongoTemplate.find(Query.query(Criteria.where("keepUntil").lte(now()).and("stage").is(Stage.ENDED)).limit(100), Job.class);
    }

    /** The request stays: it is only a fingerprint, and a late repetition of the same wish must find its item. */
    void filesGone (Job job, boolean withResult) {
        Update change = withoutWords(new Update().unset("made").unset("keepUntil").unset("photos"));
        if (withResult) {
            change.unset("resultKey").unset("posterKey");
        }
        // If the user deleted it just now, this must not hide that
        mongoTemplate.updateFirst(Query.query(id(job.getId()).and("deleted").is(job.getDeleted())), change, Job.class);
    }

    private void write (Query query, Update change) {
        UpdateResult result = mongoTemplate.updateFirst(query, change, Job.class);
        if (result.getMatchedCount() == 0) {
            throw new TurnLost();
        }
    }

    private static Query mine (Job job) {
        return mine(job, id(job.getId()));
    }

    private static Query mine (Job job, Criteria criteria) {
        return Query.query(criteria.and("turn").is(job.getTurn()));
    }

    private static Criteria id (String id) {
        return Criteria.where("_id").is(id);
    }

    /**
     * What somebody sees of their items, newest first. What did not work leaves the list after a week.
     *
     * @param kind   null for all
     * @param before null for the newest
     */
    List<Job> page (Collection<String> codes, String kind, JobCursor before, int most) {
        List<Criteria> all = new ArrayList<>(List.of(Criteria.where("userCode").in(codes).and("deleted").is(null),
                new Criteria().orOperator(Criteria.where("outcome").in(null, Outcome.DONE),
                        Criteria.where("outcome").in(Outcome.REFUSED, Outcome.FAILED).and("created").gte(Date.from(clock.instant().minus(SHOW_FAILED))))));
        if (kind != null) {
            all.add(Criteria.where("kind").is(kind));
        }
        if (before != null) {
            all.add(new Criteria().orOperator(Criteria.where("created").lt(before.created()),
                    Criteria.where("created").is(before.created()).and("_id").lt(before.id())));
        }
        return mongoTemplate.find(Query.query(new Criteria().andOperator(all))
                .with(Sort.by(Sort.Direction.DESC, "created", "_id")).limit(most), Job.class);
    }
}
