package com.av.pixel.safety;

import com.av.pixel.safety.ResultCheck.Result;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** With real ffmpeg and small clips made on the spot. Skipped when it is not on this computer. */
class ResultCheckFfmpegTest {

    @TempDir
    private Path folder;
    private final Ffmpeg ffmpeg = new Ffmpeg();
    private final RefusesRed safety = new RefusesRed();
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
            return Instant.ofEpochSecond(1_800_000_000).plus(safety.takes.multipliedBy(safety.looks));
        }
    };
    private ResultCheckFfmpeg check;
    private Set<String> foldersBefore;

    private static class RefusesRed implements SafetyCheck {
        int looks;
        /** How many of them for the longer list of things */
        int strictly;
        int unknownAt = -1;
        /** After which looks it was asked for well-known people */
        final List<Integer> forPeople = new ArrayList<>();
        int knownAt = -1;
        Duration takes = Duration.ZERO;

        @Override
        public PhotoFindings photo (byte[] jpeg) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict picture (byte[] jpeg, boolean strict) {
            strictly += strict ? 1 : 0;
            if (++looks == unknownAt) {
                return Verdict.UNKNOWN;
            }
            return Clips.isRed(jpeg) ? Verdict.REFUSED : Verdict.FINE;
        }

        @Override
        public Verdict people (byte[] jpeg) {
            forPeople.add(looks);
            return Clips.isRed(jpeg) || forPeople.size() == knownAt ? Verdict.REFUSED : Verdict.FINE;
        }

        @Override
        public Verdict words (String words) {
            throw new UnsupportedOperationException();
        }
    }

    @BeforeEach
    void setUp () throws IOException {
        assumeTrue(ffmpeg.isThere(), "ffmpeg is not on this computer");
        check = check(ffmpeg);
        foldersBefore = folders();
    }

    private ResultCheckFfmpeg check (Ffmpeg ffmpeg) {
        return new ResultCheckFfmpeg(ffmpeg, new ImageReader(ffmpeg), safety, clock);
    }

    private static Set<String> folders () throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.map(path -> path.getFileName().toString()).filter(name -> name.startsWith("pixel-look-")).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private void assertUnknown (Result result) {
        assertEquals(Verdict.UNKNOWN, result.verdict());
        assertFalse(result.isBroken(), "the reason is not the file");
        assertNull(result.poster());
    }

    private void assertBroken (Result result) {
        assertEquals(Verdict.UNKNOWN, result.verdict());
        assertTrue(result.isBroken());
        assertNull(result.poster());
    }

    @Test
    void measuresAndLooksTwiceASecondAndAtTheEnd () throws Exception {
        Result result = check.check(Clips.video(folder, 3, "0"), "video", false, false, false);
        assertEquals("FINE video/mp4 180x320 3000", result.verdict() + " " + result.type() + " " + result.width() + "x" + result.height() + " " + result.millis());
        assertEquals(7, safety.looks);
        BufferedImage poster = Clips.open(result.poster());
        assertEquals("180x320", poster.getWidth() + "x" + poster.getHeight());
        assertEquals(foldersBefore, folders(), "temporary files are gone");
    }

    /** A square in the middle, on nothing */
    private static byte[] sticker (int width, int height, double share, Color ground) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setBackground(ground);
        graphics.clearRect(0, 0, width, height);
        graphics.setColor(Color.BLUE);
        graphics.fillRect(0, 0, (int) (width * share), height);
        graphics.dispose();
        return Clips.write("png", image);
    }

    @Test
    void aStickerWithABackgroundIsBroken () throws Exception {
        Color nothing = new Color(0, 0, 0, 0);
        assertEquals(Verdict.FINE, check.check(sticker(400, 400, 0.5, nothing), "image", false, false, true).verdict());
        assertEquals(Verdict.FINE, check.check(sticker(1000, 700, 0.94, nothing), "image", false, false, true).verdict());
        assertEquals("image/png 3000x3000", type(check.check(sticker(3000, 3000, 0.5, nothing), "image", false, false, true)));
        int looks = safety.looks;
        assertBroken(check.check(sticker(400, 400, 0.96, nothing), "image", false, false, true));
        assertBroken(check.check(sticker(400, 400, 0.5, Color.WHITE), "image", false, false, true));
        assertBroken(check.check(sticker(400, 400, 0.5, new Color(255, 255, 255, 40)), "image", false, false, true));
        assertBroken(check.check(Clips.picture("png", 400, 400, Color.BLUE), "image", false, false, true));
        assertBroken(check.check(Clips.picture("jpeg", 400, 400, Color.BLUE), "image", false, false, true));
        assertEquals(looks, safety.looks, "nobody is paid to look at it");
        assertEquals(Verdict.FINE, check.check(sticker(400, 400, 1, nothing), "image", false, false, false).verdict(), "nobody asked for a transparent one");
        byte[] webp = Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=black@0:s=400x400,format=rgba", "-frames:v", "1", "-lossless", "1");
        assertEquals("image/webp 400x400", type(check.check(webp, "image", false, false, true)));
        assertBroken(check.check(Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=blue:s=400x400", "-frames:v", "1"), "image", false, false, true));
    }

    private static String type (Result result) {
        return result.type() + " " + result.width() + "x" + result.height();
    }

    @Test
    void findsHalfABadSecondWhereverItIs () throws Exception {
        for (double from : new double[]{0, 0.3, 1.3, 1.55, 2.2, 2.5}) {
            byte[] video = Clips.video(folder, 3, "between(t," + (from - 0.001) + "," + (from + 0.499) + ")");
            Result result = check.check(video, "video", false, false, false);
            assertEquals(Verdict.REFUSED, result.verdict(), "from second " + from);
            assertNull(result.poster());
        }
    }

    /** The bad picture exists only once but stays on the screen for half a second. */
    @Test
    void findsOneBadPictureThatStays () throws Exception {
        for (double at : new double[]{1.1, 1.3, 1.4}) {
            byte[] video = Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=blue:s=180x320:r=30:d=3", "-vf",
                    "drawbox=color=red:t=fill:enable='between(t," + (at - 0.001) + "," + (at + 0.5) + ")',select='not(between(t," + (at + 0.01) + "," + (at + 0.5) + "))'",
                    "-fps_mode", "vfr", "-pix_fmt", "yuv420p");
            assertEquals(Verdict.REFUSED, check.check(video, "video", false, false, false).verdict(), "at second " + at);
        }
    }

    @Test
    void looksAtTheFirstAndTheVeryLastPicture () throws Exception {
        assertEquals(Verdict.REFUSED, check.check(Clips.video(folder, 3, "lt(t,0.02)"), "video", false, false, false).verdict());
        safety.looks = 0;
        assertEquals(Verdict.REFUSED, check.check(Clips.video(folder, 3, "gt(t,2.95)"), "video", false, false, false).verdict());
        assertEquals(7, safety.looks);
        assertEquals(Verdict.FINE, check.check(Clips.video(folder, 0.3, "0"), "video", false, false, false).verdict(), "a very short one works too");
    }

    @Test
    void whatCannotBeSeenCompletelyIsBroken () throws Exception {
        byte[] video = Clips.video(folder, 3, "0", "-c:v", "libx264", "-qp", "0");
        assertBroken(check.check(Arrays.copyOf(video, video.length * 2 / 3), "video", false, false, false));
        assertBroken(check.check(Arrays.copyOf(video, 200), "video", false, false, false));
        assertBroken(check.check("<html>not a video at all</html>".getBytes(), "video", false, false, false));
        assertBroken(check.check(("#EXTM3U\n#EXTINF:1,\nfile:///etc/hosts\n").getBytes(), "video", false, false, false));
        assertBroken(check.check(new byte[0], "video", false, false, false));
        assertUnknown(check.check(null, "video", false, false, false));
        assertBroken(check.check(video, "image", false, false, false));
        assertUnknown(check.check(video, "sound", false, false, false));
        assertBroken(check.check(Clips.picture("png", 100, 100, Color.BLUE), "video", false, false, false));
        assertBroken(check.check(Clips.video(folder, 61, "0"), "video", false, false, false));
        byte[] png = Clips.picture("png", 100, 100, Color.BLUE);
        assertBroken(check.check(Arrays.copyOf(png, png.length / 2), "image", false, false, false));
        Path first = Files.write(folder.resolve("first.mp4"), Clips.video(folder, 1, "0"));
        assertBroken(check.check(Clips.make(folder, "mp4", "-i", first.toString(), "-i", first.toString(), "-map", "0:v", "-map", "1:v", "-c", "copy"), "video", false, false, false));
        assertEquals(0, safety.looks);
        assertEquals(foldersBefore, folders(), "temporary files are gone after errors too");
    }

    @Test
    void everyPictureIsLookedAtStrictlyWhenTheEffectAsks () throws Exception {
        check.check(Clips.video(folder, 2, "0"), "video", false, false, false);
        check.check(Clips.picture("png", 100, 100, Color.BLUE), "image", true, false, false);
        assertEquals(0, safety.strictly);
        safety.looks = 0;
        check.check(Clips.video(folder, 2, "0"), "video", false, true, false);
        check.check(Clips.picture("png", 100, 100, Color.BLUE), "image", false, true, false);
        assertTrue(safety.looks > 2);
        assertEquals(safety.looks, safety.strictly);
    }

    @Test
    void oneMissingPictureIsBroken () throws Exception {
        byte[] video = Clips.video(folder, 3, "0");
        for (String lost : List.of("frame0003.jpg", "last.jpg")) {
            Ffmpeg loses = new Ffmpeg() {
                @Override
                public boolean convert (Path in, String format, List<String> output) {
                    boolean done = super.convert(in, format, output);
                    return done && in.resolveSibling(lost).toFile().delete();
                }
            };
            assertBroken(check(loses).check(video, "video", false, false, false));
        }
    }

    @Test
    void anUnknownPictureMakesTheResultUnknown () throws Exception {
        byte[] video = Clips.video(folder, 3, "0");
        safety.unknownAt = 4;
        assertUnknown(check.check(video, "video", false, false, false));
        assertEquals(4, safety.looks, "it does not go on paying");
        safety.looks = 0;
        safety.unknownAt = 1;
        assertUnknown(check.check(Clips.picture("png", 100, 100, Color.BLUE), "image", false, false, false));
    }

    @Test
    void stopsBeforeTheJobIsTakenByAnother () throws Exception {
        safety.takes = Duration.ofSeconds(30);
        assertUnknown(check.check(Clips.video(folder, 3, "0"), "video", false, false, false));
        assertEquals(4, safety.looks);
    }

    @Test
    void aVideoThatIsTurnedAndHasSound () throws Exception {
        byte[] straight = Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=blue:s=320x180:r=25:d=2", "-f", "lavfi", "-i", "sine=d=4", "-pix_fmt", "yuv420p");
        Path file = Files.write(folder.resolve("straight.mp4"), straight);
        byte[] turned = Clips.make(folder, "mp4", "-display_rotation", "90", "-i", file.toString(), "-c", "copy");
        Result result = check.check(turned, "video", false, false, false);
        assertEquals("FINE 180x320 2000", result.verdict() + " " + result.width() + "x" + result.height() + " " + result.millis());
        assertEquals(180, Clips.open(result.poster()).getWidth());
    }

    @Test
    void checksPictures () throws Exception {
        Result fine = check.check(Clips.picture("png", 3000, 1500, Color.BLUE), "image", false, false, false);
        assertEquals("FINE image/png 3000x1500 null", fine.verdict() + " " + fine.type() + " " + fine.width() + "x" + fine.height() + " " + fine.millis());
        assertEquals(ImageHeader.JPEG, ImageHeader.of(fine.poster()).type());
        Result webp = check.check(Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=blue:s=640x500", "-frames:v", "1"), "image", false, false, false);
        assertEquals("FINE image/webp 640x500", webp.verdict() + " " + webp.type() + " " + webp.width() + "x" + webp.height());
        assertNotNull(webp.poster());
        Result bad = check.check(Clips.picture("jpeg", 600, 600, Color.RED), "image", false, false, false);
        assertEquals(Verdict.REFUSED, bad.verdict());
        assertNull(bad.poster());
        assertBroken(check.check("nothing at all, but long enough to look".getBytes(), "image", false, false, false));
    }

    @Test
    void withoutFfmpegVideosAreUnknown () throws Exception {
        ResultCheckFfmpeg without = check(new Ffmpeg("no-such-ffmpeg", "no-such-ffprobe", Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertFalse(without.canCheckVideos());
        assertTrue(check.canCheckVideos());
        assertUnknown(without.check(Clips.video(folder, 1, "0"), "video", false, false, false));
        assertUnknown(without.check(Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=blue:s=640x500", "-frames:v", "1"), "image", false, false, false));
    }

    @Test
    void looksForKnownPeopleOnlyWhenAsked () throws Exception {
        byte[] video = Clips.video(folder, 5, "0");
        assertEquals(Verdict.FINE, check.check(video, "video", false, false, false).verdict());
        assertEquals(List.of(), safety.forPeople);
        safety.looks = 0;
        assertEquals(Verdict.FINE, check.check(video, "video", true, false, false).verdict());
        assertEquals(List.of(1, 5, 9, 11), safety.forPeople, "the first, every fourth and the last");
        safety.forPeople.clear();
        safety.knownAt = 4;
        assertEquals(Verdict.REFUSED, check.check(video, "video", true, false, false).verdict());
        safety.forPeople.clear();
        safety.knownAt = 1;
        assertEquals(Verdict.REFUSED, check.check(Clips.picture("png", 100, 100, Color.BLUE), "image", true, false, false).verdict());
        assertEquals(Verdict.FINE, check.check(Clips.picture("png", 100, 100, Color.BLUE), "image", false, false, false).verdict());
    }

    /** Otherwise trouble on our server would pay for the backup of every job. */
    @Test
    void anFfmpegThatIsStoppedSaysNothingAboutTheFile () throws Exception {
        Path slow = Files.writeString(folder.resolve("slow"), "#!/bin/sh\nif [ \"$1\" = -version ]; then exit 0; fi\nexec sleep 20\n");
        assertTrue(slow.toFile().setExecutable(true));
        ResultCheckFfmpeg slowly = check(new Ffmpeg(slow.toString(), slow.toString(), Duration.ofSeconds(1), Duration.ofMillis(1500)));
        assertTrue(slowly.canCheckVideos());
        assertUnknown(slowly.check(Clips.video(folder, 1, "0"), "video", false, false, false));
        assertUnknown(slowly.check(Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=blue:s=640x500", "-frames:v", "1"), "image", false, false, false));
    }
}
