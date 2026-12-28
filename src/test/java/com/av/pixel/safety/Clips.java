package com.av.pixel.safety;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Small pictures and videos made on the spot. Red stands for something that must be refused. */
public final class Clips {

    private Clips () {
    }

    public static byte[] make (Path folder, String type, String... options) throws Exception {
        Path out = Files.createTempFile(folder, "clip", "." + type);
        List<String> command = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-loglevel", "error", "-y"));
        command.addAll(List.of(options));
        command.add(out.toString());
        Process process = new ProcessBuilder(command).inheritIO().start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        return Files.readAllBytes(out);
    }

    /** Blue, and red while the condition is true. */
    public static byte[] video (Path folder, double seconds, String redWhile, String... options) throws Exception {
        List<String> all = new ArrayList<>(List.of("-f", "lavfi", "-i", "color=blue:s=180x320:r=30:d=" + seconds, "-vf",
                "drawbox=color=red:t=fill:enable='" + redWhile + "'", "-pix_fmt", "yuv420p", "-movflags", "+faststart"));
        all.addAll(List.of(options));
        return make(folder, "mp4", all.toArray(String[]::new));
    }

    public static byte[] picture (String type, int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return write(type, image);
    }

    public static byte[] write (String type, BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, type, out));
        return out.toByteArray();
    }

    public static BufferedImage open (byte[] picture) {
        try {
            return ImageIO.read(new ByteArrayInputStream(picture));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean isRed (byte[] picture) {
        BufferedImage image = open(picture);
        Color middle = new Color(image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
        return middle.getRed() > 150 && middle.getBlue() < 100;
    }
}
