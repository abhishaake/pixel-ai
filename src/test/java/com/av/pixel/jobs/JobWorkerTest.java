package com.av.pixel.jobs;

import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.safety.ResultCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** Who does which work, with a list instead of the database. */
class JobWorkerTest {

    /** Gives jobs away as the database does, each to one worker. */
    private static class ListStore extends JobStore {

        private final List<Job> free = new ArrayList<>();
        private final List<Set<Stage>> asked = new CopyOnWriteArrayList<>();
        private volatile boolean isAway;

        ListStore () {
            super(null, Clock.systemUTC());
        }

        synchronized void add (Job job) {
            free.add(job);
        }

        @Override
        Job claim (Collection<Stage> stages, String first) {
            asked.add(EnumSet.copyOf(stages));
            if (isAway) {
                throw new IllegalStateException("no database");
            }
            synchronized (this) {
                Job job = free.stream().filter(one -> stages.contains(one.getStage()))
                        .min(Comparator.comparing(CREATED_FIRST.equals(first) ? Job::getCreated : Job::getDue)).orElse(null);
                free.remove(job);
                return job;
            }
        }
    }

    private final ListStore store = new ListStore();
    private final CountDownLatch companyAnswers = new CountDownLatch(1);
    private JobWorker worker;

    @AfterEach
    void stop () throws Exception {
        companyAnswers.countDown();
        if (worker != null) {
            worker.stop();
        }
    }

    private void start (int count, Consumer<Job> turn) {
        JobSteps steps = mock(JobSteps.class);
        doAnswer(call -> {
            turn.accept(call.getArgument(0));
            return null;
        }).when(steps).turn(any());
        worker = new JobWorker(store, steps, mock(ResultCheck.class), count);
        worker.start();
    }

    private static Job job (String id, Stage stage, long created) {
        return new Job().setId(id).setStage(stage).setCreated(new Date(created)).setDue(new Date(created));
    }

