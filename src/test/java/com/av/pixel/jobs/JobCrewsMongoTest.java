package com.av.pixel.jobs;

import com.av.pixel.dao.User;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

/** The crews of two servers with all their threads, on one real database. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobCrewsMongoTest {

    private static final int USERS = 40;

    private Bench bench;
    private final List<JobWorker> workers = new ArrayList<>();
    /** Item with its stage, and who does it. The last write of a turn gives the item to the next crew, so two stages may meet for a moment */
    private final Map<String, String> inWork = new ConcurrentHashMap<>();
    private final List<String> wrong = new CopyOnWriteArrayList<>();
    private final Set<String> busyServers = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void setUp () {
        bench = new Bench();
    }

    @AfterEach
    void tearDown () throws Exception {
        for (JobWorker worker : workers) {
            worker.stop();
        }
        bench.close();
    }

    /** With 14 threads. Each turn takes a moment, so that two at the same item would meet. */
    private void startServer (String name) {
        Server server = bench.server();
        JobSteps steps = spy(server.steps);
        doAnswer(call -> {
            Job job = call.getArgument(0);
            String me = name + " " + Thread.currentThread().getName();
            String what = job.getId() + " in " + job.getStage();
            String other = inWork.putIfAbsent(what, me);
            if (other != null) {
                wrong.add(what + ": " + me + " and " + other);
            }
            busyServers.add(name);
            try {
                Thread.sleep(15);
                return call.callRealMethod();
            } finally {
                inWork.remove(what, me);
            }
        }).when(steps).turn(any());
        JobWorker worker = new JobWorker(server.store, steps, bench.results, 2);
        workers.add(worker);
        worker.start();
    }

    private void createItems (String effect) {
        String first = Bench.start(bench.server(), effect);
        for (int i = 0; i < USERS; i++) {
            String user = "U" + i;
            bench.mongo.insert(new User().setCode(user));
            Bench.consent(bench.mongo, bench.photos, bench.publisher).give(user, 1);
            bench.mongo.insert(bench.job(first).setId(user + ":x").setUserCode(user).setStage(Stage.HOLDING));
        }
    }

    @Test
    void nobodyGetsAnItemThatSomebodyElseHasAndNoneIsForgotten () throws Exception {
        createItems("two");
        startServer("one");
        startServer("two");
        long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < end && bench.mongo.findAll(Job.class).stream().anyMatch(job -> job.getStage() != Stage.ENDED)) {
            // Slow enough that nobody loses an item because the clock runs
            bench.pass(1);
            Thread.sleep(50);
        }
        List<Job> jobs = bench.mongo.findAll(Job.class);
        assertEquals(USERS + 1, jobs.size());
        assertEquals(List.of(), wrong);
        for (Job job : jobs) {
            assertEquals(Stage.ENDED + " " + Outcome.DONE, job.getStage() + " " + job.getOutcome(), job.getId());
            assertEquals(2, job.getAttempts().size(), job.getId());
        }
        assertEquals(Set.of("one", "two"), busyServers);
        assertEquals(2 * (USERS + 1), bench.engine.requests.size(), "each step is paid for once");
        assertEquals((USERS + 1) * jobs.getFirst().getCredits(), bench.wallet.taken);
        assertTrue(bench.wallet.holds.isEmpty() && bench.wallet.invented == 0);
    }
}
