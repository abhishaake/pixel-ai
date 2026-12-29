package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

/** One question the app asks before it makes the item. Allowed fields for each type are in {@code ContentRules}. */
@Data
@Accessors(chain = true)
public class FormPiece {

    /** photo, clip, choice, styles, words, switch, shape or quality */
    private String type;

    /** We never change what a version means. A new meaning gets the next number. */
    private int v = 1;

    private String key;
    private String label;
    private String hint;

    /** For a photo: person, pet or any. For a clip: person */
    private String subject;

    /** For a photo or clip of a person: face, waist or full */
    private String frame;

    /** For words: characters. For a clip: seconds */
    private Integer max;
    /** For words: true when they may be empty. For a switch: false when it must be on. */
    private Boolean optional;

    private List<Option> options;

    @Data
    @Accessors(chain = true)
    public static class Option {
        private String id;
        private String label;
        private Integer credits;
        /** Length of the video with this option */
        private Integer seconds;
        /** Name of an uploaded picture, for style cards */
        private String picture;
    }
}
