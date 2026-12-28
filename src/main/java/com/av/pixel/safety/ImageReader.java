package com.av.pixel.safety;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Opens pictures from outside. A small file can unpack to gigabytes, so it looks at the size first, unpacks large ones
 * only partly and never more than two photos and two results at a time. What comes out is a new upright JPEG without place, date or camera.
 */
@Component
@AllArgsConstructor
public class ImageReader {

    public static final int MAX_PIXELS = 50_000_000;
    public static final int MAX_EDGE = 12_000;
    /** The longest side of the clean copy. */
    public static final int LONGEST = 2048;
    /** The longest side of the one for lists. */
    public static final int SMALL = 480;
    /** Amazon and the AI models take less than 5 MB. */
    public static final int MAX_BYTES = 4_600_000;

    /** Up to here, of 255, a point counts as transparent. */
    private static final int CLEAR = 25;
    /** This share of a picture without a background is transparent at least. */
    private static final double LEAST_CLEAR = 0.05;

    private static final int AT_ONCE = 2;
    private static final int PATIENCE_SECONDS = 20;
    private static final float[] QUALITIES = {0.92f, 0.85f, 0.75f, 0.6f, 0.4f};

    private final Semaphore photos = new Semaphore(AT_ONCE, true);
    /** We paid for these, so they never wait behind photos. */
    private final Semaphore results = new Semaphore(AT_ONCE, true);

    private final Ffmpeg ffmpeg;

    /** @param type and the full size belong to the file that came in, width and height to the clean copy */
    public record Picture (byte[] jpeg, byte[] small, int width, int height, String type, int fullWidth, int fullHeight) {
    }

    /** It is broken, too large or something else. Trying again does not help. */
    public static class Unreadable extends Exception {
        Unreadable () {
            super("unreadable");
        }
    }

    /** A photo of a user. Throws {@link Busy} or another error when the reason is not the file. */
    public Picture read (byte[] file) throws Unreadable {
        return read(file, SMALL, photos, false);
    }

    /** What an AI model made. */
    Picture readResult (byte[] file, int small) throws Unreadable {
        return read(file, small, results, false);
    }

    /** The same for a picture that was asked for without a background. One that has a background is of no use to anybody. */
    Picture readTransparent (byte[] file, int small) throws Unreadable {
        return read(file, small, results, true);
    }

    private Picture read (byte[] file, int small, Semaphore room, boolean transparent) throws Unreadable {
        ImageHeader header = file == null ? null : ImageHeader.of(file);
        if (header == null || header.isTooLarge()) {
            throw new Unreadable();
        }
        enter(room);
        try {
            if (transparent && !isTransparent(file, header)) {
                throw new Unreadable();
            }
            BufferedImage clean = clean(unpack(file, header), header.direction());
            return new Picture(jpeg(clean), jpeg(shrink(clean, small)), clean.getWidth(), clean.getHeight(), header.type(),
                    header.isSideways() ? header.height() : header.width(), header.isSideways() ? header.width() : header.height());
        } catch (IOException e) {
            throw new Unreadable();
        } finally {
            room.release();
        }
    }

