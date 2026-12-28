package com.av.pixel.jobs;

import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Puts the user's choices and words into a prompt. */
public final class Prompt {

    private static final Pattern PLACE = Pattern.compile("\\{\\{([^{}]*)}}");
    /** Line ends, control characters, and invisible ones that hide words or turn their direction. The one that joins emoji stays. */
    private static final Pattern BREAKS = Pattern.compile("[\\p{Cc}\\u2028\\u2029]+");
    private static final Pattern INVISIBLE = Pattern.compile("[\\u00ad\\u200b\\u200e\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]");

    /** Between two letters that Hindi and its relatives write as one. The app counts them as one, Java 21 does not. */
    private static final Pattern JOINED = Pattern.compile("[\\u094d\\u09cd\\u0acd\\u0b4d\\u0c4d\\u0d4d]\\u200d?(?=\\p{Lo})");
    /** One visible character can hide hundreds of marks. */
    private static final int MARKS = 20;

    private Prompt () {
    }

    /** One pass, so words that look like a place are never filled in again. */
    static String fill (String prompt, Map<String, String> values) {
        return prompt == null ? null
                : PLACE.matcher(prompt).replaceAll(match -> Matcher.quoteReplacement(values.getOrDefault(match.group(1), "")));
    }

    static String clean (String words) {
        String text = BREAKS.matcher(Normalizer.normalize(words, Normalizer.Form.NFC)).replaceAll(" ");
        text = INVISIBLE.matcher(text).replaceAll("");
        return text.replaceAll("[{}]", "").replaceAll("\\s+", " ").strip();
    }

    /** @param max visible characters */
    public static boolean fits (String words, int max) {
        return words.length() <= (long) max * MARKS && length(words) <= max;
    }

    /** Characters as a person counts them and as the text field of the app does: a family emoji is one. */
    static int length (String words) {
        BreakIterator characters = BreakIterator.getCharacterInstance();
        characters.setText(words);
        int length = 0;
        while (characters.next() != BreakIterator.DONE) {
            length++;
        }
        return length - (int) JOINED.matcher(words).results().count();
    }
}
