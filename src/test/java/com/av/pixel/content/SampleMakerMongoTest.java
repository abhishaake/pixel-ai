package com.av.pixel.content;

import com.av.pixel.content.SampleMaker.Sample;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.store.FolderContentStore;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

/** What somebody gets for a file of a phone or a computer. Needs a real MongoDB, see CreditGrantServiceMongoTest, and ffmpeg. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class SampleMakerMongoTest {

    private static final int KB = 1024;

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private Ffmpeg ffmpeg;
    private SampleMaker samples;

    @BeforeEach
    void setUp () {
        ffmpeg = new Ffmpeg();
        assumeTrue(ffmpeg.isThere(), "ffmpeg is not on this computer");
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        samples = maker(ffmpeg);
        mongo.save(new Effect().setId("one"));
    }

    private SampleMaker maker (Ffmpeg ffmpeg) {
        ContentConfig config = new ContentConfig(ContentConfig.TEST, new FolderContentStore(folder.resolve("store")));
        return new SampleMaker(config, ffmpeg, new ImageReader(ffmpeg), new MediaService(config, mongo, new AdminLog(mongo), mock(PrivateFiles.class)), mongo);
    }

    @AfterEach
    void tearDown () throws IOException {
        if (client != null) {
            mongo.getDb().drop();
            client.close();
        }
    }

    /** A file made on the spot: blue, then red, then green, a second each. */
    private byte[] film (String type, String size, int seconds, String... options) throws Exception {
        Path out = Files.createTempFile(folder, "film", "." + type);
        List<String> command = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error", "-y"));
        for (String colour : List.of("blue", "red", "green")) {
            command.addAll(List.of("-f", "lavfi", "-i", "color=" + colour + ":s=" + size + ":r=60:d=" + seconds / 3.0));
        }
        command.addAll(List.of("-f", "lavfi", "-i", "sine=d=" + seconds));
        command.addAll(List.of("-filter_complex", "[0][1][2]concat=n=3[v]", "-map", "[v]"));
        command.addAll(List.of(options));
        command.add(out.toString());
        run(command);
        return Files.readAllBytes(out);
    }

    private static void run (List<String> command) throws Exception {
        Process process = new ProcessBuilder(command).inheritIO().start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0, command::toString);
    }

    private static InputStream in (byte[] file) {
        return new ByteArrayInputStream(file);
    }

    private Path file (MediaAsset asset) {
        return folder.resolve("store/public").resolve(asset.getKey());
    }

    private String probe (MediaAsset asset) throws Exception {
        Path answer = folder.resolve("probe.txt");
        Process process = new ProcessBuilder("ffprobe", "-v", "error", "-show_streams", "-show_format", file(asset).toString()).redirectOutput(answer.toFile()).start();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        return Files.readString(answer);
    }

    /** Red, green or blue: what is strongest in the middle of the first picture. */
    private String colour (MediaAsset asset) throws Exception {
        Color middle = middle(asset);
        return middle.getRed() > middle.getGreen() && middle.getRed() > middle.getBlue() ? "red" : middle.getGreen() > middle.getBlue() ? "green" : "blue";
    }

    private Color middle (MediaAsset asset) throws Exception {
        Path png = folder.resolve("look.png");
        run(List.of("ffmpeg", "-nostdin", "-v", "error", "-y", "-i", file(asset).toString(), "-frames:v", "1", png.toString()));
        BufferedImage image = ImageIO.read(png.toFile());
        return new Color(image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
    }

    private static void assertSize (int width, int height, MediaAsset asset) {
        assertEquals(width + "x" + height, asset.getWidth() + "x" + asset.getHeight(), asset.getId());
    }

    private MediaAsset saved (String name) {
        return mongo.findById("fx/one/" + name, MediaAsset.class);
    }

    /** Lying on its side with a note to turn it, in the colours of a new iPhone, with the place where it was filmed. */
    @Test
    void aFilmOfAnIphone () throws Exception {
        Path flat = folder.resolve("flat.mov");
        Files.write(flat, film("mov", "1920x1080", 6, "-map", "3", "-c:v", "libx265", "-x265-params", "log-level=error", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le",
                "-tag:v", "hvc1", "-color_primaries", "bt2020", "-color_trc", "arib-std-b67", "-colorspace", "bt2020nc", "-c:a", "aac"));
        Path turned = folder.resolve("turned.mov");
        run(List.of("ffmpeg", "-nostdin", "-v", "error", "-y", "-display_rotation", "-90", "-i", flat.toString(), "-c", "copy", "-metadata", "location=+28.6139+077.2090/",
                "-metadata", "model=iPhone 17", "-movflags", "use_metadata_tags", turned.toString()));
        assertTrue(Files.readString(turned, StandardCharsets.ISO_8859_1).contains("+28.6139"));

        Sample sample = samples.result("one", in(Files.readAllBytes(turned)), false);
        assertEquals("video 6 true", sample.kind() + " " + sample.seconds() + " " + sample.sound());
        assertEquals(Set.of("fx/one/poster", "fx/one/large", "fx/one/loop", "fx/one/full"), sample.media().keySet());
        MediaAsset poster = sample.media().get("fx/one/poster"), large = sample.media().get("fx/one/large"), loop = sample.media().get("fx/one/loop"),
                full = sample.media().get("fx/one/full");
        assertSize(450, 800, poster);
        assertSize(1080, 1920, large);
        assertSize(432, 768, loop);
        assertSize(720, 1280, full);
        assertEquals(poster, saved("poster"));
        assertNotNull(poster.getBlur());
        assertNull(poster.getFocus());
        for (MediaAsset clip : List.of(loop, full)) {
            String all = probe(clip);
            assertTrue(all.contains("codec_name=h264") && all.contains("pix_fmt=yuv420p\n") && all.contains("color_primaries=bt709") && all.contains("color_transfer=bt709") && all.contains("color_space=bt709") && all.contains("r_frame_rate=30/1"), all);
            assertFalse(all.contains("rotation") || all.contains("iPhone") || all.contains("28.6"), all);
        }
        assertTrue(probe(full).contains("codec_name=aac"));
        assertFalse(probe(loop).contains("codec_type=audio"));
        assertTrue(Math.abs(loop.getMillis() - 3000) < 100, "millis " + loop.getMillis());
        assertTrue(Math.abs(full.getMillis() - 6000) < 100, "millis " + full.getMillis());
        assertEquals("blue blue blue", colour(poster) + " " + colour(loop) + " " + colour(full));
        Color blue = middle(poster);
        assertTrue(blue.getBlue() > 200 && blue.getRed() < 60, blue.toString());
    }

    @Test
    void aFilmWithoutSoundShownFromItsEnd () throws Exception {
        Sample sample = samples.result("one", in(film("mp4", "202x360", 12, "-c:v", "libx264", "-pix_fmt", "yuv420p")), true);
        assertEquals("video 12 false", sample.kind() + " " + sample.seconds() + " " + sample.sound());
        assertEquals("green green green blue", colour(saved("poster")) + " " + colour(saved("large")) + " " + colour(saved("loop")) + " " + colour(saved("full")));
        for (String name : List.of("poster", "large", "loop", "full")) {
            assertSize(202, 360, saved(name));
        }
        assertFalse(probe(saved("full")).contains("codec_type=audio"));
        assertTrue(Math.abs(saved("loop").getMillis() - 3000) < 100, "millis " + saved("loop").getMillis());

        // Shorter than the clip of a card
        samples.result("one", in(film("mp4", "202x360", 1, "-c:v", "libx264", "-pix_fmt", "yuv420p")), true);
        assertTrue(saved("loop").getMillis() < 1100);
    }

    @Test
    void soundThatIsLongerThanThePicture () throws Exception {
        byte[] film = film("mp4", "180x320", 3, "-map", "3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-af", "apad=pad_dur=4", "-c:a", "aac");
        assertEquals(3, samples.result("one", in(film), true).seconds());
        assertEquals("green", colour(saved("poster")));
    }

    @Test
    void aPictureTakesTheOldFilmAway () throws Exception {
        samples.result("one", in(film("mp4", "180x320", 1, "-c:v", "libx264", "-pix_fmt", "yuv420p")), false);
        BufferedImage image = new BufferedImage(1536, 2048, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, 0xff000000 | ((x * 7 ^ y * 13) & 0x1f) * 0x10203 + x / 16 * 0x100);
            }
        }
        Path png = folder.resolve("picture.png");
        ImageIO.write(image, "png", png.toFile());
        Sample sample = samples.result("one", Files.newInputStream(png), false);
        assertEquals("image null false", sample.kind() + " " + sample.seconds() + " " + sample.sound());
        assertEquals(Set.of("fx/one/poster", "fx/one/large", "fx/one/loop", "fx/one/full"), sample.media().keySet());
        assertNull(sample.media().get("fx/one/loop"));
        assertNull(saved("loop"));
        assertNull(saved("full"));
        assertSize(450, 600, saved("poster"));
        assertSize(1080, 1440, saved("large"));
        assertTrue(saved("poster").getBytes() <= 80 * KB && saved("large").getBytes() <= 400 * KB, "much detail, so with less quality");

        Sample before = samples.before("one", Files.newInputStream(png));
        assertEquals(Set.of("fx/one/before"), before.media().keySet());
        assertSize(450, 600, saved("before"));
    }

    @Test
    void aSmallPictureStaysSmall () throws Exception {
        Path small = folder.resolve("small.jpg");
        ImageIO.write(new BufferedImage(301, 401, BufferedImage.TYPE_INT_RGB), "jpg", small.toFile());
        samples.result("one", Files.newInputStream(small), false);
        assertSize(301, 401, saved("poster"));
        assertSize(301, 401, saved("large"));
        MediaAsset picture = samples.picture("pic/valentine/header", in(Fixture.file("small.webp")));
        assertEquals("image/webp pic/valentine/header", picture.getType() + " " + picture.getId());
        assertNotNull(picture.getBlur());
    }

    @Test
    void pictureOfABanner () throws Exception {
        Path wide = folder.resolve("wide.jpg");
        ImageIO.write(new BufferedImage(3000, 1000, BufferedImage.TYPE_INT_RGB), "jpg", wide.toFile());
        assertSize(1080, 360, samples.picture("pic/wide", Files.newInputStream(wide)));
        for (String name : new String[]{null, "fx/one/poster", "pic/", "pic/../x", "pic/A", "ref/pic/x"}) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> samples.picture(name, in(new byte[1]))).getHttpStatus(), name);
        }
    }

    private void assertRefused (HttpStatus status, String part, byte[] file) {
        Error refused = assertThrows(Error.class, () -> samples.result("one", in(file), false));
        assertEquals(status, refused.getHttpStatus());
        assertTrue(refused.getMessage().contains(part), refused.getMessage());
    }

    @Test
    void whatCannotBeUsedChangesNothing () throws Exception {
        byte[] good = film("mp4", "180x320", 2, "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart");
        samples.result("one", in(good), false);
        List<MediaAsset> before = mongo.findAll(MediaAsset.class);
        String help = "We can't read this file. Save the picture as JPEG or PNG, or the video as MP4.";
        byte[] heic = new byte[4000];
        System.arraycopy("\0\0\0\30ftypheic\0\0\0\0".getBytes(StandardCharsets.ISO_8859_1), 0, heic, 0, 16);
        byte[] cut = Arrays.copyOf(good, 300);
        for (byte[] broken : new byte[][]{new byte[0], new byte[500], "<html>hello, this is no picture</html>".getBytes(), heic, cut}) {
            assertRefused(HttpStatus.UNPROCESSABLE_ENTITY, help, broken);
        }
        assertRefused(HttpStatus.UNPROCESSABLE_ENTITY, "longer than 60 seconds", film("mp4", "64x64", 63, "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p"));
        assertTrue(assertThrows(Error.class, () -> samples.before("one", in(good))).getMessage().contains("must be a photo"));
        assertEquals(before, mongo.findAll(MediaAsset.class));

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(Error.class, () -> samples.result("gone", in(good), false)).getHttpStatus());
        String longId = "a".repeat(41);
        mongo.save(new Effect().setId(longId));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> samples.result(longId, in(good), false)).getHttpStatus());
        try (var left = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertTrue(left.noneMatch(path -> path.getFileName().toString().startsWith("pixel-look-") && path.resolve("in").toFile().exists()), "nothing stays behind");
        }
    }

    /** A new still picture beside the old clip would look like a finished sample, and could be published. */
    @Test
    void aStorageThatFailsHalfWayLeavesTheOldSample () throws Exception {
        byte[] good = film("mp4", "180x320", 1, "-c:v", "libx264", "-pix_fmt", "yuv420p");
        samples.result("one", in(good), false);
        samples.before("one", in(Fixture.file("small.webp")));
        List<MediaAsset> before = mongo.findAll(MediaAsset.class);
        Path other = folder.resolve("other.png");
        ImageIO.write(new BufferedImage(600, 800, BufferedImage.TYPE_INT_RGB), "png", other.toFile());
        for (int works = 0; works < 3; works++) {
            int left = works;
            ContentConfig config = new ContentConfig(ContentConfig.TEST, new FolderContentStore(folder.resolve("store")) {
                private int puts;

                @Override
                public void put (String key, byte[] body, String type, boolean forever) {
                    if (puts++ >= left) {
                        throw new IllegalStateException("the storage is away");
                    }
                    super.put(key, body, type, forever);
                }
            });
            SampleMaker broken = new SampleMaker(config, ffmpeg, new ImageReader(ffmpeg), new MediaService(config, mongo, new AdminLog(mongo), mock(PrivateFiles.class)), mongo);
            byte[] photo = Files.readAllBytes(other);
            assertThrows(IllegalStateException.class, () -> broken.result("one", in(photo), false, photo));
            assertEquals(before, mongo.findAll(MediaAsset.class), "after " + left + " files");
        }
        // The photo from before is wrong, so the result does not become the sample either
        assertThrows(Error.class, () -> samples.result("one", Files.newInputStream(other), false, good));
        assertEquals(before, mongo.findAll(MediaAsset.class));
        Sample both = samples.result("one", Files.newInputStream(other), false, Files.readAllBytes(other));
        assertEquals(Set.of("fx/one/before", "fx/one/poster", "fx/one/large", "fx/one/loop", "fx/one/full"), both.media().keySet());
    }

    @Test
    void oneAtATimeAndNoneWithoutFfmpeg () throws Exception {
        CountDownLatch inside = new CountDownLatch(1), goOn = new CountDownLatch(1);
        SampleMaker slow = maker(new Ffmpeg() {
            @Override
            public boolean convert (Path in, String format, List<String> output) {
                inside.countDown();
                try {
                    assertTrue(goOn.await(30, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.convert(in, format, output);
            }
        });
        byte[] picture = Files.readAllBytes(Files.write(folder.resolve("a.webp"), Fixture.file("small.webp")));
        CompletableFuture<Sample> first = CompletableFuture.supplyAsync(() -> {
            try {
                return slow.result("one", in(picture), false);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(inside.await(30, TimeUnit.SECONDS));
        Refusal second = assertThrows(Refusal.class, () -> slow.result("one", in(picture), false));
        assertEquals("503 SERVICE_UNAVAILABLE later", second.getStatus() + " " + second.getData().get("code"));
        goOn.countDown();
        assertEquals("image", first.get(30, TimeUnit.SECONDS).kind());
        slow.result("one", in(picture), false);

        SampleMaker without = maker(new Ffmpeg() {
            @Override
            public boolean isThere () {
                return false;
            }
        });
        assertEquals("later", assertThrows(Refusal.class, () -> without.picture("pic/x", in(picture))).getData().get("code"));
    }
}
