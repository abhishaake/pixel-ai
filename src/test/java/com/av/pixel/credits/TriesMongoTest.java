package com.av.pixel.credits;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class TriesMongoTest {

    private MoneyBench bench;
    private Tries tries;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        tries = new TriesMongo(bench.mongo, bench.clock);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void stopsAfterFiveRefusedAndStartsAgainTheNextDay () {
        for (int i = 0; i < 4; i++) {
            tries.ended("P1", "P1:" + i, true, 0);
        }
        tries.ended("P1", "P1:failed", false, 0);
        assertFalse(tries.reached("P1"));
        tries.ended("P1", "P1:5", true, 0);
        assertTrue(tries.reached("P1"));
        assertFalse(tries.reached("P2"));
        bench.clock.move(Duration.ofHours(12));
        assertFalse(tries.reached("P1"));
    }

    @Test
    void stopsAfterTenOfAnyKind () {
        for (int i = 0; i < 9; i++) {
            tries.ended("P1", "P1:" + i, i < 4, 0);
        }
        assertFalse(tries.reached("P1"));
        tries.ended("P1", "P1:9", false, 0);
        assertTrue(tries.reached("P1"));
    }

    @Test
    void stopsAfterSixDollars () {
        tries.ended("P1", "P1:a", false, 5_999_999);
        assertFalse(tries.reached("P1"));
        tries.ended("P1", "P1:b", false, 1);
        assertTrue(tries.reached("P1"));
    }

    @Test
    void ideasAndHelpHaveTheirOwnNumbersAlsoAtTheSameMoment () throws Exception {
        // A row from before these fields were there
        bench.mongo.getCollection("user_tries").insertOne(new Document("_id", "P1:2027-01-10").append("all", 1));
        List<Callable<Boolean>> ideas = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            ideas.add(() -> tries.idea("P1"));
        }
        assertEquals(60, atOnce(ideas).stream().filter(may -> may).count());
        assertFalse(tries.idea("P1"));
        assertTrue(tries.idea("P2"));
        for (int i = 0; i < 5; i++) {
            assertTrue(tries.help("P1"));
        }
        assertFalse(tries.help("P1"));
        assertFalse(tries.reached("P1"), "neither stops the effects");
        bench.clock.move(Duration.ofHours(12));
        assertTrue(tries.idea("P1") && tries.help("P1"));
    }

    @Test
    void betterWordsHaveTheNumberOfWhoeverAsks () {
        for (int i = 0; i < 5; i++) {
            assertTrue(tries.better("G1", 5) && tries.better("P1", 20));
        }
        assertFalse(tries.better("G1", 5));
        assertTrue(tries.better("G1", 20), "with credits it goes on");
        assertTrue(tries.better("P1", 20) && tries.idea("G1") && !tries.reached("G1"));
        assertFalse(tries.better("P2", 0), "0 switches it off");
        bench.clock.move(Duration.ofHours(12));
        assertTrue(tries.better("G1", 5));
    }

    @Test
    void oneJobCountsOnceAlsoAtTheSameMomentAndAfterMidnight () throws Exception {
        List<Callable<Void>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> {
                tries.ended("P1", "P1:a", true, 100);
                return null;
            });
        }
        atOnce(calls);
        bench.clock.move(Duration.ofHours(12));
        tries.ended("P1", "P1:a", true, 100);
        List<UserTries> all = bench.mongo.findAll(UserTries.class);
        assertEquals(1, all.size());
        assertEquals(List.of(1, 1, 100L), List.of(all.getFirst().getRefused(), all.getFirst().getAll(), all.getFirst().getMicros()));
    }
}
