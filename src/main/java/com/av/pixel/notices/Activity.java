package com.av.pixel.notices;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** The progress of one item on a lock screen, and what it shows there. */
@Data
@Accessors(chain = true)
@Document(collection = "activities")
public class Activity {

    /** Id of the item */
    @Id
    private String id;
    private String userCode;
    /** Apple's address of it */
    @ToString.Exclude
    private String token;
    private boolean sandbox;
    /** What was sent last. Null before the first time */
    private Integer step;
    private String state;
    /** Only for the end, which must not get lost */
    private Date leaseUntil;
    private Date at;
}
