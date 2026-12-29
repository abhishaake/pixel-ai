package com.av.pixel.safety;

import com.av.pixel.health.Quiet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Runs ffmpeg and ffprobe on local files. The files come from outside, so it may open nothing else and gets little time. */
@Component
@Slf4j
public class Ffmpeg {

    private static final int VIDEOS_AT_ONCE = 2;
    /** ImageReader lets in no more than these. Places of their own, so that photos never keep a finished video waiting. */
    private static final int PICTURES_AT_ONCE = 4;
    /** Killed from outside, usually because the server has no memory left. */
    private static final int KILLED = 137;
    private static final long FULL_DISK = 1_000_000;
    private static final Duration PATIENCE = Duration.ofSeconds(30);
    private static final Duration LIMIT = Duration.ofSeconds(40);
    private static final String TEMP = "pixel-look-";
    /** It must not see the keys of this server. */
    private static final Set<String> ENVIRONMENT = Set.of("PATH", "LD_LIBRARY_PATH", "LANG", "TMPDIR");
    /** The largest video, 4K. Less than for a picture, because a decoder keeps many of them in memory at once. */
    public static final int MAX_VIDEO_PIXELS = 4096 * 2304;
    /** Seconds in which music ends */
    private static final double FADE = 0.3;
    private static final File NOTHING = new File("/dev/null");

    private final String ffmpeg;
    private final String ffprobe;
    private final Duration patience;
    private final Duration limit;
    private final Semaphore videos = new Semaphore(VIDEOS_AT_ONCE, true);
    private final Semaphore pictures = new Semaphore(PICTURES_AT_ONCE, true);
    private final Quiet quiet = new Quiet();
    private final boolean there;

    @Autowired
    public Ffmpeg () {
        this("ffmpeg", "ffprobe", PATIENCE, LIMIT);
    }

    Ffmpeg (String ffmpeg, String ffprobe, Duration patience, Duration limit) {
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
        this.patience = patience;
        this.limit = limit;
        this.there = answers(ffmpeg) && answers(ffprobe);
        if (!there) {
            log.error("[CRITICAL] ffmpeg is missing on this server. It cannot check videos");
        }
        removeLeftovers();
    }

    public boolean isThere () {
        return there;
    }

    private boolean answers (String program) {
        try {
            return run(videos, List.of(program, "-version"), ProcessBuilder.Redirect.DISCARD);
        } catch (Busy e) {
            return false;
        }
    }

    /** A place for files that is gone afterwards, whatever happens. */
    public static class Folder implements AutoCloseable {

        private final Path path;
        private final Quiet quiet;

        private Folder (Path path, Quiet quiet) {
            this.path = path;
            this.quiet = quiet;
        }

        public Path path () {
            return path;
        }

        public Path file (String name) {
            return path.resolve(name);
        }

        /** Puts a file into it for ffmpeg. When that fails it is our disk and not the file, so the owner hears it. */
        public Path write (String name, byte[] body) throws IOException {
            try {
                return Files.write(file(name), body);
            } catch (IOException e) {
                noPlace(quiet, e);
                throw e;
            }
        }

        @Override
        public void close () {
            try {
                FileSystemUtils.deleteRecursively(path);
            } catch (IOException e) {
                log.error("[CRITICAL] A temporary folder could not be removed");
            }
        }
    }

    public Folder folder () {
        return folder(Path.of(System.getProperty("java.io.tmpdir")));
    }

    Folder folder (Path disk) {
        try {
            return new Folder(Files.createTempDirectory(disk, TEMP), quiet);
        } catch (IOException e) {
            noPlace(quiet, e);
            throw new UncheckedIOException(e);
        }
    }

