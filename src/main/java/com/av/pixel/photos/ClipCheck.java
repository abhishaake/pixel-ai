package com.av.pixel.photos;

import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Looks at a clip whose movement is to be copied. It is decided here once and not again when a job starts. What comes
 * out is a new file: upright, at most ten seconds, without sound, place or other details.
 */
@Component
public class ClipCheck implements ClipCutter {

    static final String UNREADABLE = "unreadable", SHORT = "short", SMALL = "small", UNSAFE = "unsafe", NOBODY = "nobody",
            SEVERAL = "several", ADULT = "adult", KNOWN = "known";

    private static final int LONGEST_SECONDS = 10;
    /** Three seconds, with room for a last picture that is missing */
    private static final int SHORTEST_MILLIS = 2900;
    /** The AI model needs this many on the shorter side. */
    private static final int SHORTEST_SIDE = 340;
    private static final int LONGEST_SIDE = 1280;
    /** 4K with 60 pictures a second. More only keeps the server busy, because the clean copy has 30 small ones. */
    private static final double MOST_PIXELS_A_SECOND = 3840.0 * 2160 * 60 * 1.05;
    private static final int SMALL_SIDE = 480;

    private static final int AT_ONCE = 4;
    /** With fewer pictures of a face, one that looks young is enough. */
    private static final int ENOUGH_FACES = 5;
    private static final int LOOK_FOR_KNOWN = 2;

    /** Never guessed. The same name for MP4 and MOV */
    private static final String FORMAT = "mp4";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Ffmpeg ffmpeg;
    private final SafetyCheck safety;
    private final int adultAge;
    private final Patience patience;

    /** @param small a JPEG for lists */
    public record Clip (byte[] video, byte[] small, int width, int height, int millis) {
    }

    /** @param reason why it cannot be used, or null. Only then the clip is there */
    public record Look (String reason, Clip clip) {
    }

    private record Size (int width, int height, int millis, double perSecond) {
        boolean isSmall () {
            return Math.min(width, height) < SHORTEST_SIDE;
        }

        boolean isTooMuch () {
            long pixels = (long) width * height;
            return pixels > Ffmpeg.MAX_VIDEO_PIXELS || pixels * perSecond > MOST_PIXELS_A_SECOND;
        }
    }

    private record Seen (byte[] jpeg, List<Face> faces) {
        double biggest () {
            return faces.stream().mapToDouble(Face::share).max().orElse(0);
        }
    }

    @Autowired
    public ClipCheck (Ffmpeg ffmpeg, SafetyCheck safety, @Value("${safety.adult-age:20}") int adultAge) {
        this(ffmpeg, safety, adultAge, new Patience(Clock.systemUTC(), Thread::sleep));
    }

    ClipCheck (Ffmpeg ffmpeg, SafetyCheck safety, int adultAge, Patience patience) {
        this.ffmpeg = ffmpeg;
        this.safety = safety;
        this.adultAge = adultAge;
        this.patience = patience;
    }

    /** Throws {@link Busy} when it cannot be decided now. That is never treated as fine. */
    public Look look (byte[] file) {
        return look(file, true);
    }

    /** Only makes the clean copy, for the clips of our own team. Whoever is in it is looked at later. */
    public Look clean (byte[] file) {
        return look(file, false);
    }