    private static void enter (Semaphore room) {
        try {
            if (!room.tryAcquire(PATIENCE_SECONDS, TimeUnit.SECONDS)) {
                throw new Busy();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy();
        }
    }

    private BufferedImage unpack (byte[] file, ImageHeader header) throws IOException {
        if (!header.type().equals(ImageHeader.WEBP)) {
            try {
                return unpackHere(file, header);
            } catch (IOException | RuntimeException e) {
                // Java cannot read some real photos, for example JPEG files made for printing.
                return unpackWithFfmpeg(file, header);
            }
        }
        return unpackWithFfmpeg(file, header);
    }

    private boolean isTransparent (byte[] file, ImageHeader header) throws IOException {
        BufferedImage image = null;
        if (!header.type().equals(ImageHeader.WEBP)) {
            try {
                // Some of its points are enough, and more would need much memory
                int step = Math.max(1, Math.max(header.width(), header.height()) / SMALL);
                image = part(file, header, step, new Rectangle(header.width(), header.height()));
            } catch (IOException | RuntimeException e) {
                // As below: ffmpeg may read it
            }
        }
        if (image == null || !image.getColorModel().hasAlpha()) {
            image = unpackWithFfmpeg(file, header);
        }
        long clear = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                clear += image.getRGB(x, y) >>> 24 <= CLEAR ? 1 : 0;
            }
        }
        return clear >= LEAST_CLEAR * image.getWidth() * image.getHeight();
    }

    private static BufferedImage unpackHere (byte[] file, ImageHeader header) throws IOException {
        int longest = Math.max(header.width(), header.height());
        int step = Math.max(1, longest / LONGEST);
        if (step == 1 && longest > LONGEST) {
            return inHalves(file, header, (double) LONGEST / longest);
        }
        BufferedImage image = part(file, header, step, new Rectangle(header.width(), header.height()));
        // Also turns the colours of new iPhones into ordinary ones. Fails here when their description is broken.
        return paint(image, Math.min(1, (double) LONGEST / Math.max(image.getWidth(), image.getHeight())), 1);
    }

    private static BufferedImage part (byte[] file, ImageHeader header, int step, Rectangle part) throws IOException {
        // A new one each time, because it holds on to the last picture it made
        var reader = ImageIO.getImageReadersByMIMEType(header.type()).next();
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            reader.setInput(in, true, true);
            if (reader.getWidth(0) != header.width() || reader.getHeight(0) != header.height()) {
                throw new IOException("two sizes");
            }
            ImageReadParam param = reader.getDefaultReadParam();
            param.setSourceRegion(part);
            param.setSourceSubsampling(step, step, 0, 0);
            return reader.read(0, param);
        } finally {
            reader.dispose();
        }
    }

    /** Between 2048 and 4096 nothing can be left out, and whole it needs up to 50 MB. So only one half is there at a time. */
    private static BufferedImage inHalves (byte[] file, ImageHeader header, double scale) throws IOException {
        int width = Math.max(1, (int) Math.round(header.width() * scale));
        int height = Math.max(1, (int) Math.round(header.height() * scale));
        double down = (double) height / header.height();
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int half = 0; half < 2; half++) {
            int from = height * half / 2;
            int to = height * (half + 1) / 2;
            // A few rows more, because the ones at the cut are mixed from both halves
            int top = Math.max(0, (int) (from / down) - 4);
            int bottom = Math.min(header.height(), (int) (to / down) + 4);
            Graphics2D graphics = out.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.clipRect(0, from, width, to - from);
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, width, height);
                graphics.drawImage(part(file, header, 1, new Rectangle(0, top, header.width(), bottom - top)),
                        new AffineTransform((double) width / header.width(), 0, 0, down, 0, top * down), null);
            } finally {
                graphics.dispose();
            }
        }
        return out;
    }

    private BufferedImage unpackWithFfmpeg (byte[] file, ImageHeader header) throws IOException {
        try (Ffmpeg.Folder folder = ffmpeg.folder()) {
            var in = folder.file("in");
            var out = folder.file("out.png");
            try {
                Files.write(in, file);
            } catch (IOException e) {
                // Our disk, not the picture
                throw new UncheckedIOException(e);
            }
            String size = "scale='min(" + LONGEST + ",iw)':'min(" + LONGEST + ",ih)':force_original_aspect_ratio=decrease";
            if (!ffmpeg.convert(in, header.type().substring(6) + "_pipe",
                    List.of("-frames:v", "1", "-vf", size, "-pix_fmt", "rgba", "-threads", "1", "-f", "image2", out.toString()))) {
                throw new IOException("ffmpeg");
            }
            BufferedImage image = ImageIO.read(out.toFile());
            if (image == null) {
                throw new IOException("ffmpeg");
            }
            return image;
        }
    }

    private static BufferedImage clean (BufferedImage image, int direction) {
        return paint(image, Math.min(1, (double) LONGEST / Math.max(image.getWidth(), image.getHeight())), direction);
    }

    /** Halves it first, because one large step loses fine lines. */
    private static BufferedImage shrink (BufferedImage image, int longest) {
        BufferedImage now = image;
        while (Math.max(now.getWidth(), now.getHeight()) >= 2 * longest) {
            now = paint(now, 0.5, 1);
        }
        return paint(now, Math.min(1, (double) longest / Math.max(now.getWidth(), now.getHeight())), 1);
    }

    /** On white, so that hidden parts of a transparent picture do not turn black. */
    private static BufferedImage paint (BufferedImage image, double scale, int direction) {
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        boolean sideways = direction >= 5;
        BufferedImage out = new BufferedImage(sideways ? height : width, sideways ? width : height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = out.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, out.getWidth(), out.getHeight());
            graphics.transform(turn(direction, width, height));
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return out;
    }

    /** The eight ways a camera can be held, as numbered in its details. */
    private static AffineTransform turn (int direction, int w, int h) {
        return switch (direction) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> new AffineTransform();
        };
    }

    private static byte[] jpeg (BufferedImage image) throws IOException {
        for (float quality : QUALITIES) {
            byte[] jpeg = jpeg(image, quality);
            if (jpeg.length < MAX_BYTES) {
                return jpeg;
            }
        }
        throw new IOException("too large");
    }

    private static byte[] jpeg (BufferedImage image, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
