package com.av.pixel.safety;

import com.av.pixel.safety.ImageReader.Picture;
import com.av.pixel.safety.ImageReader.Unreadable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ImageReaderTest {

    @TempDir
    private Path folder;
    private final Ffmpeg ffmpeg = new Ffmpeg();
    private final ImageReader images = new ImageReader(ffmpeg);

    /** A PNG that says how large it is but holds nothing. Unpacking it would need up to 40 GB. */
    private static byte[] pngHeader (int width, int height) {
        ByteBuffer png = ByteBuffer.allocate(8 + 25 + 12 + 12);
        png.putLong(0x89504e470d0a1a0aL).putInt(13);
        int from = png.position();
        png.putInt(0x49484452).putInt(width).putInt(height).put(new byte[]{8, 6, 0, 0, 0});
        CRC32 sum = new CRC32();
        sum.update(png.array(), from, 17);
        png.putInt((int) sum.getValue());
        return png.array();
    }

    @Test
    void refusesHugePicturesBeforeUnpackingThem () {
        for (int[] size : new int[][]{{100_000, 100_000}, {12_001, 10}, {10, 12_001}, {8_000, 7_000}, {Integer.MAX_VALUE, Integer.MAX_VALUE}, {-1, 5}, {0, 5}}) {
            byte[] bomb = pngHeader(size[0], size[1]);
            ImageHeader header = ImageHeader.of(bomb);
            assertTrue(header == null ? size[0] <= 0 : header.isTooLarge(), size[0] + "x" + size[1]);
            long before = memory();
            assertThrows(Unreadable.class, () -> images.read(bomb));
            assertTrue(memory() - before < 50_000_000);
        }
        assertFalse(ImageHeader.of(pngHeader(12_000, 4_166)).isTooLarge());
    }

    private static long memory () {
        return ((com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }

    @Test
    void refusesWhatIsNotAPicture () throws Exception {
        byte[] jpeg = Clips.picture("jpeg", 600, 600, Color.BLUE);
        for (byte[] wrong : List.of(new byte[0], new byte[40], "<html>".repeat(20).getBytes(), Clips.picture("gif", 600, 600, Color.BLUE), Clips.picture("bmp", 600, 600, Color.BLUE),
                pngHeader(600, 600), java.util.Arrays.copyOf(jpeg, 40), "RIFF0000WEBPVP8 and then nothing of use".getBytes())) {
            assertThrows(Unreadable.class, () -> images.read(wrong));
        }
        assertThrows(Unreadable.class, () -> images.read(null));
    }

    @Test
    void refusesAJpegWithTooManyScans () throws Exception {
        byte[] slow = withScans(Clips.picture("jpeg", 600, 600, Color.BLUE), 15);
        assertNull(ImageHeader.of(slow));
        assertThrows(Unreadable.class, () -> images.read(slow));
        assertEquals("600x600", images.read(withScans(Clips.picture("jpeg", 600, 600, Color.BLUE), 14)).width() + "x600");
    }

    /** The time it takes is the scans times the pixels. An ordinary photo of 50 megapixels has ten scans. */
    @Test
    void refusesTooMuchWorkInOneJpeg () throws Exception {
        byte[] large = Clips.write("jpeg", new BufferedImage(8000, 6000, BufferedImage.TYPE_BYTE_GRAY));
        assertNotNull(ImageHeader.of(withScans(large, 9)));
        assertNull(ImageHeader.of(withScans(large, 10)));
    }

    /** Phones put a small video or a second picture behind the end. In there the same two bytes stand by chance. */
    @Test
    void whatStandsBehindTheEndIsNoScan () throws Exception {
        byte[] jpeg = Clips.picture("jpeg", 600, 600, Color.BLUE);
        byte[] more = java.util.Arrays.copyOf(jpeg, jpeg.length + 4000);
        for (int i = jpeg.length; i < more.length; i += 2) {
            more[i] = (byte) 0xff;
            more[i + 1] = (byte) 0xda;
        }
        assertEquals(600, images.read(more).width());
    }

    /** An end inside a comment is none for the program that unpacks it, so it must not be one for us. */
    @Test
    void anEndInsideAPartDoesNotHideScans () throws Exception {
        byte[] slow = withScans(Clips.picture("jpeg", 600, 600, Color.BLUE), 20);
        int at = scan(slow);
        ByteBuffer hidden = ByteBuffer.allocate(slow.length + 6);
        hidden.put(slow, 0, at).put(new byte[]{(byte) 0xff, (byte) 0xfe, 0, 4, (byte) 0xff, (byte) 0xd9}).put(slow, at, slow.length - at);
        assertNull(ImageHeader.of(hidden.array()));
    }

    /** Java stops at a part it does not know, and ffmpeg reads on inside of it. So hidden scans kept a place busy for half a minute. */
    @Test
    void scansInsideAnotherPartCount () throws Exception {
        byte[] jpeg = Clips.picture("jpeg", 600, 600, Color.BLUE);
        int from = scan(jpeg);
        byte[] scans = new byte[20 * (2 + ByteBuffer.wrap(jpeg).getShort(from + 2))];
        for (int i = 0; i < scans.length; i++) {
            scans[i] = jpeg[from + i % (scans.length / 20)];
        }
        byte[] end = {(byte) 0xff, (byte) 0xd9};
        for (int at : new int[]{2, from, jpeg.length - 2}) {
            for (int marker : new int[]{0xf0, 0xdc, 0xde, 0xc8, 0x02}) {
                assertNull(ImageHeader.of(with(jpeg, at, part(marker, scans))), Integer.toHexString(marker) + " at " + at);
            }
        }
        // Too long to be skipped, an end that is none, and a comment that is none
        assertNull(ImageHeader.of(with(jpeg, from, new byte[]{(byte) 0xff, (byte) 0xfe, (byte) 0xff, (byte) 0xff}, scans)));
        assertNull(ImageHeader.of(with(jpeg, from, part(0xdb, end), scans)));
        assertNull(ImageHeader.of(with(jpeg, from, part(0xdc, new byte[]{(byte) 0xff, (byte) 0xfe, 0, (byte) 200}), scans)));
        assertNotNull(ImageHeader.of(with(jpeg, from, part(0xe5, scans), part(0xfe, scans))), "nobody reads details and comments");
    }

    private static byte[] part (int marker, byte[] inside) {
        return ByteBuffer.allocate(4 + inside.length).put((byte) 0xff).put((byte) marker).putShort((short) (2 + inside.length)).put(inside).array();
    }

    private static byte[] with (byte[] jpeg, int at, byte[]... more) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, at);
        for (byte[] part : more) {
            out.writeBytes(part);
        }
        out.write(jpeg, at, jpeg.length - at);
        return out.toByteArray();
    }

    private static int scan (byte[] jpeg) {
        int at = 2;
        while (jpeg[at + 1] != (byte) 0xda) {
            at += 2 + ByteBuffer.wrap(jpeg).getShort(at + 2);
        }
        return at;
    }

    /** With this many empty scans before the end. */
    private static byte[] withScans (byte[] jpeg, int more) {
        int from = scan(jpeg);
        int length = 2 + ByteBuffer.wrap(jpeg).getShort(from + 2);
        ByteBuffer out = ByteBuffer.allocate(jpeg.length + more * length);
        out.put(jpeg, 0, jpeg.length - 2);
        for (int i = 0; i < more; i++) {
            out.put(jpeg, from, length);
        }
        return out.put(jpeg, jpeg.length - 2, 2).array();
    }

    /** Between 2048 and 4096 it is unpacked in two halves. Nobody may see where they meet. */
    @Test
    void theTwoHalvesFitTogether () throws Exception {
        for (int[] size : new int[][]{{3001, 2003}, {1501, 4095}}) {
            BufferedImage image = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < size[1]; y++) {
                for (int x = 0; x < size[0]; x++) {
                    image.setRGB(x, y, new Color(x * 255 / size[0], y * 255 / size[1], 128).getRGB());
                }
            }
            for (String type : List.of("png", "jpeg")) {
                BufferedImage clean = Clips.open(images.read(Clips.write(type, image)).jpeg());
                assertEquals(2048, Math.max(clean.getWidth(), clean.getHeight()));
                for (int y = 0; y < clean.getHeight(); y++) {
                    Color color = new Color(clean.getRGB(clean.getWidth() / 3, y));
                    assertEquals(255.0 / 3, color.getRed(), 6, "row " + y);
                    assertEquals(y * 255.0 / clean.getHeight(), color.getGreen(), 6, "row " + y);
                }
            }
        }
        assertEquals("2048x1", images.read(Clips.picture("png", 4095, 1, Color.BLUE)).width() + "x1", "one row has no halves");
    }

    public static class ReadsOne {
        public static void main (String[] file) throws Exception {
            Picture picture = new ImageReader(new Ffmpeg("no-ffmpeg", "no-ffprobe", Duration.ofSeconds(1), Duration.ofSeconds(1)))
                    .read(Files.readAllBytes(Path.of(file[0])));
            System.exit(picture.width() == 2048 ? 42 : 1);
        }
    }

    /** Whole it is 50 MB, and there are only 56 for everything that stays. */
    @Test
    void aSquareOf4095FitsIntoASmallServer () throws Exception {
        Path file = Files.write(folder.resolve("large.jpg"), Clips.picture("jpeg", 4095, 4095, Color.BLUE));
        Process java = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx64m", "-Xmn8m", "-XX:+UseSerialGC",
                "-Djava.awt.headless=true", "-cp", System.getProperty("java.class.path"), ReadsOne.class.getName(), file.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(java.waitFor(60, TimeUnit.SECONDS));
        assertEquals(42, java.exitValue());
    }

    /** Photos of users must not keep a finished picture waiting. */
    @Test
    void resultsHavePlacesOfTheirOwn () throws Exception {
        CountDownLatch photosInside = new CountDownLatch(2);
        CountDownLatch goOn = new CountDownLatch(1);
        ImageReader reader = new ImageReader(new Ffmpeg() {
            @Override
            public boolean convert (Path in, String format, List<String> output) {
                photosInside.countDown();
                try {
                    goOn.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }
        });
        byte[] webp = new byte[40];
        ByteBuffer.wrap(webp).put("RIFF0000WEBPVP8L".getBytes()).position(21).put(new byte[]{(byte) 0xff, 0x40, 0x10, 0});
        List<Thread> threads = java.util.stream.IntStream.range(0, 4).mapToObj(i -> Thread.startVirtualThread(() -> assertThrows(Unreadable.class, () -> reader.read(webp)))).toList();
        assertTrue(photosInside.await(10, TimeUnit.SECONDS));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertEquals(600, reader.readResult(Clips.picture("png", 600, 600, Color.BLUE), 480).width()));
        goOn.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
    }

    @Test
    void ourOwnTroubleIsNotAnUnreadablePicture () throws Exception {
        assumeTrue(ffmpeg.isThere());
        byte[] webp = Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=red:s=640x500", "-frames:v", "1");
        ImageReader without = new ImageReader(new Ffmpeg("no-ffmpeg", "no-ffprobe", Duration.ofSeconds(1), Duration.ofSeconds(1)));
        assertThrows(Busy.class, () -> without.read(webp));
    }

    @Test
    void makesACleanCopyAndASmallOne () throws Exception {
        Picture picture = images.read(Clips.picture("png", 3000, 1500, Color.RED));
        assertEquals("2048x1024 image/png 3000x1500", picture.width() + "x" + picture.height() + " " + picture.type() + " " + picture.fullWidth() + "x" + picture.fullHeight());
        assertEquals(ImageHeader.JPEG, ImageHeader.of(picture.jpeg()).type());
        BufferedImage small = Clips.open(picture.small());
        assertEquals("480x240", small.getWidth() + "x" + small.getHeight());
        assertTrue(Clips.isRed(picture.jpeg()) && Clips.isRed(picture.small()));
        Picture same = images.read(Clips.picture("jpeg", 300, 200, Color.RED));
        assertEquals("300x200", same.width() + "x" + same.height(), "never larger than it was");
    }

    @Test
    void readsALargePhotoInParts () throws Exception {
        BufferedImage large = new BufferedImage(8000, 6000, BufferedImage.TYPE_BYTE_GRAY);
        byte[] jpeg = Clips.write("jpeg", large);
        long before = memory();
        Picture picture = images.read(jpeg);
        assertEquals("2048x1536", picture.width() + "x" + picture.height());
        assertTrue(memory() - before < 120_000_000, "whole it would need 144 MB for the first copy alone: " + (memory() - before));
    }

    @Test
    void theWorstPhotoStaysUnderTheLimit () throws Exception {
        BufferedImage noise = new BufferedImage(2048, 2048, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(1);
        for (int y = 0; y < 2048; y++) {
            for (int x = 0; x < 2048; x++) {
                noise.setRGB(x, y, random.nextInt());
            }
        }
        Picture picture = images.read(Clips.write("png", noise));
        assertTrue(picture.jpeg().length < 4_600_000, picture.jpeg().length + " bytes");
    }

    /** Red is where the top left corner of the scene is. */
    @Test
    void turnsPhotosUprightAndDropsTheDetails () throws Exception {
        String[] redAt = {"left top", "right top", "right bottom", "left bottom", "left top", "right top", "right bottom", "left bottom"};
        BufferedImage image = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 60; x++) {
                image.setRGB(x, y, 0xff0000);
            }
        }
        for (int direction = 1; direction <= 8; direction++) {
            for (boolean little : new boolean[]{true, false}) {
                byte[] file = withDirection(Clips.write("jpeg", image), direction, little);
                Picture picture = images.read(file);
                BufferedImage clean = Clips.open(picture.jpeg());
                boolean sideways = direction >= 5;
                assertEquals(sideways ? "200x400" : "400x200", clean.getWidth() + "x" + clean.getHeight(), "direction " + direction);
                assertEquals(sideways ? 200 : 400, picture.fullWidth());
                assertEquals(redAt[direction - 1], redCorner(clean), "direction " + direction);
                String bytes = new String(picture.jpeg(), StandardCharsets.ISO_8859_1);
                assertFalse(bytes.contains("Exif") || bytes.contains("SECRET-PLACE"));
            }
        }
    }

    private static String redCorner (BufferedImage image) {
        int right = image.getWidth() - 20;
        int bottom = image.getHeight() - 20;
        for (int[] at : new int[][]{{20, 20}, {right, 20}, {right, bottom}, {20, bottom}}) {
            if (new Color(image.getRGB(at[0], at[1])).getRed() > 150) {
                return (at[0] == 20 ? "left" : "right") + (at[1] == 20 ? " top" : " bottom");
            }
        }
        return "nowhere";
    }

    private static byte[] withDirection (byte[] jpeg, int direction, boolean little) {
        ByteBuffer details = ByteBuffer.allocate(6 + 8 + 2 + 12 + 4 + 12);
        details.put("Exif\0\0".getBytes()).put((little ? "II" : "MM").getBytes());
        details.order(little ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
        details.putShort((short) 42).putInt(8).putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) direction).putShort((short) 0)
                .putInt(0).put("SECRET-PLACE".getBytes());
        ByteBuffer out = ByteBuffer.allocate(jpeg.length + details.capacity() + 4);
        out.put(jpeg, 0, 2).putShort((short) 0xffe1).putShort((short) (details.capacity() + 2)).put(details.array()).put(jpeg, 2, jpeg.length - 2);
        return out.array();
    }

    @Test
    void transparentPartsBecomeWhite () throws Exception {
        Picture picture = images.read(Clips.write("png", new BufferedImage(500, 500, BufferedImage.TYPE_INT_ARGB)));
        assertEquals(Color.WHITE, new Color(Clips.open(picture.jpeg()).getRGB(250, 250)));
    }

    @Test
    void readsWebpThroughFfmpeg () throws Exception {
        assumeTrue(ffmpeg.isThere());
        byte[] webp = Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=red:s=2400x1200", "-frames:v", "1");
        Picture picture = images.read(webp);
        assertEquals("2048x1024 image/webp 2400x1200", picture.width() + "x" + picture.height() + " " + picture.type() + " " + picture.fullWidth() + "x" + picture.fullHeight());
        assertTrue(Clips.isRed(picture.jpeg()));

        byte[] lossless = Clips.make(folder, "webp", "-f", "lavfi", "-i", "color=red:s=640x500", "-frames:v", "1", "-lossless", "1");
        assertEquals("640x500", images.read(lossless).fullWidth() + "x" + images.read(lossless).fullHeight());
    }

    @Test
    void readsAJpegMadeForPrinting () throws Exception {
        assumeTrue(ffmpeg.isThere());
        WritableRaster four = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, 600, 500, 4, null);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(four, null, null), null);
        }
        assertEquals("600x500", images.read(bytes.toByteArray()).width() + "x" + images.read(bytes.toByteArray()).height());
    }

    @Test
    void unpacksOnlyTwoAtATime () throws Exception {
        AtomicInteger now = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch twoInside = new CountDownLatch(2);
        CountDownLatch goOn = new CountDownLatch(1);
        Ffmpeg slow = new Ffmpeg() {
            @Override
            public boolean convert (Path in, String format, List<String> output) {
                most.accumulateAndGet(now.incrementAndGet(), Math::max);
                twoInside.countDown();
                try {
                    goOn.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                now.decrementAndGet();
                return false;
            }
        };
        ImageReader reader = new ImageReader(slow);
        byte[] webp = new byte[40];
        ByteBuffer.wrap(webp).put("RIFF0000WEBPVP8L".getBytes()).position(21).put(new byte[]{(byte) 0xff, 0x40, 0x10, 0});
        List<Thread> threads = java.util.stream.IntStream.range(0, 5).mapToObj(i -> Thread.startVirtualThread(() -> assertThrows(Unreadable.class, () -> reader.read(webp)))).toList();
        assertTrue(twoInside.await(10, TimeUnit.SECONDS));
        Thread.sleep(200);
        assertEquals(2, most.get());
        goOn.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(2, most.get());
    }
}
