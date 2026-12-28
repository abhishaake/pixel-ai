package com.av.pixel.jobs;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PromptTest {

    @Test
    void fillsInOnePass () {
        // Words that look like a place, or like a group of a pattern, stay words
        assertEquals("A {{b}} and $1 \\x, 2", Prompt.fill("A {{a}} and {{c}}, {{b}}", Map.of("a", "{{b}}", "b", "2", "c", "$1 \\x")));
        assertEquals("No text ", Prompt.fill("No text {{missing}}", Map.of()));
        assertNull(Prompt.fill(null, Map.of()));
    }

    @Test
    void cleansWords () {
        assertEquals("Happy birthday Mum", Prompt.clean("  Happy\r\nbirthday\u2028\tMum\u0000 "));
        assertEquals("name", Prompt.clean("{{name}}"));
        assertEquals("name", Prompt.clean("{{{}}{name}{{}}}"));
        assertEquals("bad", Prompt.clean("b\u200ba\u202ed\ufeff"));
        assertEquals("", Prompt.clean(" \n "));
        String family = "\ud83d\udc68\u200d\ud83d\udc69\u200d\ud83d\udc67";
        assertEquals(family, Prompt.clean(family), "the joiner inside an emoji is needed");
    }

    @Test
    void countsLikeTheTextFieldOfTheApp () {
        assertEquals(5, Prompt.length("hello"));
        assertEquals(1, Prompt.length("\ud83d\udc68\u200d\ud83d\udc69\u200d\ud83d\udc67"));
        assertEquals(1, Prompt.length("e\u0301"));
        assertEquals(2, Prompt.length("\ud83c\uddee\ud83c\uddf3\ud83c\uddee\ud83c\uddf3"));
        assertEquals(0, Prompt.length(""));
        // The same numbers as the text field of the app
        assertEquals(1, Prompt.length("क्ष"));
        assertEquals(3, Prompt.length("विद्यार्थी"));
        assertEquals(1, Prompt.length("শ্রী"));
        assertEquals(24, Prompt.length("नमस्ते दोस्तों, मेरे क्रेडिट वापस नहीं आए"));
        assertEquals(6, Prompt.length("ਪੰਜਾਬੀ ਪ੍ਰ"));
    }
}
