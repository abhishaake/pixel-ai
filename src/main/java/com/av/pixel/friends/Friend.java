package com.av.pixel.friends;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Somebody who came with the code of a friend. That can happen once. */
@Data
@Accessors(chain = true)
@Document(collection = "friends")
public class Friend {

    /** Apple did not say yet that the phone is marked. Counts as not entered */
    static final String MARKING = "marking";
    static final String WAITING = "waiting";
    /** Bought something. It is paid when Apple still says so a week later */
    static final String BOUGHT = "bought";
    static final String PAID = "paid";
    static final String REFUSED = "refused";

    /** The user code of the one who came */
    @Id
    private String id;
    private String userCode;
    /** The user code of the one whose code it was. Null when that account was deleted */
    private String inviter;
    private Date at;
    /** The first purchase after that, see CreditClaim */
    private String claim;
    private Date payAt;
    private String state;
    /** Why it was refused: test, refund, gone, or own when it was the same person after all */
    private String why;
}
