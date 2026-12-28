package com.av.pixel.notices;

import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobSteps;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.jobs.JobViews;
import com.av.pixel.notices.ApplePush.Answer;
import com.av.pixel.notices.ApplePush.Letter;
import com.av.pixel.notices.ApplePush.Verdict;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Progress of items on the lock screen. It only looks at the items from outside, so it can never slow one down. An
 * update that gets lost does not matter, because the next one holds everything.
 */
@Component
public class Activities {

    static final String MAKING = "making";
    static final String READY = "ready";
    static final String FAILED = "failed";

    /** Apple's addresses for these are longer than those of phones */
    private static final String TOKEN = "[0-9a-f]{64,400}";
    private static final Duration LASTS = Duration.ofMinutes(10);
    /** The end stays there for so long */
    private static final Duration SHOW_END = Duration.ofMinutes(10);
    private static final Duration LEASE = Duration.ofSeconds(30);
    /** No item runs longer, so then nobody waits for the end any more. */
    private static final Duration GIVE_UP = Duration.ofMinutes(90);

    private static final FindAndModifyOptions NEW = FindAndModifyOptions.options().returnNew(true);

    private final MongoTemplate mongoTemplate;
    private final JobStore jobs;
    private final Notices notices;
    private final ApplePush apple;
    private final Clock clock;

    @Autowired
    public Activities (MongoTemplate mongoTemplate, JobStore jobs, Notices notices, ApplePush apple) {
        this(mongoTemplate, jobs, notices, apple, Clock.systemUTC());
    }

    Activities (MongoTemplate mongoTemplate, JobStore jobs, Notices notices, ApplePush apple, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.jobs = jobs;
        this.notices = notices;
        this.apple = apple;
        this.clock = clock;
    }

    /**
     * The last address counts, and gets everything from the start.
     *
     * @param job null when it has ended
     * @return false when nothing will be sent
     */
    public boolean keep (Job job, String token, boolean isSandbox) {
        if (token == null || !token.matches(TOKEN)) {
            throw Devices.noToken();
        }
        if (job == null || !notices.isOn()) {
            return false;
        }
        Query mine = Query.query(where("_id").is(job.getId()));
        Update same = new Update().set("sandbox", isSandbox).set("at", now());
        if (mongoTemplate.updateFirst(Query.query(where("_id").is(job.getId()).and("token").is(token)), same, Activity.class).getMatchedCount() == 1) {
            return true;
        }
        Update other = new Update().set("userCode", job.getUserCode()).set("token", token).set("sandbox", isSandbox).set("at", now())
                .unset("step").unset("state").unset("leaseUntil");
        try {
            mongoTemplate.upsert(mine, other, Activity.class);
        } catch (DuplicateKeyException e) {
            mongoTemplate.upsert(mine, other, Activity.class);
        }
        return true;
    }

    /** Sends what has changed since the last look. */
    void look () {
        List<Activity> all = mongoTemplate.findAll(Activity.class);
        if (all.isEmpty()) {
            return;
        }
        Map<String, Job> items = jobs.all(all.stream().map(Activity::getId).toList()).stream().collect(Collectors.toMap(Job::getId, Function.identity()));
        for (Activity activity : all) {
            Job job = items.get(activity.getId());
            Verdict verdict = job != null && job.getStage() != Stage.ENDED ? update(activity, job) : end(activity, job);
            if (verdict == Verdict.OUR_KEY || verdict == Verdict.NO_ANSWER) {
                // The others would have to wait for the same
                return;
            }
        }
    }

    /** @return Apple's answer, or null when there was nothing to send */
    private Verdict update (Activity activity, Job job) {
        int step = JobViews.step(job);
        if (MAKING.equals(activity.getState()) && Integer.valueOf(step).equals(activity.getStep())) {
            return null;
        }
        // Whoever changes the record sends it, so two servers do not say the same
        Activity mine = mongoTemplate.findAndModify(
                Query.query(where("_id").is(activity.getId()).and("step").is(activity.getStep()).and("state").is(activity.getState())),
                new Update().set("step", step).set("state", MAKING), NEW, Activity.class);
        if (mine == null) {
            return null;
        }
        Map<String, Object> aps = aps("update", step, MAKING);
        aps.put("stale-date", job.getCreated().toInstant().plus(JobSteps.WHOLE_JOB).getEpochSecond());
        Verdict verdict = send(mine, 5, aps);
        if (verdict == Verdict.GONE || verdict == Verdict.REFUSED) {
            remove(mine);
        }
        return verdict;
    }

    private Verdict end (Activity activity, Job job) {
        String state = job != null && job.getOutcome() == Outcome.DONE ? READY : FAILED;
        int step = job != null ? JobViews.step(job) : activity.getStep() == null ? 0 : activity.getStep();
        Activity mine = mongoTemplate.findAndModify(
                Query.query(where("_id").is(activity.getId()).orOperator(where("leaseUntil").is(null), where("leaseUntil").lte(now()))),
                new Update().set("step", step).set("state", state).set("leaseUntil", Date.from(clock.instant().plus(LEASE))), NEW, Activity.class);
        if (mine == null) {
            return null;
        }
        Map<String, Object> aps = aps("end", step, state);
        aps.put("dismissal-date", clock.instant().plus(SHOW_END).getEpochSecond());
        Verdict verdict = send(mine, 10, aps);
        boolean isOver = verdict == Verdict.TAKEN || verdict == Verdict.GONE || verdict == Verdict.REFUSED;
        if (isOver || !clock.instant().isBefore(mine.getAt().toInstant().plus(GIVE_UP))) {
            remove(mine);
        }
        return verdict;
    }

    /** The names are those of MakingAttributes in the app. */
    private Map<String, Object> aps (String event, int step, String state) {
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("step", step);
        shown.put("state", state);
        Map<String, Object> aps = new LinkedHashMap<>();
        aps.put("timestamp", clock.instant().getEpochSecond());
        aps.put("event", event);
        aps.put("content-state", shown);
        return aps;
    }

    private Verdict send (Activity activity, int priority, Map<String, Object> aps) {
        Answer answer = apple.send(activity.getToken(), activity.isSandbox(),
                new Letter(ApplePush.LIVE_ACTIVITY, priority, LASTS, null, Map.of("aps", aps)), null);
        return answer.verdict();
    }

    /** Not when the app has sent a new address in the meantime. */
    private void remove (Activity activity) {
        mongoTemplate.remove(Query.query(where("_id").is(activity.getId()).and("token").is(activity.getToken())), Activity.class);
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
