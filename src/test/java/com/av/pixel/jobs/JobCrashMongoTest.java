package com.av.pixel.jobs;

import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.jobs.Bench.Crash;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.request.v2.StartJobRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stops the server at every single step to the database or to somebody else, once before the step and once after it,
 * and lets another server go on. Needs a real MongoDB, see CreditGrantServiceMongoTest.
 */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobCrashMongoTest {

    private final Queue<Bench> all = new ConcurrentLinkedQueue<>();
    private final Queue<Bench> free = new ConcurrentLinkedQueue<>();

    @AfterEach
    void tearDown () {
        all.forEach(Bench::close);
    }

    @Test
    void oneStep () throws Exception {
        everywhere("one", false, Outcome.DONE, 1, bench -> {
        });
    }

    @Test
    void oneStepWithMessages () throws Exception {
        everywhere("one", true, Outcome.DONE, 1, bench -> {
        });
    }

    @Test
    void twoSteps () throws Exception {
        everywhere("two", false, Outcome.DONE, 2, bench -> {
        });
    }

    @Test
    void twoStepsWithMessages () throws Exception {
        everywhere("two", true, Outcome.DONE, 2, bench -> {
        });
    }

    @Test
    void refusedInTheSecondStep () throws Exception {
        everywhere("two", false, Outcome.REFUSED, 2, bench -> bench.engine.looks.put(Bench.MOVE, new Look(State.REFUSED, null, "content_policy_violation", true)));
    }

    @Test
    void brokenWithoutABackup () throws Exception {
        everywhere("one", true, Outcome.FAILED, 1, bench -> bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "internal_server_error", false)));
    }

    @Test
    void brokenWithABackup () throws Exception {
        everywhere("two-backup", false, Outcome.DONE, 3, bench -> bench.engine.looks.put(Bench.MOVE, new Look(State.BROKEN, null, "internal_server_error", false)));
    }

    /** The cut file is named before it is written, and nobody cuts or pays for the whole clip. */
    @Test
    void aClipThatIsCut () throws Exception {
        everywhere("dance", false, Outcome.DONE, 1, bench -> bench.dance(9000));
        for (Bench bench : all) {
            assertTrue(bench.engine.requests.values().stream().filter(request -> request.work().input().containsKey("video_url"))
                    .allMatch(request -> request.work().input().get("video_url").toString().matches("video/mp4 user/st/.*")));
        }
    }

    /** Whenever a server stops, the user gets the video with its music once. */
    @Test
    void aVideoWithMusic () throws Exception {
        everywhere("one", false, Outcome.DONE, 1, bench -> bench.withMusic("one"));
        for (Bench bench : all) {
            Job job = bench.mongo.findOne(new org.springframework.data.mongodb.core.query.Query(), Job.class);
            assertTrue(job == null || new String(bench.files.all.get(job.getResultKey())).endsWith(" with a beat"));
        }
    }

    /** Servers that stop again and again, at places nobody chose. */
    @Test
    void manyStops () {
        Bench bench = bench();
        for (int seed = 0; seed < 150; seed++) {
            bench.reset();
            Random random = new Random(seed);
            boolean heard = random.nextBoolean();
            bench.engine.losesAnswers = random.nextInt(3);
            if (random.nextInt(3) == 0) {
                bench.engine.looks.put(Bench.MOVE, new Look(random.nextBoolean() ? State.BROKEN : State.REFUSED, null, "code", random.nextBoolean()));
            }
            StartJobRequest request = Bench.request(random.nextBoolean() ? "two" : "two-backup");
            String id = JobStore.key(Bench.USER, request.getId());
            bench.server().service.start(Bench.USER, request);
            for (int stops = random.nextInt(12); stops > 0; stops--) {
                Server server = heard ? bench.heardServer() : bench.server();
                server.fuse.at = 1 + random.nextInt(12);
                server.fuse.after = random.nextBoolean();
                try {
                    bench.finish(server, id);
                } catch (Crash e) {
                    // The next one goes on
                }
            }
            try {
                Job job = bench.finish(heard ? bench.heardServer() : bench.server(), id);
                bench.isSettled(job);
                assertTrue(bench.engine.count(Bench.PAINT) <= 2 && bench.engine.count(Bench.MOVE) <= 2 && bench.engine.count(Bench.OTHER) <= 2, "paid too often");
                assertTrue(job.getEnded().getTime() - job.getCreated().getTime() < 45 * 60_000, "it took too long");
            } catch (AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage(), e);
            }
        }
    }

    /** @param submits how often something is paid when nothing goes wrong */
    private void everywhere (String effect, boolean heard, Outcome outcome, int submits, Consumer<Bench> world) throws Exception {
        Bench one = bench();
        int steps = run(one, effect, heard, outcome, submits, world, -1, false);
        free.add(one);
        assertTrue(steps > 25, "only " + steps + " steps were found");
        List<Callable<Void>> runs = new ArrayList<>();
        for (int i = 2; i < 2 * steps + 2; i++) {
            int at = i / 2;
            boolean after = i % 2 == 1;
            runs.add(() -> {
                // Each thread has a world of its own
                Bench bench = bench();
                try {
                    run(bench, effect, heard, outcome, submits, world, at, after);
                } catch (AssertionError e) {
                    throw new AssertionError("stopped " + (after ? "after" : "before") + " step " + at + " of " + steps + ": " + e.getMessage(), e);
                } finally {
                    free.add(bench);
                }
                return null;
            });
        }
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (Future<Void> run : threads.invokeAll(runs)) {
                run.get();
            }
        }
    }

    private Bench bench () {
        Bench bench = free.poll();
        if (bench == null) {
            bench = new Bench();
            all.add(bench);
        }
        return bench;
    }

    private int run (Bench bench, String effect, boolean heard, Outcome outcome, int submits, Consumer<Bench> world, int at, boolean after) {
        bench.reset();
        world.accept(bench);
        Server first = heard ? bench.heardServer() : bench.server();
        Server second = heard ? bench.heardServer() : bench.server();
        first.fuse.at = at;
        first.fuse.after = after;
        StartJobRequest request = effect.startsWith("dance") ? Bench.danceRequest(effect) : Bench.request(effect);
        String id = JobStore.key(Bench.USER, request.getId());
        try {
            first.service.start(Bench.USER, request);
            bench.finish(first, id);
        } catch (Crash e) {
            assertTrue(at > 0);
        }
        Job job = bench.job(id);
        if (job == null) {
            // Stopped before anything was written: then nothing happened at all
            assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits());
            assertEquals(0, bench.engine.requests.size());
        } else {
            job = bench.finish(second, id);
            assertEquals(outcome, job.getOutcome());
            bench.isSettled(job);
            int sent = bench.engine.requests.size();
            assertTrue(sent >= submits && sent <= submits + (at > 0 ? 1 : 0), "paid " + sent + " times");
            assertTrue(bench.engine.count(Bench.PAINT) <= 2 && bench.engine.count(Bench.MOVE) <= 2 && bench.engine.count(Bench.OTHER) <= 2);
            assertEquals(outcome == Outcome.DONE ? 0 : 1, bench.tries.ended.size());
            if (outcome == Outcome.DONE) {
                assertEquals("video/mp4", bench.files.types.get(job.getResultKey()));
                assertTrue(bench.files.all.containsKey(job.getPosterKey()));
            }
        }
        // The user can go on
        int count = first.fuse.count;
        assertEquals(Stage.READY, bench.job(Bench.start(second, "one")).getStage());
        return count;
    }
}
