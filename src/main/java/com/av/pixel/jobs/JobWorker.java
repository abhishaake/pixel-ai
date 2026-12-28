package com.av.pixel.jobs;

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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A few threads of our own that move jobs forward. Not @Scheduled: those share one thread with old work, and one that
 * hangs would stop all jobs.
 */
@Component
@Slf4j
public class JobWorker {

    private static final Duration FINISH_TURN = Duration.ofSeconds(30);

    private final JobStore store;
    private final JobSteps steps;
    private final ResultCheck resultCheck;
    private final int count;
    private final CountDownLatch stopping = new CountDownLatch(1);
    private final List<Thread> threads = new ArrayList<>();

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
        for (int i = 1; i <= count; i++) {
            threads.add(Thread.ofPlatform().name("job-worker-" + i).daemon().start(this::run));
        }
        log.info("{} job workers", threads.size());
    }

    /** Claims nothing new and lets the turns that run come to their end. What does not is repeated by another server. */
    @PreDestroy
    public void stop () throws InterruptedException {
        stopping.countDown();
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

    private void run () {
        while (stopping.getCount() > 0) {
            boolean worked = false;
            try {
                worked = turn();
            } catch (Throwable e) {
                // The database is away, or we ran out of memory. This thread must go on in any case
                log.error("A job worker could not work: {}", e.getClass().getSimpleName());
            }
            try {
                if (!worked && stopping.await(1, TimeUnit.SECONDS)) {
                    return;
                }
            } catch (InterruptedException e) {
                // Nobody stops us in this way
            }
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
                steps.failed(job);
            } catch (TurnLost lost) {
                log.info("Another worker has job {}", job.getId());
            }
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