    private static void noPlace (Quiet quiet, IOException e) {
        if (quiet.isTime("disk")) {
            log.error("[CRITICAL] This server cannot write temporary files, probably its disk is full. It cannot check photos and videos: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * @param format how to read it. Never guessed, because some formats make ffmpeg open other files
     * @return false when it cannot read the file
     */
    public boolean convert (Path in, String format, List<String> output) {
        return convert(in, format, 0, output);
    }

    /** @param from where to begin, in seconds */
    public boolean convert (Path in, String format, double from, List<String> output) {
        List<String> command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "quiet", "-y", "-xerror", "-filter_threads", "1"));
        command.addAll(readSafely(format));
        if (format.endsWith("_pipe")) {
            // ImageReader turns pictures itself
            command.add("-noautorotate");
        }
        if (from > 0) {
            command.addAll(List.of("-ss", String.format(Locale.ROOT, "%.3f", from)));
        }
        command.addAll(List.of("-f", format, "-i", in.toString()));
        command.addAll(output);
        return write(format.endsWith("_pipe") ? pictures : videos, command, in);
    }

    /** For each file that it reads */
    private static List<String> readSafely (String format) {
        int most = format.endsWith("_pipe") ? ImageReader.MAX_PIXELS : MAX_VIDEO_PIXELS;
        return List.of("-protocol_whitelist", "file", "-max_pixels", String.valueOf(most), "-threads", "1");
    }

    /**
     * Copies the pictures as they are, without making them again, and lays the music under them.
     *
     * @param seconds length of the video. Shorter music begins again, longer music fades out
     * @return false when it cannot read one of the files
     */
    public boolean addMusic (Path video, Path music, double seconds, Path out) {
        List<String> command = new ArrayList<>(List.of(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "quiet", "-y", "-xerror", "-filter_threads", "1"));
        // These count only for the file that comes next
        command.addAll(readSafely("mov"));
        command.addAll(List.of("-f", "mov", "-i", video.toString()));
        command.addAll(readSafely("mov"));
        command.addAll(List.of("-stream_loop", "-1", "-f", "mov", "-i", music.toString(), "-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy",
                "-af", String.format(Locale.ROOT, "afade=t=out:st=%.3f:d=%.1f", Math.max(0, seconds - FADE), FADE), "-t", String.format(Locale.ROOT, "%.3f", seconds),
                "-c:a", "aac", "-b:a", "160k", "-map_metadata", "0", "-threads", "1", "-movflags", "+faststart", "-f", "mp4", out.toString()));
        return write(videos, command, video);
    }

    private boolean write (Semaphore room, List<String> command, Path in) {
        boolean done = run(room, command, ProcessBuilder.Redirect.DISCARD);
        if (!done && in.toFile().exists() && in.toFile().getUsableSpace() < FULL_DISK) {
            log.error("[CRITICAL] The disk of this server is full. It cannot check videos");
            throw new Busy();
        }
        return done;
    }

    /** @return what ffprobe says about the video as JSON, or null when it cannot read the file */
    public String probe (Path in, String format, Path answer) throws IOException {
        return probe(in, format, "v", "stream=width,height,duration,color_space,color_primaries:stream_side_data=rotation:format=duration", answer);
    }

    /** The same for real videos only. A picture that stands for the file, as a cover does, is not one. */
    public String probeVideo (Path in, String format, Path answer) throws IOException {
        return probe(in, format, "V", "stream=width,height,duration,avg_frame_rate:format=duration", answer);
    }

    /** Whether the first sound in it is one that ffmpeg can play. */
    public boolean hasSound (Path in, String format, Path answer) throws IOException {
        String found = probe(in, format, "a:0", "stream=codec_name", answer);
        return found != null && found.contains("\"codec_name\"") && !found.contains("\"unknown\"") && !found.contains("\"none\"");
    }

    private String probe (Path in, String format, String streams, String entries, Path answer) throws IOException {
        List<String> command = List.of(ffprobe, "-loglevel", "quiet", "-protocol_whitelist", "file", "-max_pixels", String.valueOf(MAX_VIDEO_PIXELS), "-threads", "1", "-f", format,
                "-select_streams", streams, "-show_entries", entries, "-of", "json", "-i", in.toString());
        return run(videos, command, ProcessBuilder.Redirect.to(answer.toFile())) ? Files.readString(answer) : null;
    }

    /** @return false when it could not work with the file. Everything that can be our own fault is {@link Busy} */
    private boolean run (Semaphore room, List<String> command, ProcessBuilder.Redirect output) {
        Process process = null;
        boolean inside = false;
        try {
            inside = room.tryAcquire(patience.toMillis(), TimeUnit.MILLISECONDS);
            if (!inside) {
                throw new Busy(false);
            }
            // Nothing goes through a pipe, so it can never wait for us to read.
            ProcessBuilder builder = new ProcessBuilder(command).redirectInput(NOTHING).redirectOutput(output)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().keySet().retainAll(ENVIRONMENT);
            process = builder.start();
            if (process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS) && process.exitValue() != KILLED) {
                return process.exitValue() == 0;
            }
            log.error("ffmpeg took too long or was killed");
            throw new Busy();
        } catch (IOException e) {
            log.error("ffmpeg could not be started");
            throw new Busy(false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (inside) {
                room.release();
            }
        }
    }

    /** From a server that was stopped in the middle. Again every hour, because at the start they are often too young to be sure. */
    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    void removeLeftovers () {
        Instant old = Instant.now().minus(Duration.ofHours(1));
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")), TEMP + "*")) {
            for (Path folder : folders) {
                if (Files.getLastModifiedTime(folder).toInstant().isBefore(old)) {
                    FileSystemUtils.deleteRecursively(folder);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Old temporary folders could not be removed");
        }
    }
}
