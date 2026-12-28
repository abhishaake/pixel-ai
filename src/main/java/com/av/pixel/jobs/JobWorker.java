package com.av.pixel.jobs;

import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobStore.TurnLost;
import com.av.pixel.safety.ResultCheck;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Threads of our own that move jobs forward. Not @Scheduled: those share one thread with old work, and one that
 * hangs would stop all jobs. They are divided into crews, so that nobody waits for work of another kind: when the AI
 * company is slow, what it has already made is still finished.
 */
@Component
@Slf4j
public class JobWorker {

    private static final Duration FINISH_TURN = Duration.ofSeconds(30);

    /** Who does which stages. For each of {@code jobs.workers} there are so many. */
    enum Crew {
        /** Only the database, so credits are never kept waiting */
        CREDITS(1, JobStore.WAITS_LONGEST, Stage.HOLDING, Stage.ENDING, Stage.ENDED),
        /** Mostly waits for short answers of the AI company, which needs no memory. In turn, or new items would not be sent while old ones are made */
        ASKING(4, JobStore.WAITS_LONGEST, Stage.READY, Stage.SENDING, Stage.WAITING),
        /** Holds a whole video in memory, and the company can be slow with it */
        FETCHING(1, JobStore.CREATED_FIRST, Stage.COLLECTING),
        /** Holds a whole video in memory, and runs ffmpeg. That lets in only two, see Ffmpeg */
        FINISHING(1, JobStore.CREATED_FIRST, Stage.CHECKING, Stage.STORING);

        private final int each;
        private final String first;
        private final Set<Stage> stages;

        Crew (int each, String first, Stage... stages) {
            this.each = each;
            this.first = first;
            this.stages = Set.of(stages);
        }
    }

    /** One crew of this server. */
    private static class Team {
        private final Crew crew;
        /** Only one looks for work. When there is none, the others would find nothing either */
        private final Semaphore lookout = new Semaphore(1, true);
        /** Rung when another crew may have left work for this one */
        private final Semaphore bell = new Semaphore(0);

        Team (Crew crew) {
            this.crew = crew;
        }

        void ring () {
            if (bell.availablePermits() == 0) {
                bell.release();
            }
        }
    }

    private final JobStore store;
    private final JobSteps steps;
    private final ResultCheck resultCheck;
    private final int count;
    private final CountDownLatch stopping = new CountDownLatch(1);
    private final List<Thread> threads = new ArrayList<>();
    private final List<Team> teams = Arrays.stream(Crew.values()).map(Team::new).toList();

    public JobWorker (JobStore store, JobSteps steps, ResultCheck resultCheck, @Value("${jobs.workers:4}") int count) {
        this.store = store;
        this.steps = steps;
        this.resultCheck = resultCheck;
        this.count = count;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start () {
        if (!resultCheck.canCheckVideos()) {
            log.error("[CRITICAL] This server cannot look inside videos (is ffmpeg installed?). It refuses them");
        }
        if (stopping.getCount() == 0 || !threads.isEmpty()) {
            return;
        }
        for (Team team : teams) {
            for (int i = 1; i <= count * team.crew.each; i++) {
                threads.add(Thread.ofPlatform().name("job-worker-" + team.crew.name().toLowerCase(Locale.ROOT) + "-" + i).daemon().start(() -> run(team)));
            }
        }
        log.info("{} job workers", threads.size());
    }

    /** Claims nothing new and lets the turns that run come to their end. What does not is repeated by another server. */
    @PreDestroy
    public void stop () throws InterruptedException {
        stopping.countDown();
        teams.forEach(Team::ring);
        List<Thread> running;
        synchronized (this) {
            running = List.copyOf(threads);
        }
        long end = System.nanoTime() + FINISH_TURN.toNanos();
        for (Thread thread : running) {
            long left = (end - System.nanoTime()) / 1_000_000;
            if (left > 0) {
                thread.join(left);
            }
        }
    }

    /** @return how many threads a server has with this number of workers */
    static int threads (int count) {
        return Arrays.stream(Crew.values()).mapToInt(crew -> crew.each * count).sum();
    }

    private void run (Team team) {
        while (stopping.getCount() > 0) {
            try {
                Job job = next(team);
                if (job != null) {
                    run(job);
                }
            } catch (Throwable e) {
                // We ran out of memory, or something nobody thought of. This thread must go on in any case
                log.error("A job worker could not work: {}", e.getClass().getSimpleName());
                sleep(team);
            }
        }
    }

    /** Waits up to a second when there is nothing to do. @return null then */
    private Job next (Team team) {
        team.lookout.acquireUninterruptibly();
        try {
            if (stopping.getCount() == 0) {
                return null;
            }
            // Before looking: what is left for us after this rings again
            team.bell.drainPermits();
            Job job = null;
            try {
                job = store.claim(team.crew.stages, team.crew.first);
            } catch (RuntimeException e) {
                log.error("A job worker could not look for work: {}", e.getClass().getSimpleName());
            }
            if (job == null) {
                sleep(team);
            }
            return job;
        } finally {
            team.lookout.release();
        }
    }

    private void sleep (Team team) {
        try {
            if (stopping.getCount() > 0) {
                team.bell.tryAcquire(1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            // Nobody stops us in this way
        }
    }

    /** One stage of one job. @return false when no job is due */
    boolean turn () {
        Job job = store.claim();
        if (job == null) {
            return false;
        }
        run(job);
        return true;
    }

    /** One stage of this job, which must have been claimed. */
    void run (Job job) {
        try {
            steps.turn(job);
        } catch (TurnLost e) {
            log.info("Another worker has job {}", job.getId());
        } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
            // Only the kind of error: its text can repeat links or answers of others
            log.error("Job {} stopped in stage {}, try {}: {}", job.getId(), job.getStage(), job.getTries(), where(e));
            try {
                steps.failed(job, e);
            } catch (TurnLost lost) {
                log.info("Another worker has job {}", job.getId());
            }
        } finally {
            // The next stage usually belongs to another crew
            teams.forEach(Team::ring);
        }
    }

    private static String where (Throwable e) {
        for (StackTraceElement line : e.getStackTrace()) {
            if (line.getClassName().startsWith("com.av.pixel")) {
                return e.getClass().getSimpleName() + " in " + line.getFileName() + ":" + line.getLineNumber();
            }
        }
        return e.getClass().getSimpleName();
    }
}
