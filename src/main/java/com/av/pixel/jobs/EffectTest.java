package com.av.pixel.jobs;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/** One try of an effect from the drafts. How it went is in its job. */
@Data
@Accessors(chain = true)
@Document(collection = "effect_tests")
public class EffectTest {

    public enum Verdict { approved, rejected }

    /** Made by the page, so a double click starts one */
    @Id
    private String id;
    private String effect;
    /** normal, backup or free */
    private String steps;
    /** Fingerprint of the recipe that made it */
    private String recipe;
    private long costMicros;
    /** True when the day of tests knows what it really cost. See EffectTests.countRest */
    private boolean counted;
    /** Form key and test photo */
    private Map<String, String> photos = new LinkedHashMap<>();
    /** Fingerprint of everything that was asked for, so one id cannot stand for two tests */
    private String request;
    private String job;
    private String who;
    private Date at;
    /** Null until somebody looked at it */
    private Verdict verdict;
}
