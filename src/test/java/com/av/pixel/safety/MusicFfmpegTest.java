package com.av.pixel.safety;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** With real ffmpeg and small files made on the spot. Skipped when it is not on this computer. */
class MusicFfmpegTest {

    @TempDir
    private Path folder;
    private final Ffmpeg ffmpeg = new Ffmpeg();
    private final Music music = new MusicFfmpeg(ffmpeg);

    @BeforeEach
    void setUp () {
        assumeTrue(ffmpeg.isThere(), "ffmpeg is not on this computer");
    }

    /** As we make our own: a tone and a small black picture */
    private byte[] beat (double seconds) throws Exception {
        return Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=black:s=64x64:r=5:d=" + seconds, "-f", "lavfi", "-i", "sine=frequency=440:duration=" + seconds,
                "-pix_fmt", "yuv420p", "-c:a", "aac");
    }

    private Path file (byte[] body) throws Exception {
        return Files.write(Files.createTempFile(folder, "file", ".mp4"), body);
    }

    private double seconds (byte[] video) throws Exception {
        String probe = ffmpeg.probeVideo(file(video), "mp4", folder.resolve("probe"));
        Matcher seconds = Pattern.compile("\"duration\": \"([0-9.]+)\"").matcher(probe);
        assertTrue(seconds.find(), probe);
        return Double.parseDouble(seconds.group(1));
    }

    /** @return the loudest moment between two times, in dB. Silence is -91 */
    private double loud (byte[] video, double from, double to) throws Exception {
        Path says = folder.resolve("says");
        Process process = new ProcessBuilder(List.of("ffmpeg", "-nostdin", "-hide_banner", "-i", file(video).toString(), "-map", "0:a:0", "-af",
                "atrim=" + from + ":" + to + ",volumedetect", "-f", "null", "-")).redirectErrorStream(true).redirectOutput(says.toFile()).start();
        assertEquals(0, process.waitFor());
        Matcher loudest = Pattern.compile("max_volume: (-?[0-9.]+) dB").matcher(Files.readString(says));
        assertTrue(loudest.find());
        return Double.parseDouble(loudest.group(1));
    }

    private byte[] pictures (byte[] video) throws Exception {
        return Clips.make(folder, "h264", "-i", file(video).toString(), "-map", "0:v:0", "-c", "copy", "-bsf:v", "h264_mp4toannexb");
    }

    @Test
    void shorterMusicBeginsAgain () throws Exception {
        byte[] video = Clips.video(folder, 4, "0");
        assertFalse(ffmpeg.hasSound(file(video), "mp4", folder.resolve("probe")));
        byte[] both = music.under(video, beat(1.5), 4000);
        assertNotNull(both);
        assertTrue(ffmpeg.hasSound(file(both), "mp4", folder.resolve("probe")));
        assertEquals(4, seconds(both), 0.05);
        assertTrue(loud(both, 0, 1) > -30 && loud(both, 2.5, 3.5) > -30, "there is music until the end");
        assertArrayEquals(pictures(video), pictures(both), "the pictures are the same");
        assertArrayEquals(both, music.under(video, beat(1.5), 4000), "and another try gives the same");
    }

    @Test
    void longerMusicIsCutAndFadesOut () throws Exception {
        byte[] both = music.under(Clips.video(folder, 2, "0"), beat(6), 2000);
        assertEquals(2, seconds(both), 0.05);
        assertTrue(loud(both, 1.98, 3) < loud(both, 0.5, 1.5) - 15);
    }

    /** DreamActor sends one, and it is silent. */
    @Test
    void theOldSoundIsReplaced () throws Exception {
        byte[] silent = Clips.make(folder, "mp4", "-f", "lavfi", "-i", "color=blue:s=180x320:r=30:d=2", "-f", "lavfi", "-i", "anullsrc=d=2", "-shortest", "-pix_fmt", "yuv420p");
        assertTrue(loud(silent, 0, 2) < -80);
        assertTrue(loud(music.under(silent, beat(2), 2000), 0, 1) > -30);
    }

    @Test
    void whatCannotBeReadGivesNothing () throws Exception {
        byte[] video = Clips.video(folder, 2, "0");
        assertNull(music.under(video, "no music".getBytes(), 2000));
        assertNull(music.under(video, Clips.video(folder, 2, "0"), 2000), "a file without sound");
        assertNull(music.under("no video".getBytes(), beat(2), 2000));
    }
}
