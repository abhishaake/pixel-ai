package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.MeView;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.dao.User;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Features;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.DeviceCheck.Bit;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;

/**
 * The one free picture of each person and phone, and how many we give away in a day. On the user, {@code freeJob} is the
 * item that uses it, {@code freeDevice} says that we marked the phone for this user, and {@code freeAt} that it is gone.
 * {@code freeRefused} says that the phone was used by somebody else, and counts only for this one user code.
 * When {@link Features} says so, somebody who never bought gets it again a week later, see {@link #getsAnother}.
 */
@Component
public class FreePictures {

    static final Duration WEEK = Duration.ofDays(7);

    private final MongoTemplate mongoTemplate;
    private final Codes codes;
    private final DeviceCheck deviceCheck;
    private final ContentPublisher content;
    private final Features features;
    private final int perDay;
    private final Clock clock;

    @Autowired
    public FreePictures (MongoTemplate mongoTemplate, Codes codes, DeviceCheck deviceCheck, ContentPublisher content, Features features,
                         @Value("${jobs.free-per-day:30}") int perDay) {
        this(mongoTemplate, codes, deviceCheck, content, features, perDay, Clock.systemUTC());
    }

    FreePictures (MongoTemplate mongoTemplate, Codes codes, DeviceCheck deviceCheck, ContentPublisher content, Features features, int perDay, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.codes = codes;
        this.deviceCheck = deviceCheck;
        this.content = content;
        this.features = features;
        this.perDay = perDay;
        this.clock = clock;
    }

    /** @return 1 when this user can have it now, as far as we know without asking Apple */
    public int left (String userCode) {
        if (!deviceCheck.isOn() || had(codes.of(userCode))) {
            return 0;
        }
        User user = user(userCode);
        FreeDay day = mongoTemplate.findById(today(), FreeDay.class);
        boolean isRoom = (day == null ? 0 : day.getJobs().size()) < perDay;
        return isRoom && user != null && user.getFreeRefused() == null && !isUsing(user.getFreeJob()) && content.offersFree() ? 1 : 0;
    }

    /**
     * The last thing before the job is written. Every step can run again for the same job.
     *
     * @param job     still with its normal price, which is what a refusal tells. Costs nothing afterwards.
     * @param devices two tokens of the phone: one to ask with, one to mark it with
     */
    public void take (Job job, List<String> devices) {
        boolean hasTokens = devices != null && devices.size() == 2 && devices.stream().noneMatch(StringUtils::isBlank);
        List<String> family = codes.of(job.getUserCode());
        if (!deviceCheck.isOn() || !hasTokens || had(family) || !choose(job)) {
            throw JobRules.price(job.getCredits());
        }
        if (!count(job)) {
            undo(job);
            throw JobRules.price(job.getCredits());
        }
        if (!hasMarked(family)) {
            Bit bit = deviceCheck.ask(devices.get(0));
            if (bit == Bit.UNKNOWN) {
                undo(job);
                throw JobRules.later();
            }
            // Another request for the same job may have marked the phone since we looked. Then it is our own mark.
            if (bit == Bit.USED && change(row(job).and("freeDevice").is(null), Update.update("freeRefused", now()))) {
                undo(job);
                throw JobRules.price(job.getCredits());
            }
            // Written down before the phone is marked, or a second try would be refused because of our own mark
            change(row(job), Update.update("freeDevice", true));
        }
        if (!deviceCheck.mark(devices.get(1))) {
            undo(job);
            throw JobRules.later();
        }
        job.setCredits(0);
    }

    /**
     * The first step of the job itself. Only now it is the only one of this user that runs, so no other can use the free
     * picture between this look and the end. @return false when an earlier one did
     */
    boolean hold (Job job) {
        Criteria since = Criteria.where("code").in(codes.of(job.getUserCode())).and("freeAt").gt(weekBefore(job));
        return !mongoTemplate.exists(Query.query(since), User.class) && change(unused(job), Update.update("freeJob", job.getId()));
    }

