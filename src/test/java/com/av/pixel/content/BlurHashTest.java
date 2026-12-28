package com.av.pixel.content;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class BlurHashTest {

    private static String hash (String name) throws IOException {
        return BlurHash.of(ImageIO.read(new ByteArrayInputStream(Fixture.file("blur/" + name + ".png"))));
    }

    /** The pictures and values are from docs/ios-revamp/content/media/media.json. All 144 of that list were compared once. */
    @Test
    void theSameAsForTheFirstSamples () throws IOException {
        assertEquals("cGLWhN%2^JE2js%L^cWBIq_NbIIAsma#WV", hash("instant-film"));
        assertEquals("cILX6;Na_N%LjrNH_MxtMxRjogsloJRjNG", hash("outfit-try-on"));
    }

    @Test
    void anySizeWorks () {
        BufferedImage one = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        assertEquals(34, BlurHash.of(one).length());
        BufferedImage wide = new BufferedImage(1500, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = wide.createGraphics();
        graphics.setColor(Color.ORANGE);
        graphics.fillRect(0, 0, 700, 40);
        graphics.dispose();
        assertEquals(34, BlurHash.of(wide).length());
        assertNotEquals(BlurHash.of(one), BlurHash.of(wide));
    }
}
