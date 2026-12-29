package com.av.pixel.notices;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** An idea for people who want to hear of new effects and special days. Written on the admin page. */
@Data
@Accessors(chain = true)
@Document(collection = "suggestions")
public class Suggestion {

    static final String DRAFT = "draft";
    /** Somebody saw it on a phone, with exactly these words and this link */
    static final String TESTED = "tested";
    static final String ON = "on";
    /** Its time is over */
    static final String DONE = "done";

    @Id
    private String id;
    private String title;
    private String body;
    /** Where a tap leads, such as effect:lantern-walk */
    private String link;
    private Date from;
    private Date to;
    private String state;
    private Date testedAt;
    /** To how many people */
    private int sent;
    /** By how many people */
    private int opened;
    /** When somebody last wrote on it. Tests and switching on and off do not count */
    private Date updated;
}