    /** Delivered: it is used up. Anything else: it is still there for the next try. Safe to repeat. */
    public void settled (Job job) {
        if (job.getOutcome() == Outcome.DONE) {
            change(unused(job), Update.update("freeAt", now()));
            return;
        }
        change(row(job).and("freeJob").is(job.getId()), new Update().unset("freeJob"));
        mongoTemplate.updateMulti(Query.query(Criteria.where("jobs").is(job.getId())), new Update().pull("jobs", job.getId()), FreeDay.class);
    }

    /** Not when the other request of a double tap has already begun the job. */
    private void undo (Job job) {
        if (!isUsing(job.getId())) {
            settled(job);
        }
    }

    private boolean choose (Job job) {
        User user = user(job.getUserCode());
        if (user == null || user.getFreeRefused() != null || !job.getId().equals(user.getFreeJob()) && isUsing(user.getFreeJob())) {
            return false;
        }
        // Unless somebody else chose in between, except for this same job
        return change(unused(job).and("freeJob").in(user.getFreeJob(), job.getId()), Update.update("freeJob", job.getId()));
    }

    /** A job that never came to be, or was not delivered, uses nothing. Nor does one of another week. */
    private boolean isUsing (String jobId) {
        Job job = jobId == null ? null : mongoTemplate.findById(jobId, Job.class);
        return job != null && (job.getStage() != Stage.ENDED || job.getOutcome() == Outcome.DONE && !isWeekAgo(job.getEnded()));
    }

    private boolean count (Job job) {
        if (perDay < 1) {
            return false;
        }
        String day = today();
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("_id").is(day)), new Update().setOnInsert("jobs", List.of()), FreeDay.class);
        } catch (DuplicateKeyException e) {
            // Another job made it at the same moment.
        }
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(day).and("jobs").ne(job.getId()).and("jobs." + (perDay - 1)).exists(false)),
                new Update().push("jobs", job.getId()), FreeDay.class);
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(day).and("jobs").is(job.getId())), FreeDay.class);
    }

    /** Whether it is gone for this person now. */
    private boolean had (List<String> family) {
        List<User> before = mongoTemplate.find(Query.query(Criteria.where("code").in(family).and("freeAt").ne(null)), User.class);
        return !before.isEmpty() && !(before.stream().allMatch(user -> isWeekAgo(user.getFreeAt())) && getsAnother(family));
    }

    /** Only for people who signed in a while ago, never bought and made nothing in this week, on the phone that we marked for them. */
    private boolean getsAnother (List<String> family) {
        if (!features.now().isWeekly()) {
            return false;
        }
        User account = user(family.getFirst());
        return account != null && !Boolean.TRUE.equals(account.getGuest()) && isWeekAgo(account.getCreated()) && hasMarked(family)
                && !MeView.hasPaid(mongoTemplate, family)
                && !mongoTemplate.exists(Query.query(Criteria.where("userCode").in(family).and("outcome").is(Outcome.DONE)
                        .and("ended").gt(weekBefore(now()))), Job.class);
    }

    private boolean isWeekAgo (Date time) {
        return time != null && !time.after(weekBefore(now()));
    }

    /** Compared with the beginning of the job and not with now, so a step that is repeated finds that it was done. */
    private Criteria unused (Job job) {
        return row(job).orOperator(Criteria.where("freeAt").is(null), Criteria.where("freeAt").lte(weekBefore(job)));
    }

    private Date weekBefore (Job job) {
        return weekBefore(job.getCreated() == null ? now() : job.getCreated());
    }

    private static Date weekBefore (Date time) {
        return Date.from(time.toInstant().minus(WEEK));
    }

    private boolean hasMarked (List<String> family) {
        return mongoTemplate.exists(Query.query(Criteria.where("code").in(family).and("freeDevice").is(true)), User.class);
    }

    private User user (String userCode) {
        return mongoTemplate.findOne(Query.query(Criteria.where("code").is(userCode)), User.class);
    }

    private boolean change (Criteria which, Update update) {
        return mongoTemplate.updateFirst(Query.query(which), update, User.class).getMatchedCount() == 1;
    }

    private static Criteria row (Job job) {
        return Criteria.where("code").is(job.getUserCode());
    }

    private String today () {
        return LocalDate.now(clock).toString();
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
