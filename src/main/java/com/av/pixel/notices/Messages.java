package com.av.pixel.notices;

import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.experimental.Accessors;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/** What messages about items say. The texts can be changed, and only the name of the effect and the credits are filled in. */
@Component
@AllArgsConstructor
public class Messages {

    static final String ID = "messages";
    static final String EFFECT = "{effect}";
    static final String CREDITS = "{credits}";
    private static final int LONGEST_EFFECT = 40;

    /** Used for every text that is not in the record */
    static final Map<String, String> TEXTS = new LinkedHashMap<>();

    static {
        TEXTS.put("readyTitle", "{effect} is ready");
        TEXTS.put("readyVideo", "Tap to watch it.");
        TEXTS.put("readyPicture", "Tap to see it.");
        TEXTS.put("failedTitle", "That one didn’t work");
        TEXTS.put("failedBody", "Your {credits} credits are back.");
        TEXTS.put("failedFree", "No credits were used.");
    }

    private final MongoTemplate mongoTemplate;

    @Data
    @Accessors(chain = true)
    @Document(collection = "messages")
    public static class Saved {

        @Id
        private String id = ID;
        private Map<String, String> texts = new LinkedHashMap<>();
        private Date updated;
    }

    public record Alert (String title, String body) {
    }

    /** All texts as they are sent now. */
    Map<String, String> texts () {
        Map<String, String> texts = new LinkedHashMap<>(TEXTS);
        Saved saved = mongoTemplate.findById(ID, Saved.class);
        if (saved != null && saved.getTexts() != null) {
            texts.replaceAll((name, usual) -> StringUtils.defaultIfBlank(saved.getTexts().get(name), usual));
        }
        return texts;
    }

    /** When somebody changed them last, or null. */
    Date updated () {
        Saved saved = mongoTemplate.findById(ID, Saved.class);
        return saved == null ? null : saved.getUpdated();
    }

    /** How a finished item sounds with these texts. */
    Alert example () {
        return about(new Job().setTitle("Birthday Wish").setKind("video").setOutcome(Outcome.DONE).setCredits(260));
    }

    /** About an item that has ended. */
    Alert about (Job job) {
        Map<String, String> texts = texts();
        boolean isDone = job.getOutcome() == Outcome.DONE;
        String body = isDone ? "video".equals(job.getKind()) ? "readyVideo" : "readyPicture" : job.isFree() ? "failedFree" : "failedBody";
        return new Alert(fill(texts.get(isDone ? "readyTitle" : "failedTitle"), job), fill(texts.get(body), job));
    }

    private static String fill (String text, Job job) {
        // The name last, so nothing in it is taken for a place to fill
        return text.replace(CREDITS, String.valueOf(job.getCredits())).replace(EFFECT, StringUtils.abbreviate(StringUtils.defaultString(job.getTitle()), "…", LONGEST_EFFECT));
    }
}
