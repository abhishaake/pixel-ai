package com.av.pixel.credits;

import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.credits.Wallet.Held;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.enums.VideoEffectJobStatusEnum;
import com.av.pixel.jobs.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class HoldSweepMongoTest {

    private MoneyBench bench;
    private HoldSweep sweep;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        sweep = new HoldSweep(bench.mongo, bench.wallet, bench.payments, bench.clock);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void returnsOnlyWhatIsOldAndOver () {
        bench.user("P1", 100);
        bench.user("P2", 100);
        bench.job("P1:ended", "video", Job.Stage.ENDED, Job.Outcome.FAILED);
        bench.job("P1:works", "video", Job.Stage.WAITING, null);
        bench.wallet.hold("P1", "P1:ended", 10);
        bench.wallet.hold("P1", "P1:missing", 20);
        bench.wallet.hold("P1", "P1:works", 30);
        bench.clock.move(Duration.ofMinutes(59));
        bench.wallet.hold("P1", "P1:young", 1);
        bench.wallet.hold("P2", "P2:young", 1);
        sweep.run();
        assertEquals(new Balance(39, 61), bench.wallet.balance("P1"));

        bench.clock.move(Duration.ofMinutes(2));
        sweep.run();
        sweep.run();
        assertEquals(new Balance(69, 31), bench.wallet.balance("P1"));
        assertNotNull(bench.credit("P1").holdOf("P1:works"));
        assertNotNull(bench.credit("P1").holdOf("P1:young"));
        assertEquals(new Balance(99, 1), bench.wallet.balance("P2"));
    }

    @Test
    void waitsADayForAVideoOfAnOldApp () {
        bench.user("P1", 100);
        bench.wallet.hold("P1", "v1:waits", 10);
        bench.wallet.hold("P1", "v1:crashed", 20);
        bench.mongo.insert(new VideoEffectJob().setUserCode("P1").setHold("v1:waits").setStatus(VideoEffectJobStatusEnum.PENDING));
        bench.clock.move(Duration.ofHours(2));
        sweep.run();
        assertEquals(new Balance(90, 10), bench.wallet.balance("P1"));
        bench.clock.move(Duration.ofHours(23));
        sweep.run();
        assertEquals(new Balance(100, 0), bench.wallet.balance("P1"));
        assertNull(bench.credit("P1").holdOf("v1:waits"));
    }

    @Test
    void takesWhatWasDelivered () {
        bench.user("P1", 1000);
        bench.job("P1:done", "video", Job.Stage.ENDED, Job.Outcome.DONE);
        bench.wallet.hold("P1", "P1:done", 100);
        bench.wallet.hold("P1", "v1:video", 200);
        bench.mongo.insert(new VideoEffectJob().setUserCode("P1").setHold("v1:video").setStatus(VideoEffectJobStatusEnum.COMPLETED).setGenerationId("g1"));
        bench.wallet.hold("P1", "v1:picture", 10);
        Generations picture = bench.mongo.insert(new Generations().setUserCode("P1").setHold("v1:picture"));
        bench.wallet.hold("P1", "v1:failed", 5);
        bench.mongo.insert(new VideoEffectJob().setUserCode("P1").setHold("v1:failed").setStatus(VideoEffectJobStatusEnum.FAILED));
        bench.clock.move(Duration.ofMinutes(61));
        sweep.run();
        sweep.run();
        assertEquals(new Balance(690, 0), bench.wallet.balance("P1"));
        assertEquals(310, bench.credit("P1").getUtilised());
        assertEquals(Set.of("VIDEO_JOB P1:done 100", "VIDEO_EFFECT g1 200", "IMAGE_GENERATION " + picture.getId() + " 10"), bench.rows().stream()
                .map(row -> row.getOrderType() + " " + row.getOrderId() + " " + row.getCreditsInvolved()).collect(Collectors.toSet()));
    }

    /** Only possible while the database has two balances for one user. The other one must not get the credits as a gift. */
    @Test
    void neverReturnsWhatWasDelivered () {
        bench.mongo.indexOps(UserCredit.class).dropIndex("userCode_unique");
        bench.user("P1", 10);
        bench.user("P1", 500);
        bench.job("P1:done", "video", Job.Stage.ENDED, Job.Outcome.DONE);
        assertEquals(Held.HELD, bench.wallet.hold("P1", "P1:done", 200), "on the second balance, while taking looks at the first");
        bench.clock.move(Duration.ofMinutes(61));
        sweep.run();
        assertEquals(310, bench.mongo.findAll(UserCredit.class).stream().mapToInt(UserCredit::getAvailable).sum());
    }

    /** All fixedDelay jobs share one thread. The old video code on it can hang. */
    @Test
    void doesNotWaitForOtherJobs () throws Exception {
        Scheduled when = HoldSweep.class.getMethod("run").getAnnotation(Scheduled.class);
        assertEquals(List.of(300_000L, 60_000L, -1L), List.of(when.fixedRate(), when.initialDelay(), when.fixedDelay()));
    }
}
