package com.av.pixel.credits;

import com.av.pixel.credits.Wallet.Settled;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserCredit.Hold;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.enums.VideoEffectJobStatusEnum;
import com.av.pixel.jobs.Job;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;

/** Settles credits that nobody else will, because the work behind them is over or gone: takes them if it was delivered. */
@Component
@Slf4j
public class HoldSweep {

    static final Duration FORGOTTEN = Duration.ofHours(1);
    /** The old video company may take long. After a day nobody waits any more. */
    static final Duration OLD_VIDEO = Duration.ofHours(24);

    private final MongoTemplate mongoTemplate;
    private final Wallet wallet;
    private final V1Payments v1Payments;
    private final Clock clock;

    @Autowired
    public HoldSweep (MongoTemplate mongoTemplate, Wallet wallet, V1Payments v1Payments) {
        this(mongoTemplate, wallet, v1Payments, Clock.systemUTC());
    }

    HoldSweep (MongoTemplate mongoTemplate, Wallet wallet, V1Payments v1Payments, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.wallet = wallet;
        this.v1Payments = v1Payments;
        this.clock = clock;
    }

    // fixedRate, because all fixedDelay jobs share one thread here and one that hangs would stop this one too
    @Scheduled(fixedRate = 300_000, initialDelay = 60_000)
    public void run () {
        Date limit = Date.from(clock.instant().minus(FORGOTTEN));
        Query query = Query.query(Criteria.where("holds.at").lt(limit).and("deleted").is(false));
        for (UserCredit credit : mongoTemplate.find(query, UserCredit.class)) {
            for (Hold hold : credit.getHolds()) {
                if (hold.at().before(limit)) {
                    sweep(credit.getUserCode(), hold);
                }
            }
        }
    }

    private void sweep (String userCode, Hold hold) {
        try {
            if (isWaitedFor(hold)) {
                return;
            }
            if (takeDelivered(userCode, hold)) {
                log.error("[CRITICAL] {} credits were still set aside for {}, which was delivered. Took them instead of returning them", hold.credits(), hold.job());
            } else if (wallet.giveBack(userCode, hold.job(), hold.credits()) == Settled.NOW) {
                log.error("[CRITICAL] {} credits were still set aside for {}, which is over. Returned them", hold.credits(), hold.job());
            }
        } catch (Exception e) {
            // One bad record must not stop the others.
            log.error("[CRITICAL] Credits set aside for {} could not be settled: {}", hold.job(), e.getClass().getSimpleName());
        }
    }

    private boolean isWaitedFor (Hold hold) {
        if (hold.job().startsWith(V1Payments.KEY)) {
            return hold.at().toInstant().isAfter(clock.instant().minus(OLD_VIDEO))
                    && mongoTemplate.exists(Query.query(Criteria.where("hold").is(hold.job())
                    .and("status").is(VideoEffectJobStatusEnum.PENDING)), VideoEffectJob.class);
        }
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(hold.job())
                .and("stage").ne(Job.Stage.ENDED)), Job.class);
    }

    /** @return false when nothing was delivered for these credits */
    private boolean takeDelivered (String userCode, Hold hold) {
        if (!hold.job().startsWith(V1Payments.KEY)) {
            boolean done = mongoTemplate.exists(Query.query(Criteria.where("_id").is(hold.job())
                    .and("stage").is(Job.Stage.ENDED).and("outcome").is(Job.Outcome.DONE)), Job.class);
            if (done) {
                wallet.take(userCode, hold.job());
            }
            return done;
        }
        VideoEffectJob video = mongoTemplate.findOne(Query.query(Criteria.where("hold").is(hold.job())
                .and("status").is(VideoEffectJobStatusEnum.COMPLETED)), VideoEffectJob.class);
        if (video != null) {
            v1Payments.take(userCode, hold.job(), hold.credits(), OrderTypeEnum.VIDEO_EFFECT, video.getGenerationId());
            return true;
        }
        Generations picture = mongoTemplate.findOne(Query.query(Criteria.where("hold").is(hold.job())), Generations.class);
        if (picture != null) {
            v1Payments.take(userCode, hold.job(), hold.credits(), OrderTypeEnum.IMAGE_GENERATION, picture.getId().toString());
        }
        return picture != null;
    }
}
