package com.av.pixel.notices;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Set;

/** One message to one person. Its id names what it is about, so there is never a second one about the same thing. */
@Data
@Accessors(chain = true)
@Document(collection = "outbox")
public class OutboxRow {

    static final String READY = "ready";
    static final String FAILED_ITEM = "failed";
    static final String IDEA = "idea";
    /** About a special offer. Its id stands in idea */
    static final String OFFER = "offer";
    /** An idea that somebody sent to one user from the admin page */
    static final String TEST = "test";

    static final String WAITING = "waiting";
    static final String SENT = "sent";
    /** There was no phone. It waits again when one comes soon */
    static final String NOBODY = "nobody";
    static final String NOT_NEEDED = "not-needed";
    static final String GIVEN_UP = "given-up";
    static final String FAILED = "failed";

    /** ready:(job), also for one that did not work, idea:(idea):(user code), offer:(offer):(user code) or test:(idea):(time) */
    @Id
    private String id;
    private String userCode;
    private String kind;
    private String job;
    private String idea;
    /** Somebody sent this one from the admin page */
    private Boolean byHand;

    private String state;
    private Date created;
    private Date due;
    private Date leaseUntil;
    /** Goes up with every claim. Whoever has an older number may not write any more. */
    private int tries;
    /** How often a phone came while this was waiting */
    private int phones;
    /** Fingerprints of the phones that Apple took it for */
    private Set<String> done = new LinkedHashSet<>();
    private Date sentAt;
    /** An idea or offer that was tapped */
    private Boolean opened;

    static String ready (String job) {
        return "ready:" + job;
    }

    static String idea (String idea, String userCode) {
        return "idea:" + idea + ":" + userCode;
    }

    static String offer (String offer, String userCode) {
        return "offer:" + offer + ":" + userCode;
    }

    /** What nobody waits for. Messages about items come first */
    boolean hasTime () {
        return IDEA.equals(kind) || OFFER.equals(kind);
    }

    boolean isByHand () {
        return Boolean.TRUE.equals(byHand);
    }

    static String test (String idea, long time) {
        return "test:" + idea + ":" + time;
    }
}
