package com.av.pixel.jobs;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.accounts.Consent;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.engines.DownloadFailed;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engine.Cancelled;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.engines.Engines;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Music;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.query.Update;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a turn decides, without a database. That it is also written in the right way is for JobWorkerMongoTest. */
class JobStepsTest {

    private final Bench.MovingClock clock = new Bench.MovingClock();
    private final JobStore store = mock(JobStore.class);
    private final Engine engine = mock(Engine.class);
    private final PrivateFiles files = mock(PrivateFiles.class);
    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final Music music = mock(Music.class);
    private JobSteps steps;

    @BeforeEach
    void setUp () {
        log.start();
        ((Logger) LoggerFactory.getLogger(JobSteps.class)).addAppender(log);
        when(engine.provider()).thenReturn("fal");
        when(store.now()).thenAnswer(call -> Date.from(clock.now));
        when(store.in(any())).thenAnswer(call -> Date.from(clock.now.plus(call.<Duration>getArgument(0))));
        doAnswer(call -> {
            Job job = call.<Job>getArgument(0).setTries(call.getArgument(3)).setDue(call.getArgument(4));
            Document set = call.<Update>getArgument(1).getUpdateObject().get("$set", new Document());
            job.setMusicWaits(set.getInteger("musicWaits", job.getMusicWaits()));
            return null;
        }).when(store).again(any(), any(), any(), anyInt(), any());
        doAnswer(call -> {
            call.<Job>getArgument(0).setDue(call.getArgument(1));
            return null;
        }).when(store).release(any(), any());
        steps = new JobSteps(store, null, null, null, files, null, null, null, music, new Engines(List.of(engine)), null, mock(Consent.class), null, "", 5, null, null);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger(JobSteps.class)).detachAppender(log);
    }

    private Job job (String id, Stage stage, Attempt.State... attempts) {
        List<Attempt> all = new ArrayList<>();
        for (Attempt.State state : attempts) {
            Attempt attempt = new Attempt().setPath(Path.NORMAL).setNumber(all.size() + 1).setSecret("s" + all.size()).setState(state).setSentAt(store.now()).setCostMicros(100_000);
            all.add(state == Attempt.State.LOST ? attempt : attempt.setSent(new Sent("r" + all.size(), "s", "r", "c")).setFile("video"));
        }
        return new Job().setId(id).setUserCode("U1").setStage(stage).setCreated(store.now()).setLimitSeconds(300).setPath(Path.NORMAL)
                .setNormal(List.of(new Step().setModel("mover").setTier("normal")))
                .setModels(Map.of("mover", new AiModel().setId("mover").setKind("video").setProvider("fal").setEndpoint("a/b"))).setAttempts(all);
    }

    private List<String> critical () {
        return log.list.stream().map(ILoggingEvent::getFormattedMessage).filter(line -> line.startsWith("[CRITICAL]")).toList();
    }

    /** As the worker does: claim, which counts, and then the error. @return the minutes until it was given up */
    private double tryUntilTheEnd (Job job, RuntimeException problem) {
        boolean[] over = {false};
        doAnswer(call -> over[0] = true).when(store).decide(eq(job), any(), any(), any());
        long begin = clock.millis();
        for (int i = 0; i < 100 && !over[0]; i++) {
            job.setTries(job.getTries() + 1);
            steps.failed(job, problem);
            if (!over[0]) {
                clock.now = job.getDue().toInstant();
            }
        }
        assertTrue(over[0], "it never ends");
        return (clock.millis() - begin) / 60_000d;
    }

    @Test
    void aFinishedVideoWaitsTwentyMinutesForTheStorage () {
        for (Stage stage : List.of(Stage.COLLECTING, Stage.CHECKING, Stage.STORING)) {
            for (RuntimeException away : List.of(new UncheckedIOException(new IOException("full")), new DownloadFailed("http-503", true), SdkClientException.create("no answer"))) {
                Job job = job(stage + away.getClass().getSimpleName(), stage, Attempt.State.FINISHED);
                double minutes = tryUntilTheEnd(job, away);
                assertTrue(minutes > 18 && minutes < 25, stage + " " + minutes);
                verify(store).decide(eq(job), any(), eq(Outcome.FAILED), eq("later"));
            }
        }
        assertEquals(9, critical().stream().filter(line -> line.contains("could not be fetched or stored")).count());
        assertTrue(critical().stream().noneMatch(line -> line.contains("no answer") || line.contains("full")), "only our own words");
    }

    private Job withMusic (String id) {
        when(files.get("beat")).thenReturn("a beat".getBytes());
        when(files.get("video")).thenReturn("video".getBytes());
        return job(id, Stage.STORING, Attempt.State.FINISHED).setMade(Map.of("step1", "video")).setMusic("beat").setMillis(5000).setResultKey(id).setResultType("video/mp4");
    }

    /** One claim, as the worker does it */
    private void turn (Job job) {
        steps.turn(job.setTries(job.getTries() + 1));
    }

    /** When the storage comes back everybody finishes at once, so ffmpeg is busy just then. */
    @Test
    void waitingForTheStorageTakesNothingFromTheWaitForTheMusic () {
        Job job = withMusic("j");
        for (int i = 0; i < 15; i++) {
            steps.failed(job.setTries(job.getTries() + 1), SdkClientException.create("no answer"));
        }
        when(music.under(any(), any(), anyInt())).thenThrow(new Busy());
        for (int i = 0; i < 9; i++) {
            turn(job);
            verify(files, never()).put(any(), any(), any());
        }
        doReturn("video with a beat".getBytes()).when(music).under(any(), any(), anyInt());
        turn(job);
        ArgumentCaptor<byte[]> given = ArgumentCaptor.forClass(byte[].class);
        verify(files).put(eq("j"), given.capture(), any());
        assertArrayEquals("video with a beat".getBytes(), given.getValue());
        assertTrue(critical().stream().noneMatch(line -> line.contains("music")), critical().toString());
    }

    @Test
    void waitingForTheMusicTakesNothingFromTheWaitForTheStorage () {
        Job job = withMusic("j");
        when(music.under(any(), any(), anyInt())).thenThrow(new Busy());
        for (int i = 0; i < 9; i++) {
            turn(job);
        }
        double minutes = tryUntilTheEnd(job, SdkClientException.create("no answer"));
        assertTrue(minutes > 18, minutes + " minutes");
        Job other = withMusic("other");
        for (int i = 0; i < 10; i++) {
            turn(other);
        }
        verify(files).put(eq("other"), eq("video".getBytes()), any());
        assertEquals(1, critical().stream().filter(line -> line.contains("too busy to add the music")).count(), "nobody waits for ever");
    }

    @Test
    void anErrorOfOurOwnCodeStillHasFiveTries () {
        Job job = job("j", Stage.STORING, Attempt.State.FINISHED);
        List<Long> pauses = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            job.setTries(i);
            steps.failed(job, new IllegalStateException("bug"));
            pauses.add((job.getDue().getTime() - clock.millis()) / 1000);
        }
        assertEquals(List.of(2L, 10L, 30L, 60L, 0L), pauses);
        job.setTries(6);
        steps.turn(job);
        verify(store).decide(eq(job), any(), eq(Outcome.FAILED), eq("later"));
        // The same kind of error before anything was paid for is no reason to wait so long
        Job early = job("early", Stage.READY).setTries(5);
        steps.failed(early, new UncheckedIOException(new IOException("away")));
        assertEquals(clock.millis(), early.getDue().getTime());
    }

    /** The owner hears it while there is still time to do something, and once for all of them. */
    @Test
    void theOwnerHearsOnceThatTheStorageIsAway () {
        for (int i = 0; i < 50; i++) {
            Job job = job("j" + i, Stage.STORING, Attempt.State.FINISHED);
            for (int one = 0; one < 6; one++) {
                job.setTries(job.getTries() + 1);
                steps.failed(job, SdkClientException.create("no answer"));
            }
        }
        assertEquals(1, critical().size(), critical().toString());
        assertTrue(critical().getFirst().contains("cannot be fetched or stored"), critical().toString());
        verify(store, never()).decide(any(), any(), any(), any());
    }

    @Test
    void nonsenseInsteadOfAFileReachesTheOwnerOnce () {
        for (String code : List.of("no-file", "answer-size")) {
            when(engine.look(any(), isNull())).thenReturn(new Look(State.BROKEN, null, code, true));
            for (int i = 0; i < 30; i++) {
                steps.turn(job(code + i, Stage.WAITING, Attempt.State.SENT));
            }
        }
        assertEquals(1, critical().size(), critical().toString());
        assertEquals(60, log.list.size(), "each is in the log");
    }

    @Test
    void anOrdinaryFailureIsNoAlarm () {
        when(engine.look(any(), isNull())).thenReturn(new Look(State.BROKEN, null, "no_media_generated", true));
        steps.turn(job("j", Stage.WAITING, Attempt.State.SENT));
        assertEquals(List.of(), critical());
        verify(store).decide(any(), any(), eq(Outcome.FAILED), isNull());
    }

    @Test
    void nonsenseAsTheAnswerToSendingReachesTheOwnerOnce () {
        for (int i = 0; i < 30; i++) {
            steps.turn(job("j" + i, Stage.SENDING, Attempt.State.LOST, Attempt.State.LOST));
        }
        assertEquals(1, critical().size(), critical().toString());
        steps.turn(job("one", Stage.SENDING, Attempt.State.LOST));
        assertEquals(1, critical().size(), "one lost answer can happen, it is sent once more");
    }

    @Test
    void nonsenseUntilTheTimeIsOverReachesTheOwnerButSlowWorkDoesNot () {
        when(engine.cancel(any())).thenReturn(Cancelled.YES);
        when(engine.look(any(), isNull())).thenReturn(new Look(State.WAITING, null, null, true));
        Job slow = job("slow", Stage.WAITING, Attempt.State.SENT);
        Job silly = job("silly", Stage.WAITING, Attempt.State.SENT);
        clock.now = clock.now.plus(Duration.ofMinutes(6));
        steps.turn(slow);
        assertEquals(List.of(), critical());
        when(engine.look(any(), isNull())).thenReturn(new Look(State.WAITING, null, "answer", true));
        steps.turn(silly);
        assertEquals(1, critical().size());
        assertTrue(critical().getFirst().contains("no answer that we understand"));
        verify(store).decide(eq(silly), any(), eq(Outcome.FAILED), isNull());
    }

    @Test
    void aFileThatIsNoVideoReachesTheOwnerOnce () {
        when(engine.download(anyString(), anyInt())).thenReturn("{\"error\": \"none\"}".getBytes());
        for (int i = 0; i < 30; i++) {
            steps.turn(job("j" + i, Stage.COLLECTING, Attempt.State.FINISHED));
        }
        assertEquals(1, critical().size(), critical().toString());
    }
}