    private Look look (byte[] file, boolean withPeople) {
        if (!isVideo(file)) {
            return refused(UNREADABLE);
        }
        try (Ffmpeg.Folder folder = ffmpeg.folder()) {
            Path in = Files.write(folder.file("in.mp4"), file);
            Size sent = measure(in, folder);
            if (sent == null || sent.isTooMuch()) {
                return refused(UNREADABLE);
            }
            if (sent.millis() < SHORTEST_MILLIS) {
                return refused(SHORT);
            }
            if (sent.isSmall()) {
                return refused(SMALL);
            }
            Path clean = folder.file("clean.mp4");
            Size size = copy(in, LONGEST_SECONDS, clean) ? measure(clean, folder) : null;
            if (size == null) {
                return refused(UNREADABLE);
            }
            if (size.millis() < SHORTEST_MILLIS) {
                // The file said more than it holds
                return refused(SHORT);
            }
            if (size.isSmall()) {
                // A very narrow one loses its short side when the long one is made smaller
                return refused(SMALL);
            }
            List<Path> pictures = pictures(clean, size, folder);
            if (pictures == null) {
                return refused(UNREADABLE);
            }
            String problem = withPeople ? problem(pictures) : null;
            return problem != null ? refused(problem)
                    : new Look(null, new Clip(Files.readAllBytes(clean), Files.readAllBytes(folder.file("small.jpg")), size.width(), size.height(), size.millis()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] cut (byte[] clip, int seconds) {
        try (Ffmpeg.Folder folder = ffmpeg.folder()) {
            Path in = Files.write(folder.file("in.mp4"), clip);
            Path out = folder.file("cut.mp4");
            return copy(in, seconds, out) ? Files.readAllBytes(out) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private boolean copy (Path in, int seconds, Path out) {
        return ffmpeg.convert(in, FORMAT, List.of("-map", "0:V:0", "-an", "-sn", "-dn", "-map_metadata", "-1", "-map_chapters", "-1",
                "-t", String.valueOf(seconds), "-r", "30", "-vf", within(LONGEST_SIDE) + ":force_divisible_by=2", "-c:v", "libx264", "-preset", "veryfast",
                "-crf", "21", "-pix_fmt", "yuv420p", "-threads", "1", "-movflags", "+faststart", "-f", "mp4", out.toString()));
    }

    /** Never larger than it was */
    private static String within (int side) {
        return "scale='min(" + side + ",iw)':'min(" + side + ",ih)':force_original_aspect_ratio=decrease";
    }

    /** One for each second, from its middle. The first one also becomes the small one. @return null when one is missing */
    private List<Path> pictures (Path clean, Size size, Ffmpeg.Folder folder) {
        int count = Math.clamp((int) Math.ceil(size.millis() / 1000.0 - 0.5), 1, LONGEST_SECONDS);
        boolean done = ffmpeg.convert(clean, FORMAT, 0.5, List.of(
                "-map", "0:v:0", "-vf", "fps=1:round=up", "-frames:v", String.valueOf(count), "-q:v", "3", "-threads", "1", folder.file("look%02d.jpg").toString(),
                "-map", "0:v:0", "-vf", within(SMALL_SIDE), "-frames:v", "1", "-q:v", "3", "-threads", "1", "-update", "1", folder.file("small.jpg").toString()));
        List<Path> pictures = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            pictures.add(folder.file(String.format("look%02d.jpg", number)));
        }
        return done && Files.exists(folder.file("small.jpg")) && pictures.stream().allMatch(Files::exists) ? pictures : null;
    }

    private String problem (List<Path> pictures) throws IOException {
        List<Seen> all = seen(pictures);
        if (all == null) {
            return UNSAFE;
        }
        List<Seen> withFace = all.stream().filter(seen -> !seen.faces().isEmpty()).toList();
        if (2 * withFace.size() < all.size()) {
            return NOBODY;
        }
        if (withFace.stream().filter(ClipCheck::hasSecond).count() >= 2) {
            return SEVERAL;
        }
        long young = withFace.stream().filter(seen -> !areAdults(seen.faces(), adultAge)).count();
        if (young >= 2 || young == 1 && withFace.size() < ENOUGH_FACES) {
            return ADULT;
        }
        for (Seen seen : withFace.stream().sorted(Comparator.comparingDouble(Seen::biggest).reversed()).limit(LOOK_FOR_KNOWN).toList()) {
            if (patience.ask(() -> safety.people(seen.jpeg()), verdict -> verdict != Verdict.UNKNOWN) != Verdict.FINE) {
                return KNOWN;
            }
        }
        return null;
    }

    /** What was found in each picture, or null when one of them is refused. Nothing new is asked once the answer is clear. */
    private List<Seen> seen (List<Path> pictures) throws IOException {
        List<byte[]> jpegs = new ArrayList<>();
        for (Path picture : pictures) {
            jpegs.add(Files.readAllBytes(picture));
        }
        List<Seen> all = new ArrayList<>();
        boolean isUnsure = false;
        boolean isRefused = false;
        try (ExecutorService pool = Executors.newFixedThreadPool(Math.min(AT_ONCE, jpegs.size()))) {
            List<Future<PhotoFindings>> looks = jpegs.stream().map(jpeg -> pool.submit(() -> patience.ask(() -> safety.photo(jpeg),
                    findings -> findings.verdict() != Verdict.UNKNOWN))).toList();
            for (int i = 0; i < looks.size(); i++) {
                if (looks.get(i).isCancelled()) {
                    continue;
                }
                try {
                    PhotoFindings findings = looks.get(i).get();
                    isRefused |= findings.verdict() != Verdict.FINE;
                    all.add(new Seen(jpegs.get(i), findings.faces() == null ? List.of() : findings.faces()));
                } catch (ExecutionException e) {
                    isUnsure = true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    isUnsure = true;
                }
                if (isRefused || isUnsure) {
                    // Those that are already on their way may end
                    looks.forEach(look -> look.cancel(false));
                }
            }
        }
        if (isRefused) {
            return null;
        }
        if (isUnsure) {
            throw new Busy();
        }
        return all;
    }

    private static boolean hasSecond (Seen seen) {
        List<Double> shares = seen.faces().stream().map(Face::share).sorted(Comparator.reverseOrder()).toList();
        return shares.size() > 1 && 3 * shares.get(1) >= shares.getFirst();
    }

    /** Every face counts, also a small one. */
    public static boolean areAdults (List<Face> faces, int adultAge) {
        return faces.stream().allMatch(face -> (face.youngest() + face.oldest()) / 2.0 >= adultAge);
    }

    /** @return null when there is not exactly one video inside */
    private Size measure (Path file, Ffmpeg.Folder folder) throws IOException {
        String probe = ffmpeg.probeVideo(file, FORMAT, folder.file("probe.json"));
        if (probe == null) {
            return null;
        }
        JsonNode answer = JSON.readTree(probe);
        JsonNode stream = answer.at("/streams/0");
        double seconds = stream.path("duration").asDouble(answer.at("/format/duration").asDouble());
        int width = stream.path("width").asInt();
        int height = stream.path("height").asInt();
        return answer.path("streams").size() != 1 || seconds <= 0 || width <= 0 || height <= 0 ? null : new Size(width, height, (int) Math.round(seconds * 1000), perSecond(stream.path("avg_frame_rate").asText()));
    }

    /** @param rate such as 30000/1001, or 0/0 when it is not known */
    private static double perSecond (String rate) {
        String[] parts = rate.split("/");
        double under = parts.length == 2 ? NumberUtils.toDouble(parts[1]) : 1;
        return under <= 0 ? 0 : NumberUtils.toDouble(parts[0]) / under;
    }

    private static boolean isVideo (byte[] file) {
        return file != null && file.length > 12 && new String(file, 4, 4, StandardCharsets.US_ASCII).equals("ftyp");
    }

    private static Look refused (String reason) {
        return new Look(reason, null);
    }
}
