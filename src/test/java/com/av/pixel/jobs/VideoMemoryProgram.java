package com.av.pixel.jobs;

import com.av.pixel.accounts.Consent;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.engines.Engines;
import com.av.pixel.engines.FalEngine;
import com.av.pixel.files.FilesConfig;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.safety.Music;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** All places for finished videos of one server at work at once: the real steps, engine and storage. See VideoMemoryTest. */
class VideoMemoryProgram {

    private static final int PLACES = 4, ROUNDS = 4;

    /** As MusicFfmpeg: it holds the video, writes it, and reads the new one */
    private static final Music MUSIC = (video, music, millis) -> {
        try {
            Path out = Files.createTempFile("music", ".mp4");
            try {
                Files.write(out, video);
                return Files.readAllBytes(out);
            } finally {
                Files.delete(out);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    };

    public static void main (String[] args) throws Exception {
        String url = args[0];
        S3Client amazon = S3Client.builder().region(Region.AP_SOUTH_1).forcePathStyle(true).endpointOverride(URI.create(url))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"))).build();
        PrivateFiles files = new FilesConfig().privateFiles(amazon, "s3", "", "", "", "private-bucket", "a", "b", "ap-south-1", "test", "test");
        JobStore store = mock(JobStore.class, withSettings().stubOnly());
        when(store.now()).thenAnswer(call -> new Date());
        when(store.in(any())).thenAnswer(call -> new Date(System.currentTimeMillis() + call.<Duration>getArgument(0).toMillis()));
        JobSteps steps = new JobSteps(store, null, null, null, files, null, null, null, MUSIC, new Engines(List.of(new FalEngine("test", url, "fal.media"))), null,
                mock(Consent.class), null, "", 5, null, null);
        CyclicBarrier together = new CyclicBarrier(2 * PLACES);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 2 * PLACES; i++) {
            Stage stage = i % 2 == 0 ? Stage.COLLECTING : Stage.STORING;
            threads.add(Thread.ofPlatform().start(() -> {
                try {
                    for (int round = 0; round < ROUNDS; round++) {
                        together.await();
                        steps.turn(job(stage, url));
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                    System.exit(1);
                }
            }));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        System.out.println("all stored");
    }

    private static Job job (Stage stage, String url) {
        Attempt attempt = new Attempt().setPath(Job.Path.NORMAL).setNumber(1).setState(Attempt.State.FINISHED).setFile(url + "/video");
        Job job = new Job().setId("j").setUserCode("U1").setStage(stage).setCreated(new Date()).setLimitSeconds(300).setPath(Job.Path.NORMAL)
                .setNormal(List.of(new Step().setModel("mover").setTier("normal"))).setAttempts(List.of(attempt))
                .setModels(Map.of("mover", new AiModel().setId("mover").setKind("video").setProvider("fal").setEndpoint("a/b")));
        return stage == Stage.COLLECTING ? job
                : job.setMade(Map.of("step1", "user/mk/a.mp4")).setMusic("user/mk/beat.mp4").setMillis(5000).setResultKey("user/re/a.mp4").setResultType("video/mp4");
    }
}
