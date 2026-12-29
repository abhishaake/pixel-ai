package com.av.pixel.safety;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uses small scripts in the place of ffmpeg. */
class FfmpegTest {

    private static final Duration PATIENCE = Duration.ofMillis(300);

    @TempDir
    private Path folder;

    private Ffmpeg script (String lines, Duration limit) throws Exception {
        Path file = Files.writeString(folder.resolve("fake"), "#!/bin/sh\nif [ \"$1\" = -version ]; then exit 0; fi\nfor last; do :; done\n" + lines + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new Ffmpeg(file.toString(), file.toString(), PATIENCE, limit);
    }

    private boolean run (Ffmpeg ffmpeg, String out) {
        return ffmpeg.convert(folder.resolve("in"), "mp4", List.of(folder.resolve(out).toString()));
    }

    @Test
    void saysWhenItIsMissing () {
        assertFalse(new Ffmpeg("no-such-ffmpeg", "no-such-ffprobe", PATIENCE, PATIENCE).isThere());
        assertFalse(new Ffmpeg("true", "no-such-ffprobe", PATIENCE, Duration.ofSeconds(5)).isThere());
        assertTrue(new Ffmpeg("true", "true", PATIENCE, Duration.ofSeconds(5)).isThere());
    }

    @Test
    void mayOnlyOpenTheFileAndSeesNoKeys () throws Exception {
        Ffmpeg ffmpeg = script("echo \"$*\" > \"$last\"; env >> \"$last\"", Duration.ofSeconds(5));
        assertTrue(run(ffmpeg, "says"));
        List<String> says = Files.readAllLines(folder.resolve("says"));
        for (String part : List.of("-nostdin", "-protocol_whitelist file", "-threads 1", "-max_pixels 9437184", "-f mp4 -i ")) {
            assertTrue(says.getFirst().contains(part), part);
        }
        assertTrue(System.getenv().containsKey("HOME"));
        assertTrue(says.stream().noneMatch(line -> line.startsWith("HOME=")), "the environment of the server holds its keys");
    }

    /** A photo may be larger than a video, because only one picture is in memory. */
    @Test
    void picturesMayBeLarger () throws Exception {
        Ffmpeg ffmpeg = script("echo \"$*\" > \"$last\"", Duration.ofSeconds(5));
        assertTrue(ffmpeg.convert(folder.resolve("in"), "webp_pipe", List.of(folder.resolve("says").toString())));
        assertTrue(Files.readString(folder.resolve("says")).contains("-max_pixels 50000000 "));
        ffmpeg.probeVideo(folder.resolve("in"), "mp4", folder.resolve("answer"));
        assertTrue(Files.readString(folder.resolve("in")).contains("-max_pixels 9437184 "));
    }

    /** The options before a file count only for that file. */
    @Test
    void bothFilesOfAddMusicAreOpenedSafely () throws Exception {
        Ffmpeg ffmpeg = script("echo \"$*\" > \"$last\"", Duration.ofSeconds(5));
        assertTrue(ffmpeg.addMusic(folder.resolve("video"), folder.resolve("music"), 5.042, folder.resolve("says")));
        String says = Files.readString(folder.resolve("says"));
        String safely = "-protocol_whitelist file -max_pixels 9437184 -threads 1 ";
        assertTrue(says.contains(safely + "-f mov -i " + folder.resolve("video") + " " + safely + "-stream_loop -1 -f mov -i " + folder.resolve("music")), says);
        assertTrue(says.contains("-c:v copy -af afade=t=out:st=4.742:d=0.3 -t 5.042 "), says);
    }

    @Test
    void muchOutputDoesNotBlockIt () throws Exception {
        Ffmpeg ffmpeg = script("head -c 3000000 /dev/zero; head -c 3000000 /dev/zero >&2; cat", Duration.ofSeconds(10));
        assertTrue(run(ffmpeg, "x"));
    }

    @Test
    void isStoppedWhenItTakesTooLong () throws Exception {
        Ffmpeg ffmpeg = script("echo $$ > \"$last\"; exec sleep 20", Duration.ofMillis(700));
        long start = System.nanoTime();
        assertTrue(assertThrows(Busy.class, () -> run(ffmpeg, "pid"), "that says nothing about the file").hasBegun());
        assertTrue(System.nanoTime() - start < 5_000_000_000L);
        long pid = Long.parseLong(Files.readString(folder.resolve("pid")).trim());
        ProcessHandle.of(pid).ifPresent(process -> process.onExit().orTimeout(3, TimeUnit.SECONDS).join());
        assertTrue(ProcessHandle.of(pid).isEmpty());
    }

    @Test
    void ourOwnTroubleIsNotAnAnswerAboutTheFile () throws Exception {
        assertFalse(run(script("exit 1", Duration.ofSeconds(5)), "x"), "it cannot read the file");
        assertThrows(Busy.class, () -> run(script("kill -9 $$", Duration.ofSeconds(5)), "x"));
        assertThrows(Busy.class, () -> run(new Ffmpeg("no-such-ffmpeg", "no-such-ffprobe", PATIENCE, PATIENCE), "x"));
    }

    @Test
    void picturesDoNotTakeThePlacesOfVideos () throws Exception {
        Ffmpeg ffmpeg = script("case \"$last\" in *photo*) touch \"$last\"; while [ ! -e \"" + folder.resolve("stop") + "\" ]; do sleep 0.05; done;; esac", Duration.ofSeconds(10));
        List<Thread> two = Stream.of("photo1", "photo2").map(name -> Thread.startVirtualThread(() ->
                ffmpeg.convert(folder.resolve("in"), "webp_pipe", List.of(folder.resolve(name).toString())))).toList();
        for (int i = 0; i < 200 && !(Files.exists(folder.resolve("photo1")) && Files.exists(folder.resolve("photo2"))); i++) {
            Thread.sleep(20);
        }
        assertTrue(run(ffmpeg, "video"));
        Files.createFile(folder.resolve("stop"));
        for (Thread thread : two) {
            thread.join();
        }
    }

    @Test
    void onlyTwoRunAtATime () throws Exception {
        Ffmpeg ffmpeg = script("touch \"$last\"; while [ ! -e \"" + folder.resolve("stop") + "\" ]; do sleep 0.05; done", Duration.ofSeconds(10));
        List<Thread> two = List.of(Thread.startVirtualThread(() -> run(ffmpeg, "one")), Thread.startVirtualThread(() -> run(ffmpeg, "two")));
        for (int i = 0; i < 200 && !(Files.exists(folder.resolve("one")) && Files.exists(folder.resolve("two"))); i++) {
            Thread.sleep(20);
        }
        assertFalse(assertThrows(Busy.class, () -> run(ffmpeg, "three")).hasBegun(), "it never got a place");
        assertFalse(Files.exists(folder.resolve("three")));
        Files.createFile(folder.resolve("stop"));
        for (Thread thread : two) {
            thread.join();
        }
        assertTrue(run(ffmpeg, "three"), "there is room again");
    }

    @Test
    void theFolderIsGoneAfterwards () throws Exception {
        Path path;
        try (Ffmpeg.Folder temp = script("", PATIENCE).folder()) {
            path = temp.path();
            Files.write(temp.file("photo"), new byte[10]);
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
        }
        assertFalse(Files.exists(path));
    }

    @Test
    void aStartRemovesWhatACrashLeft () throws Exception {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        Path old = Files.createTempDirectory(temp, "pixel-look-test");
        Path fresh = Files.createTempDirectory(temp, "pixel-look-test");
        try {
            Files.write(old.resolve("photo"), new byte[10]);
            Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
            script("", PATIENCE);
            assertFalse(Files.exists(old));
            assertTrue(Files.exists(fresh), "another server may still use it");
        } finally {
            Files.delete(fresh);
        }
    }

    /** A server that starts again right after a crash finds them too young, so it has to look again later. */
    @Test
    void whatACrashLeftIsAlsoRemovedLater () throws Exception {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        Path left = Files.createTempDirectory(temp, "pixel-look-test");
        try (AnnotationConfigApplicationContext server = new AnnotationConfigApplicationContext()) {
            server.registerBean(Ffmpeg.class, () -> new Ffmpeg("true", "true", PATIENCE, Duration.ofSeconds(5)));
            server.register(Schedule.class);
            server.refresh();
            assertTrue(Files.exists(left));
            var tasks = server.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertEquals(1, tasks.size());
            assertEquals(Duration.ofHours(1), ((FixedDelayTask) tasks.iterator().next().getTask()).getIntervalDuration());
            Files.setLastModifiedTime(left, FileTime.from(Instant.now().minus(Duration.ofMinutes(61))));
            tasks.iterator().next().getTask().getRunnable().run();
            assertFalse(Files.exists(left));
        } finally {
            Files.deleteIfExists(left);
        }
    }

    @EnableScheduling
    static class Schedule {
    }

    /** A folder where nothing can be written is for us the same as a full disk. */
    @Test
    void aFullDiskReachesTheOwnerOnce () throws Exception {
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        Logger logger = (Logger) LoggerFactory.getLogger(Ffmpeg.class);
        logger.addAppender(log);
        try {
            Ffmpeg first = script("", PATIENCE), second = script("", PATIENCE);
            for (int i = 0; i < 20; i++) {
                try (Ffmpeg.Folder temp = first.folder(folder)) {
                    Files.delete(temp.path());
                    assertThrows(IOException.class, () -> temp.write("in", new byte[10]));
                }
                assertThrows(UncheckedIOException.class, () -> second.folder(folder.resolve("gone")));
            }
            List<String> critical = log.list.stream().map(ILoggingEvent::getFormattedMessage).filter(line -> line.startsWith("[CRITICAL] This server cannot write")).toList();
            assertEquals(2, critical.size(), "one for each of the two: " + critical);
            assertTrue(critical.stream().noneMatch(line -> line.contains(folder.toString())));
        } finally {
            logger.detachAppender(log);
        }
    }
}
