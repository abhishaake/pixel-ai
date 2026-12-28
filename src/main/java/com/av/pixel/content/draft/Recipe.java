package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** How an effect is made. Private: it holds the prompts and suppliers. */
@Data
@Accessors(chain = true)
public class Recipe {

    private List<Step> steps = new ArrayList<>();

    /** Used when a model of the normal steps is switched off or fails. */
    private List<Step> backup = new ArrayList<>();

    /** Used for the one free picture. */
    private List<Step> free = new ArrayList<>();

    /** Choices that use another tier of a step, such as the small video. */
    private List<Variant> variants = new ArrayList<>();

    /** Words put into a prompt at {{key}} for each option: key, option, text. */
    private Map<String, Map<String, String>> texts = new HashMap<>();

    /** A private file of ours, such as ref/music/happy. It is laid under a copied dance, which comes back without sound. */
    private String music;

    private int timeLimitSeconds;

    @Data
    @Accessors(chain = true)
    public static class Step {
        private String model;
        private String tier;
        private String prompt;
        /** Keys of photos in the form, or step1, step2 for an earlier result. */
        private List<String> images = new ArrayList<>();
        /** Last frame of a video, same names as images. */
        private String endImage;
        /** The clip whose movement is copied: the name of a private one of ours, such as ref/dance/happy, or the key of a clip in the form. */
        private String clip;
        private Map<String, Object> settings = new HashMap<>();
    }

    @Data
    @Accessors(chain = true)
    public static class Variant {
        private String key;
        private String option;
        /** Counted from 1 */
        private int step;
        private String tier;
    }
}
