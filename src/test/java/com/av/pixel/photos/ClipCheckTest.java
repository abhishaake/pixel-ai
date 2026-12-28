package com.av.pixel.photos;

import com.av.pixel.photos.ClipCheck.Clip;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Clips;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.SafetyCheck;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** With real ffmpeg and small clips made on the spot. The brightness of a picture says from which second it is. */
class ClipCheckTest {

    private static final SafetyCheck.Face ADULT = new SafetyCheck.Face(25, 35, .2);
    private static final SafetyCheck.Face YOUNG = new SafetyCheck.Face(10, 16, .2);

    @TempDir
    private Path folder;
    private final Ffmpeg ffmpeg = new Ffmpeg();
    private final BySecond safety = new BySecond();
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant () {
            return Instant.ofEpochSecond(1_800_000_000).plusMillis(waited.get());
        }
    };
    private final AtomicInteger waited = new AtomicInteger();
    private final ClipCheck check = new ClipCheck(ffmpeg, safety, 20, new Patience(clock, millis -> waited.addAndGet((int) millis)));

    /** Says something else about each second. */
    private static class BySecond implements SafetyCheck {
        final Map<Integer, List<Face>> faces = new HashMap<>();
        List<Face> otherwise = List.of(ADULT);
        int refusedAt = -1;
        int unknownAt = -1;
        final AtomicInteger unknowns = new AtomicInteger(Integer.MAX_VALUE);
        Verdict people = Verdict.FINE;
        final Set<Integer> looked = new ConcurrentSkipListSet<>();
        final Set<Integer> forPeople = new ConcurrentSkipListSet<>();

        static int second (byte[] jpeg) {
            BufferedImage image = Clips.open(jpeg);
            int light = new Color(image.getRGB(image.getWidth() / 2, image.getHeight() / 2)).getGreen();
            return (int) Math.round((light * 219 / 255.0 - 4) / 20);
        }

        @Override
        public PhotoFindings photo (byte[] jpeg) {
            int second = second(jpeg);
            looked.add(second);
            if (second == unknownAt && unknowns.getAndDecrement() > 0) {
                return new PhotoFindings(Verdict.UNKNOWN, List.of());
            }
            return new PhotoFindings(second == refusedAt ? Verdict.REFUSED : Verdict.FINE, faces.getOrDefault(second, otherwise));
        }

        @Override
        public Verdict picture (byte[] jpeg, boolean strict) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict people (byte[] jpeg) {
            forPeople.add(second(jpeg));
            return people;
        }

        @Override
        public Verdict words (String words) {
            throw new UnsupportedOperationException();
        }
    }

    @BeforeEach
    void setUp () {
        assumeTrue(ffmpeg.isThere(), "ffmpeg is not on this computer");
    }

    private byte[] clip (double seconds, String size, String... options) throws Exception {
        List<String> all = new ArrayList<>(List.of("-f", "lavfi", "-i", "nullsrc=s=" + size + ":r=6:d=" + seconds, "-f", "lavfi", "-i", "sine=d=" + seconds,
                "-vf", "geq=lum='20+20*floor(T)':cb=128:cr=128", "-pix_fmt", "yuv420p"));
        all.addAll(List.of(options));
        return Clips.make(folder, "mp4", all.toArray(String[]::new));
    }

    private byte[] clip (double seconds) throws Exception {
        return clip(seconds, "360x640");
    }

    private JsonNode probe (byte[] video) throws Exception {
        Path file = Files.write(Files.createTempFile(folder, "probe", ".mp4"), video);
        Process process = new ProcessBuilder("ffprobe", "-v", "error", "-show_streams", "-show_format", "-show_chapters", "-of", "json", file.toString()).start();
        return new ObjectMapper().readTree(process.getInputStream().readAllBytes());
    }

    private Clip fine (byte[] video) {
        ClipCheck.Look look = check.look(video);
        assertNull(look.reason());
        return look.clip();
    }

    private void refused (String reason, byte[] video) {
        ClipCheck.Look look = check.look(video);
        assertEquals(reason, look.reason());
        assertNull(look.clip());
    }

    /** The faces of the first seconds. All others show nobody. */
    private void people (SafetyCheck.Face... faces) {
        safety.faces.clear();
        safety.otherwise = List.of();
        for (int second = 0; second < faces.length; second++) {
            safety.faces.put(second, List.of(faces[second]));
        }
    }

    @Test
    void keepsAFineClipWithoutSoundAndDetails () throws Exception {
        byte[] video = clip(5, "360x640", "-metadata", "title=MY-HOME", "-metadata", "location=+12.9716+077.5946/", "-metadata", "comment=MY-HOME", "-f", "mov");
        assertEquals(2, probe(video).path("streams").size(), "it has sound");
        String before = new String(video, StandardCharsets.ISO_8859_1);
        assertTrue(before.contains("MY-HOME") && before.contains("+12.97"));
        Clip clip = fine(video);
        assertEquals("360x640", clip.width() + "x" + clip.height());
        assertEquals(5000, clip.millis(), 100);
        JsonNode clean = probe(clip.video());
        assertEquals(1, clean.path("streams").size());
        assertEquals("h264 yuv420p 30/1", clean.at("/streams/0/codec_name").asText() + " " + clean.at("/streams/0/pix_fmt").asText() + " " + clean.at("/streams/0/r_frame_rate").asText());
        String bytes = new String(clip.video(), StandardCharsets.ISO_8859_1);
        assertFalse(bytes.contains("MY-HOME") || bytes.contains("+12.97"));
        assertEquals(Set.of(0, 1, 2, 3, 4), safety.looked, "one picture for each second");
        assertEquals(480, Clips.open(clip.small()).getHeight());
        assertEquals(0, BySecond.second(clip.small()));
    }

    @Test
    void isMadeSmallerAndNeverLarger () throws Exception {
        Clip wide = fine(clip(3, "1922x1082"));
        assertEquals("1280x720", wide.width() + "x" + wide.height());
        assertEquals(480, Clips.open(wide.small()).getWidth());
        Clip odd = fine(clip(3, "362x500", "-aspect", "362:500"));
        assertEquals("362x500", odd.width() + "x" + odd.height());
    }

    @Test
    void theLengthCounts () throws Exception {
        refused("short", clip(2));
        refused("short", clip(2.5));
        assertEquals(Set.of(), safety.looked, "nothing was paid for them");
        assertEquals(3000, fine(clip(3)).millis(), 100);
        assertEquals(Set.of(0, 1, 2), safety.looked);
        Clip cut = fine(clip(14));
        assertEquals(10_000, cut.millis(), 50);
        assertEquals(new TreeSet<>(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)), safety.looked, "never more than ten pictures");
    }

    @Test
    void aTurnedClipStandsUpright () throws Exception {
        Path lying = Files.write(folder.resolve("lying.mp4"), clip(3, "640x360"));
        byte[] turned = Clips.make(folder, "mp4", "-display_rotation", "90", "-i", lying.toString(), "-c", "copy");
        Clip clip = fine(turned);
        assertEquals("360x640", clip.width() + "x" + clip.height());
        assertFalse(probe(clip.video()).toString().contains("rotation"), "the pictures themselves were turned");
        BufferedImage small = Clips.open(clip.small());
        assertTrue(small.getHeight() > small.getWidth());
    }

    @Test
    void aSmallClipIsRefused () throws Exception {
        refused("small", clip(3, "200x400"));
        refused("small", clip(3, "640x338"));
        fine(clip(3, "640x340"));
    }

    /** The copy has a long side of 1280, so the short one can become too small for the AI model. */
    @Test
    void aVeryNarrowClipIsRefused () throws Exception {
        refused("small", clip(3, "360x2400"));
        assertEquals(Set.of(), safety.looked);
    }

    /** A tiny file can say that its pictures are huge, and ffmpeg would take gigabytes for them. */
    @Test
    void aHugeClipIsRefusedBeforeItIsOpened () throws Exception {
        long start = System.nanoTime();
        refused("unreadable", Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=black:s=7680x4320:r=1:d=3", "-preset", "ultrafast", "-pix_fmt", "yuv420p"));
        refused("unreadable", Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=black:s=1920x1080:r=600:d=3", "-preset", "ultrafast", "-pix_fmt", "yuv420p"));
        assertEquals(Set.of(), safety.looked);
        fine(Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=black:s=3840x2160:r=60:d=3", "-preset", "ultrafast", "-pix_fmt", "yuv420p"));
        assertTrue(System.nanoTime() - start < 60_000_000_000L);
    }

    @Test
    void whatIsNoVideoIsRefused () throws Exception {
        byte[] video = clip(3);
        for (byte[] file : List.of("<html>this is no video and never was</html>".getBytes(), "#EXTM3U\n#EXTINF:1,\nfile:///etc/hosts\n".getBytes(), new byte[0],
                Arrays.copyOf(video, 200), Clips.make(folder, "mp4", "-f", "lavfi", "-i", "sine=d=4"),
                Clips.picture("png", 500, 500, Color.BLUE))) {
            refused("unreadable", file);
        }
        Path one = Files.write(folder.resolve("one.mp4"), video);
        refused("unreadable", Clips.make(folder, "mp4", "-i", one.toString(), "-i", one.toString(), "-map", "0:v", "-map", "1:v", "-c", "copy"));
        assertEquals(Set.of(), safety.looked);
    }

    @Test
    void oneBadPictureIsEnough () throws Exception {
        safety.refusedAt = 3;
        refused("unsafe", clip(5));
        assertEquals(Set.of(), safety.forPeople);
        // Also when another picture could not be checked
        safety.unknownAt = 0;
        safety.refusedAt = 1;
        refused("unsafe", clip(3));
    }

    @Test
    void halfOfThePicturesNeedAFace () throws Exception {
        byte[] video = clip(6);
        people();
        refused("nobody", video);
        people(ADULT, ADULT);
        refused("nobody", video);
        people(ADULT, ADULT, ADULT);
        fine(video);
    }

    @Test
    void twoPeopleAreTooMany () throws Exception {
        byte[] video = clip(4);
        List<SafetyCheck.Face> two = List.of(ADULT, new SafetyCheck.Face(30, 40, .1));
        safety.faces.put(1, two);
        fine(video);
        safety.faces.put(2, two);
        refused("several", video);
        List<SafetyCheck.Face> somebodyBehind = List.of(new SafetyCheck.Face(30, 40, .05), ADULT);
        safety.faces.putAll(Map.of(1, somebodyBehind, 2, somebodyBehind));
        fine(video);
    }

    /** One mistake is forgiven when there are enough other pictures. */
    @Test
    void onlyAdults () throws Exception {
        byte[] six = clip(6);
        people(ADULT, ADULT, YOUNG, ADULT, ADULT, ADULT);
        fine(six);
        people(ADULT, YOUNG, ADULT, ADULT, YOUNG, ADULT);
        refused("adult", six);
        byte[] three = clip(3);
        people(ADULT, YOUNG, ADULT);
        refused("adult", three);
        people(ADULT, ADULT, ADULT);
        fine(three);
        people(ADULT, YOUNG, ADULT, ADULT);
        refused("adult", clip(8));
        // Whoever stands behind counts too
        people(ADULT, ADULT, ADULT);
        safety.faces.put(1, List.of(ADULT, new SafetyCheck.Face(8, 12, .01)));
        refused("adult", three);
    }

    @Test
    void wellKnownPeopleAreLookedForInTheBestTwoPictures () throws Exception {
        byte[] video = clip(5);
        safety.faces.put(1, List.of(new SafetyCheck.Face(25, 35, .3)));
        safety.faces.put(4, List.of(new SafetyCheck.Face(25, 35, .25)));
        fine(video);
        assertEquals(Set.of(1, 4), safety.forPeople);
        safety.people = SafetyCheck.Verdict.REFUSED;
        refused("known", video);
        safety.people = SafetyCheck.Verdict.UNKNOWN;
        assertThrows(Busy.class, () -> check.look(video));
    }

    @Test
    void withoutAnAnswerItIsNeverFine () throws Exception {
        byte[] video = clip(3);
        safety.unknownAt = 1;
        assertThrows(Busy.class, () -> check.look(video));
        assertTrue(waited.get() >= 5000 && waited.get() <= 10_000, "waited " + waited.get());
        safety.unknowns.set(2);
        fine(video);
    }

    @Test
    void cutsToTheSecondsThatWerePaid () throws Exception {
        byte[] cut = check.cut(fine(clip(9)).video(), 5);
        JsonNode probe = probe(cut);
        assertEquals(5.0, probe.at("/format/duration").asDouble(), .05);
        assertEquals(1, probe.path("streams").size());
        assertNull(check.cut("no video at all, only words".getBytes(), 5));
    }

    @Test
    void ourOwnClipsAreOnlyMadeClean () throws Exception {
        safety.otherwise = List.of();
        assertEquals(3000, check.clean(clip(3)).clip().millis(), 100);
        assertEquals("short", check.clean(clip(2)).reason());
        assertEquals(Set.of(), safety.looked);
    }

    @Test
    void leavesNothingBehind () throws Exception {
        Set<String> before = folders();
        fine(clip(3));
        refused("unreadable", new byte[100]);
        assertEquals(before, folders());
    }

    private static Set<String> folders () throws Exception {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.map(path -> path.getFileName().toString()).filter(name -> name.startsWith("pixel-look-")).collect(Collectors.toSet());
        }
    }
}
