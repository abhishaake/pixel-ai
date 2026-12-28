package com.av.pixel.credits;

import com.av.pixel.credits.SpendLimit.Full;
import com.av.pixel.credits.SpendLimit.Reserved;
import com.av.pixel.jobs.EffectTests;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class SpendLimitMongoTest {

    private static final String DAY = "2027-01-10";
    private static final Reserved COUNTED = new Reserved(DAY, null);

    private MoneyBench bench;
    private SpendLimit limit;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        limit = new SpendLimitMongo(bench.mongo, new BigDecimal("20"), bench.clock);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void manyAtOnceStayWithinTheDay () throws Exception {
        List<Callable<Reserved>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String user = "P" + i;
            calls.add(() -> limit.reserve(user + ":a", user, 1_500_000));
        }
        List<Reserved> answers = atOnce(calls);
        assertEquals(13, answers.stream().filter(COUNTED::equals).count());
        assertEquals(27, answers.stream().filter(new Reserved(null, Full.DAY)::equals).count());
        assertEquals(19_500_000, day(DAY).getSpent());
    }

    @Test
    void oneJobCountsOnceAlsoAtTheSameMomentAndAfterMidnight () throws Exception {
        List<Callable<Reserved>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> limit.reserve("P1:a", "P1", 2_000_000));
        }
        assertEquals(List.of(COUNTED), atOnce(calls).stream().distinct().toList());
        bench.clock.move(Duration.ofHours(12));
        assertEquals(COUNTED, limit.reserve("P1:a", "P1", 2_000_000));
        assertEquals(2_000_000, day(DAY).getSpent());
        assertNull(day("2027-01-11"));
        assertEquals("2027-01-11", limit.reserve("P1:b", "P1", 2_000_000).day());
    }

    @Test
    void oneUserGetsAQuarterAlsoWithManyAtOnce () throws Exception {
        List<Callable<Reserved>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String job = "P1:" + i;
            calls.add(() -> limit.reserve(job, "P1", 1_000_000));
        }
        List<Reserved> answers = atOnce(calls);
        assertEquals(5, answers.stream().filter(COUNTED::equals).count());
        assertEquals(15, answers.stream().filter(new Reserved(null, Full.USER)::equals).count());
        assertEquals(Full.USER, limit.full("P1", 1));
        assertNull(limit.full("P2", 5_000_000));
        assertEquals(Full.USER, limit.full("P2", 5_000_001));
        assertEquals(new Reserved(null, Full.USER), limit.reserve("P2:a", "P2", 5_000_001));
        assertEquals(COUNTED, limit.reserve("P2:b", "P2", 5_000_000));
    }

    @Test
    void theTrueCostReplacesTheReservedOneOnce () throws Exception {
        limit.reserve("P1:a", "P1", 3_000_000);
        limit.reserve("P1:b", "P1", 1_000_000);
        List<Callable<Void>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> {
                limit.correct("P1:a", DAY, 500_000);
                return null;
            });
        }
        atOnce(calls);
        assertEquals(1_500_000, day(DAY).getSpent());
        assertEquals(1_500_000L, day(DAY).getUsers().get("P1"));
        // A backup attempt can cost more than was reserved. The job stays counted.
        limit.correct("P1:b", DAY, 1_200_000);
        assertEquals(1_700_000, day(DAY).getSpent());
        assertEquals(COUNTED, limit.reserve("P1:a", "P1", 3_000_000));
        limit.correct("P1:unknown", DAY, 9);
        limit.correct("P1:a", null, 9);
        limit.correct("P1:a", "2026-01-01", 9);
        assertEquals(1_700_000, day(DAY).getSpent());
    }

    @Test
    void findsTheDayWhenNobodyWroteItDown () {
        limit.reserve("P1:a", "P1", 3_000_000);
        bench.clock.move(Duration.ofHours(12));
        limit.correct("P1:a", null, 0);
        assertEquals(0, day(DAY).getSpent());
    }

    @Test
    void theCorrectionGoesToTheDayOfTheJob () {
        limit.reserve("P1:a", "P1", 3_000_000);
        bench.clock.move(Duration.ofHours(12));
        limit.correct("P1:a", DAY, 0);
        assertEquals(0, day(DAY).getSpent());
        assertNull(day("2027-01-11"));
    }

    @Test
    void tellsUsAtEightyAndAtOneHundredPercentOnce () {
        for (int i = 0; i < 3; i++) {
            limit.reserve("P" + i + ":a", "P" + i, 5_000_000);
        }
        assertEquals(List.of(), day(DAY).getAlerts());
        limit.reserve("P3:a", "P3", 1_000_000);
        assertEquals(List.of(80), day(DAY).getAlerts());
        limit.correct("P3:a", DAY, 0);
        limit.reserve("P4:a", "P4", 2_000_000);
        assertEquals(List.of(80), day(DAY).getAlerts());
        // Nobody fills it to the last cent, so sending somebody away counts too
        assertEquals(Full.DAY, limit.full("P5", 4_000_000));
        assertEquals(Full.DAY, limit.full("P5", 4_000_000));
        assertEquals(List.of(80, 100), day(DAY).getAlerts());
    }

    /** They have a limit of their own, see EffectTests. */
    @Test
    void testsOfTheAdminPageMayUseTheWholeDay () {
        assertNull(limit.full(EffectTests.USER, 20_000_000));
        assertEquals(COUNTED, limit.reserve("t:a", EffectTests.USER, 12_000_000));
        assertEquals(COUNTED, limit.reserve("t:b", EffectTests.USER, 8_000_000));
        assertEquals(Full.DAY, limit.full(EffectTests.USER, 1));
        assertEquals(new Reserved(null, Full.DAY), limit.reserve("t:c", EffectTests.USER, 1));
    }

    @Test
    void smallOnesAreOnlyInTheSums () throws Exception {
        limit.reserve("P1:a", "P1", 4_000_000);
        List<Callable<Reserved>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> limit.reserveSmall("P1", 100_000));
        }
        List<Reserved> answers = atOnce(calls);
        assertEquals(10, answers.stream().filter(COUNTED::equals).count(), "a quarter of the day");
        assertEquals(10, answers.stream().filter(new Reserved(null, Full.USER)::equals).count());
        limit.correctSmall(DAY, "P1", 100_000, 130);
        assertEquals(4_900_130, day(DAY).getSpent());
        assertEquals(4_900_130L, day(DAY).getUsers().get("P1"));
        assertEquals(1, day(DAY).getJobs().size());
        limit.reserve("P2:a", "P2", 5_000_000);
        limit.reserve("P3:a", "P3", 5_000_000);
        limit.reserve("P4:a", "P4", 5_000_000);
        assertEquals(new Reserved(null, Full.DAY), limit.reserveSmall("P5", 100_000));
        assertEquals(List.of(80, 100), day(DAY).getAlerts());
        assertThrows(IllegalArgumentException.class, () -> limit.reserveSmall("P1.x", 1));
    }

    @Test
    void aJobWithoutACostIsAMistake () {
        assertThrows(IllegalArgumentException.class, () -> limit.reserve("P1:a", "P1", 0));
        assertThrows(IllegalArgumentException.class, () -> limit.reserve("P1:a", "P1.x", 1));
    }

    @Test
    void aLimitOfZeroStopsAllWork () {
        assertEquals(Full.DAY, new SpendLimitMongo(bench.mongo, BigDecimal.ZERO, bench.clock).full("P1", 1));
        assertEquals(Full.DAY, new SpendLimitMongo(bench.mongo, BigDecimal.ZERO, bench.clock).reserve("P1:a", "P1", 1).full());
    }

    private SpendDay day (String id) {
        return bench.mongo.findById(id, SpendDay.class);
    }
}
