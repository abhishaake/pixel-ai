package com.av.pixel.credits;

import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserCredit.Hold;
import com.av.pixel.dao.UserCredit.How;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.jobs.Job;
import com.av.pixel.service.UserCreditService;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Date;

/**
 * Setting aside takes the credits off {@code available} at once, so nobody else can spend them, old apps included.
 * The hold and what became of it are written in the same step as the balance. That is why a repeat changes nothing.
 */
@Component
@Slf4j
public class WalletMongo implements Wallet {

    private static final int KEPT = 200;

    private final MongoTemplate mongoTemplate;
    private final UserCreditService userCredits;
    private final CreditHistory history;
    private final Clock clock;

    @Autowired
    public WalletMongo (MongoTemplate mongoTemplate, UserCreditService userCredits, CreditHistory history) {
        this(mongoTemplate, userCredits, history, Clock.systemUTC());
    }

    WalletMongo (MongoTemplate mongoTemplate, UserCreditService userCredits, CreditHistory history, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.userCredits = userCredits;
        this.history = history;
        this.clock = clock;
    }

    @Override
    public Held hold (String userCode, String jobKey, int credits) {
        if (credits <= 0) {
            throw new IllegalArgumentException("Nothing is free here: the price must be above 0");
        }
        userCredits.createNewUserCredit(userCode);
        Update setAside = update()
                .inc("available", -credits)
                .push("holds", new Hold(jobKey, credits, Date.from(clock.instant())));
        if (change(unknown(userCode, jobKey).and("available").gte(credits), setAside) != null) {
            return Held.HELD;
        }
        UserCredit now = read(userCode);
        if (now.holdOf(jobKey) != null) {
            return Held.HELD;
        }
        return now.settledOf(jobKey) != null ? Held.SETTLED_BEFORE : Held.TOO_FEW;
    }

    @Override
    public Settled take (String userCode, String jobKey) {
        Settled settled = settle(userCode, jobKey, How.TAKEN);
        if (settled == Settled.NOT_FOUND) {
            log.error("[CRITICAL] Job {} was made, but no credits were set aside for it", jobKey);
            return settled;
        }
        writeHistory(userCode, jobKey);
        return settled;
    }

    @Override
    public Settled giveBack (String userCode, String jobKey, int credits) {
        Settled settled = settle(userCode, jobKey, How.RETURNED);
        if (settled != Settled.NOT_FOUND || credits <= 0 || neverHeld(jobKey)) {
            return settled;
        }
        // The job says it was paid. The record of it is lost, so its price goes back, once.
        String grant = "job:" + jobKey;
        userCredits.createNewUserCredit(userCode);
        Update back = settledAs(jobKey, How.RETURNED, credits).inc("available", credits);
        back.push("appliedGrants").slice(-KEPT).each(grant);
        if (change(unknown(userCode, jobKey).and("appliedGrants").ne(grant), back) == null) {
            return Settled.BEFORE;
        }
        log.error("[CRITICAL] The credits set aside for job {} were not found. Returned {} credits", jobKey, credits);
        return Settled.NOW;
    }

    @Override
    public Balance balance (String userCode) {
        UserCredit now = userCredits.createNewUserCredit(userCode);
        int held = now.getHolds() == null ? 0 : now.getHolds().stream().mapToInt(Hold::credits).sum();
        // Before 8.0 a balance could fall below 0 or be empty
        return new Balance(now.getAvailable() == null ? 0 : Math.max(0, now.getAvailable()), held);
    }

    private Settled settle (String userCode, String jobKey, How how) {
        UserCredit before = read(userCode);
        Hold hold = before == null ? null : before.holdOf(jobKey);
        if (hold != null) {
            if (how == How.TAKEN && before.getUtilised() == null) {
                // MongoDB cannot add to null, and the job would try for ever.
                mongoTemplate.updateFirst(Query.query(balanceOf(userCode).and("utilised").is(null)), Update.update("utilised", 0), UserCredit.class);
            }
            Update update = settledAs(jobKey, how, hold.credits())
                    .pull("holds", new Document("job", jobKey))
                    .inc(how == How.TAKEN ? "utilised" : "available", hold.credits());
            if (change(balanceOf(userCode).and("holds.job").is(jobKey), update) != null) {
                return Settled.NOW;
            }
            // Somebody else settled it since we looked.
            before = read(userCode);
        }
        return before != null && before.settledOf(jobKey) != null ? Settled.BEFORE : Settled.NOT_FOUND;
    }

    /** Also on a repeat, because the first try may have stopped before the row was written. */
    private void writeHistory (String userCode, String jobKey) {
        UserCredit now = read(userCode);
        UserCredit.Settled settled = now.settledOf(jobKey);
        Job job = settled == null || settled.how() != How.TAKEN ? null : job(jobKey, "kind");
        if (job != null) {
            history.spent("job:" + jobKey, userCode, settled.credits(), now.getAvailable(),
                    "video".equals(job.getKind()) ? OrderTypeEnum.VIDEO_JOB : OrderTypeEnum.PICTURE_JOB, jobKey);
        }
    }

    /** A job that stopped before its credits were set aside must not earn any. */
    private boolean neverHeld (String jobKey) {
        Job job = job(jobKey, "stage", "outcome");
        return job != null && (job.getStage() == Job.Stage.HOLDING || job.getOutcome() == Job.Outcome.UNPAID);
    }

    private Job job (String jobKey, String... fields) {
        Query query = Query.query(Criteria.where("_id").is(jobKey));
        query.fields().include(fields);
        return mongoTemplate.findOne(query, Job.class);
    }

    private static Update settledAs (String jobKey, How how, int credits) {
        Update update = update();
        update.push("settled").slice(-KEPT).each(new UserCredit.Settled(jobKey, how, credits));
        return update;
    }

    private static Update update () {
        return new Update().set("updated", new Date());
    }

    private UserCredit change (Criteria which, Update update) {
        return mongoTemplate.findAndModify(Query.query(which), update, FindAndModifyOptions.options().returnNew(true), UserCredit.class);
    }

    private UserCredit read (String userCode) {
        return mongoTemplate.findOne(Query.query(balanceOf(userCode)), UserCredit.class);
    }

    private static Criteria unknown (String userCode, String jobKey) {
        return balanceOf(userCode).and("holds.job").ne(jobKey).and("settled.job").ne(jobKey);
    }

    private static Criteria balanceOf (String userCode) {
        return Criteria.where("userCode").is(userCode).and("deleted").is(false);
    }
}
