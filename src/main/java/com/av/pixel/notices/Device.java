package com.av.pixel.notices;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** A phone that said yes to messages. It belongs to the session that named it last, and is worth nothing after it. */
@Data
@Accessors(chain = true)
@Document(collection = "devices")
public class Device {

    /** Apple's address of the phone */
    @Id
    @ToString.Exclude
    private String id;
    private String userCode;
    /** Id of its record in user_token */
    private ObjectId session;
    private boolean sandbox;
    /** Null when we do not know the hour there. Then it gets no ideas */
    private String zone;
    private String lang;
    private String version;
    /** Wants to hear about finished items */
    private boolean work;
    /** Wants to hear about new effects. Null when not */
    private Boolean ideas;
    /** Said yes to words that name offers too. Null when not, also for everybody who said yes before there were any */
    private Boolean offers;
    /** When a reminder of the phone itself will come */
    private Date planned;

    /** When the app last said that this is its address */
    private Date at;
    /** When the app was last used */
    private Date seenAt;
}