    private static long threads () {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().startsWith("job-worker")).count();
    }

    private void waitForCompany () {
        try {
            companyAnswers.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void whileTheCompanyIsSlowEverythingElseGoesOn () throws Exception {
        CountDownLatch others = new CountDownLatch(4);
        for (int i = 0; i < 60; i++) {
            store.add(job("w" + i, Stage.WAITING, i));
        }
        for (Stage stage : List.of(Stage.HOLDING, Stage.COLLECTING, Stage.STORING, Stage.ENDING)) {
            store.add(job(stage.name(), stage, 1000));
        }
        start(1, job -> {
            if (job.getStage() == Stage.WAITING) {
                waitForCompany();
            } else {
                others.countDown();
            }
        });
        assertTrue(others.await(5, TimeUnit.SECONDS), "somebody waits for the company who need not");
    }

    @Test
    void aSlowFileServerStopsNobodyWhoseFileIsHere () throws Exception {
        CountDownLatch others = new CountDownLatch(3);
        for (int i = 0; i < 20; i++) {
            store.add(job("c" + i, Stage.COLLECTING, i));
        }
        for (Stage stage : List.of(Stage.READY, Stage.CHECKING, Stage.STORING)) {
            store.add(job(stage.name(), stage, 1000));
        }
        start(1, job -> {
            if (job.getStage() == Stage.COLLECTING) {
                waitForCompany();
            } else {
                others.countDown();
            }
        });
        assertTrue(others.await(5, TimeUnit.SECONDS));
    }

    @Test
    void whoCameFirstIsFinishedFirst () throws Exception {
        List<String> order = new CopyOnWriteArrayList<>();
        CountDownLatch all = new CountDownLatch(10);
        for (int i : new int[]{7, 3, 9, 1, 5, 0, 8, 2, 6, 4}) {
            // Waiting for their turn does not follow the order in which they came
            store.add(job("" + i, Stage.STORING, i).setDue(new Date(100 - i)));
        }
        start(1, job -> {
            order.add(job.getId());
            all.countDown();
        });
        assertTrue(all.await(5, TimeUnit.SECONDS));
        assertEquals("0123456789", String.join("", order));
    }

    /** Every pause between two stages would be added to every item. */
    @Test
    void theNextStageBeginsAtOnceAlthoughAnotherCrewDoesIt () throws Exception {
        List<Stage> way = List.of(Stage.HOLDING, Stage.READY, Stage.WAITING, Stage.COLLECTING, Stage.CHECKING, Stage.STORING, Stage.ENDING);
        int rounds = 20;
        CountDownLatch done = new CountDownLatch(rounds);
        start(1, job -> {
            int next = way.indexOf(job.getStage()) + 1;
            if (next == way.size()) {
                done.countDown();
                next = 0;
            }
            if (done.getCount() > 0) {
                store.add(job("one", way.get(next), 1));
            }
        });
        long begin = System.nanoTime();
        store.add(job("one", Stage.HOLDING, 1));
        assertTrue(done.await(20, TimeUnit.SECONDS));
        long millis = (System.nanoTime() - begin) / 1_000_000;
        assertTrue(millis < 10_000, rounds + " items with five changes of the crew took " + millis + " ms");
    }

    @Test
    void everyStageHasExactlyOneCrew () throws Exception {
        start(1, job -> {
        });
        for (int i = 0; i < 100 && Set.copyOf(store.asked).size() < JobWorker.Crew.values().length; i++) {
            Thread.sleep(20);
        }
        List<Stage> stages = Set.copyOf(store.asked).stream().flatMap(Set::stream).toList();
        assertEquals(Stage.values().length, stages.size(), "a stage has two crews: " + stages);
        assertEquals(EnumSet.allOf(Stage.class), Set.copyOf(stages));
    }

    @Test
    void theOneSettingSaysHowMany () throws Exception {
        start(2, job -> {
        });
        assertEquals(14, threads());
        assertEquals(14, JobWorker.threads(2));
        worker.stop();
        assertEquals(0, threads());
        worker.start();
        assertEquals(0, threads(), "stopped is stopped");
        store.asked.clear();
        start(0, job -> {
        });
        assertEquals(0, threads());
        assertTrue(store.asked.isEmpty(), "0 means that this server makes nothing");
    }

    /** With many threads and nothing to do, the database must not be asked by each of them. */
    @Test
    void whoHasNothingToDoAsksOnceASecond () throws Exception {
        start(4, job -> {
        });
        Thread.sleep(500);
        store.asked.clear();
        Thread.sleep(3000);
        var each = store.asked.stream().collect(Collectors.groupingBy(stages -> stages, Collectors.counting()));
        assertEquals(4, each.size());
        assertTrue(each.values().stream().allMatch(times -> times <= 4), each.toString());
    }

    @Test
    void theyGoOnWhenTheDatabaseIsBack () throws Exception {
        CountDownLatch done = new CountDownLatch(Stage.values().length);
        store.isAway = true;
        start(1, job -> done.countDown());
        Thread.sleep(1500);
        Arrays.stream(Stage.values()).forEach(stage -> store.add(job(stage.name(), stage, 1)));
        assertEquals(7, threads());
        assertFalse(done.await(100, TimeUnit.MILLISECONDS));
        store.isAway = false;
        assertTrue(done.await(5, TimeUnit.SECONDS));
    }

    @Test
    void noThreadDiesOfAnError () throws Exception {
        CountDownLatch worked = new CountDownLatch(20);
        for (int i = 0; i < 20; i++) {
            store.add(job("" + i, Stage.values()[i % Stage.values().length], i));
        }
        start(1, job -> {
            worked.countDown();
            throw new AssertionError("nobody thought of this");
        });
        assertTrue(worked.await(10, TimeUnit.SECONDS));
        assertEquals(7, threads());
    }
}
