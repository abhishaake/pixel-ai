package com.av.pixel.safety;

import com.av.pixel.safety.SafetyCheck.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/** Looks at what is on the screen at every half second of a video, and at its last picture. */
@Component
@Slf4j
public class ResultCheckFfmpeg implements ResultCheck {

    private static final int A_SECOND = 2;
    /** A face stays longer than a moment, so not every picture is looked at for well-known people. */
    private static final int PEOPLE_EVERY = 4;
    private static final int LONGEST_MILLIS = 60_000;
    private static final int POSTER = 1280;
    /** The caller holds its job for three minutes. */
    private static final Duration LIMIT = Duration.ofMinutes(2);
    private static final String MP4 = "video/mp4";
    private static final Result UNKNOWN = new Result(Verdict.UNKNOWN, null, null, 0, 0, null, false);
    /** Another look will hardly help. */
    private static final Result BROKEN = new Result(Verdict.UNKNOWN, null, null, 0, 0, null, true);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Ffmpeg ffmpeg;
    private final ImageReader images;
    private final SafetyCheck safety;
    private final Clock clock;

    private record Video (int width, int height, int millis) {
        /** Leaves room for the rounding of times. */
        int frames () {
            return Math.max(1, (int) Math.ceil(millis * A_SECOND / 1000.0 - 0.1));
        }
    }

    @Autowired
    public ResultCheckFfmpeg (Ffmpeg ffmpeg, ImageReader images, SafetyCheck safety) {
        this(ffmpeg, images, safety, Clock.systemUTC());
    }

    ResultCheckFfmpeg (Ffmpeg ffmpeg, ImageReader images, SafetyCheck safety, Clock clock) {
        this.ffmpeg = ffmpeg;
        this.images = images;
        this.safety = safety;
        this.clock = clock;
    }

    @Override
    public boolean canCheckVideos () {
        return ffmpeg.isThere();
    }

    @Override
    public Result check (byte[] file, String kind, boolean noKnownPeople, boolean strict, boolean transparent) {
        if (file == null || kind == null) {
            return UNKNOWN;
        }
        try {
            return switch (kind) {
                case "image" -> image(file, noKnownPeople, strict, transparent);
                case "video" -> video(file, noKnownPeople, strict);
                default -> UNKNOWN;
            };
        } catch (ImageReader.Unreadable e) {
            return BROKEN;
        } catch (IOException | RuntimeException e) {
            log.error("A result could not be checked: {}", e.getClass().getSimpleName());
            return UNKNOWN;
        }
    }

    private Result image (byte[] file, boolean noKnownPeople, boolean strict, boolean transparent) throws ImageReader.Unreadable {
        ImageReader.Picture picture = transparent ? images.readTransparent(file, POSTER) : images.readResult(file, POSTER);
        Verdict verdict = look(picture.jpeg(), noKnownPeople, strict);
        return new Result(verdict, verdict == Verdict.FINE ? picture.small() : null, picture.type(), picture.fullWidth(), picture.fullHeight(), null, false);
    }

    private Result video (byte[] file, boolean noKnownPeople, boolean strict) throws IOException {
        if (!canCheckVideos()) {
            return UNKNOWN;
        }
        if (!isMp4(file)) {
            return BROKEN;
        }
        long end = clock.millis() + LIMIT.toMillis();
        try (Ffmpeg.Folder folder = ffmpeg.folder()) {
            Path in = folder.file("in.mp4");
            Files.write(in, file);
            Video video = measure(ffmpeg.probe(in, "mp4", folder.file("probe.json")));
            if (video == null || video.millis() > LONGEST_MILLIS || !takePictures(in, folder)) {
                return BROKEN;
            }
            List<Path> frames;
            try (var files = Files.list(folder.path())) {
                frames = files.filter(path -> path.getFileName().toString().matches("(frame\\d+|last)\\.jpg")).sorted().toList();
            }
            // One more for the last picture. With fewer, something in between was not seen.
            if (frames.size() < video.frames() + 1 || !Files.exists(folder.file("last.jpg"))) {
                return BROKEN;
            }
            Verdict verdict = look(frames, end, noKnownPeople, strict);
            return new Result(verdict, verdict == Verdict.FINE ? Files.readAllBytes(frames.getFirst()) : null, MP4, video.width(), video.height(), video.millis(), false);
        }
    }

    /** round=up takes what is visible at that moment, also when a picture stays longer than others. */
    private boolean takePictures (Path in, Ffmpeg.Folder folder) {
        String size = "scale='min(" + POSTER + ",iw)':'min(" + POSTER + ",ih)':force_original_aspect_ratio=decrease";
        return ffmpeg.convert(in, "mp4", List.of(
                "-map", "0:v:0", "-vf", "fps=" + A_SECOND + ":round=up," + size, "-q:v", "3", "-threads", "1", folder.file("frame%04d.jpg").toString(),
                "-map", "0:v:0", "-vf", size, "-q:v", "3", "-threads", "1", "-update", "1", folder.file("last.jpg").toString()));
    }

    private Verdict look (List<Path> frames, long end, boolean noKnownPeople, boolean strict) throws IOException {
        for (int i = 0; i < frames.size(); i++) {
            if (clock.millis() >= end) {
                return Verdict.UNKNOWN;
            }
            boolean forPeople = i % PEOPLE_EVERY == 0 || i == frames.size() - 1;
            Verdict verdict = look(Files.readAllBytes(frames.get(i)), noKnownPeople && forPeople, strict);
            if (verdict != Verdict.FINE) {
                return verdict == null ? Verdict.UNKNOWN : verdict;
            }
        }
        return Verdict.FINE;
    }

    private Verdict look (byte[] jpeg, boolean noKnownPeople, boolean strict) {
        Verdict verdict = safety.picture(jpeg, strict);
        return verdict == Verdict.FINE && noKnownPeople ? safety.people(jpeg) : verdict;
    }

    /** @return null when there is not exactly one video inside or its length is not known */
    private static Video measure (String probe) throws IOException {
        if (probe == null) {
            return null;
        }
        JsonNode answer = JSON.readTree(probe);
        if (answer.path("streams").size() != 1) {
            return null;
        }
        JsonNode stream = answer.at("/streams/0");
        double seconds = stream.path("duration").asDouble(answer.at("/format/duration").asDouble());
        int width = stream.path("width").asInt();
        int height = stream.path("height").asInt();
        if (seconds <= 0 || width <= 0 || height <= 0) {
            return null;
        }
        boolean sideways = false;
        for (JsonNode side : stream.path("side_data_list")) {
            sideways |= side.path("rotation").asInt() % 180 != 0;
        }
        return new Video(sideways ? height : width, sideways ? width : height, (int) Math.round(seconds * 1000));
    }

    private static boolean isMp4 (byte[] file) {
        return file.length > 12 && new String(file, 4, 4, StandardCharsets.US_ASCII).equals("ftyp");
    }
}
