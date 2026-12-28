package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An AI model we can call. The record says all that the server and the app need to know, so a new model of a known
 * provider needs no new code and no app release: the app draws the page for "your own idea" from it.
 */
@Data
@Accessors(chain = true)
@Document(collection = "ai_models")
public class AiModel {

    @Id
    private String id;

    /** False while it is being written. Then nothing can use it, and it does not stop a Publish. */
    private boolean ready;
    private String name;
    private String line;

    /** A short word on its card, such as New */
    private String badge;

    /** The company we send the work to, such as fal */
    private String provider;

    /** Address for work with a photo or clip. Empty: it cannot use one. */
    private String endpoint;

    /** Address for work from words only. Empty: it always needs a photo. */
    private String textEndpoint;

    /** video or image */
    private String kind;

    /** What this model calls the user's photo. A name that ends with s means that it wants a list. Empty: it takes none. */
    private String photoField;
    /** The most photos it takes at once. Empty: 1. */
    private Integer maxPhotos;
    /** What it calls the last frame, if it can take one. */
    private String endField;
    /** What it calls the clip whose movement it copies, if it can do that. */
    private String clipField;
    /** Where the answer holds the finished file, if not at the usual place for its kind. */
    private String resultField;

    /** The longest idea a user may write, in characters. */
    private int maxWords = 1000;
    private List<Shape> shapes = new ArrayList<>();
    /** False when the result always gets the shape of the user's photo. */
    private boolean shapeWithPhoto;

    /** Shown in the list for people who write their own idea. */
    private boolean shown;
    private int order;
    private List<Tier> tiers = new ArrayList<>();
    private Date updated;

    public Tier tier (String id) {
        return tiers.stream().filter(tier -> tier.getId() != null && tier.getId().equals(id)).findFirst().orElse(null);
    }

    @Data
    @Accessors(chain = true)
    public static class Shape {
        private String id;
        private String label;
        private Map<String, Object> settings = new HashMap<>();
    }

    public int mostPhotos () {
        return photoField == null ? 0 : maxPhotos == null ? 1 : maxPhotos;
    }

    @Data
    @Accessors(chain = true)
    public static class Tier {
        private String id;
        private String label;
        /** Safe cost of one result in millionths of a dollar */
        private long costMicros;
        /** Price when somebody writes their own idea. Empty means it is not offered there. */
        private Integer credits;
        /** Length of a video */
        private Integer seconds;
        private boolean sound;
        private Map<String, Object> settings = new HashMap<>();
    }
}
