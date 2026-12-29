package com.av.pixel.dao;

import com.av.pixel.dao.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.List;

/** Never save a whole record that is already there: others change it at the same time. */
@EqualsAndHashCode(callSuper = true)
@Data
@Document(collection = "users")
@Accessors(chain = true)
public class User extends BaseEntity {

    String firstName;

    String lastName;

    String email;

    String phone;

    String code;

    String password;

    String imageUrl;

    /** Apple's own id for this person. Never changes, unlike the email. */
    String appleSubject;

    /** Google's own id for this person. Never changes, unlike the email. */
    String googleSubject;

    /** Started without signing in. Has no name, email or first credits. */
    Boolean guest;

    /** Which text about photos and AI this person agreed to. Empty when never, or taken back. */
    Integer consentVersion;

    Date consentAt;

    /** When this person said: stop sending my photos. Empty after agreeing again. */
    Date consentStopped;

    /** APPLE or GOOGLE, whichever this person used last. Empty on records from before 8.0 */
    String provider;

    /** Guests that became part of this account. Their things keep the old code, see Codes. */
    List<String> joined;

    /** On a guest: the account it belongs to */
    String joinedTo;

    /** On a guest: while it is here, the join can still be called off, by whoever wrote it. */
    String joinMark;

    /** On a guest: when the join was finished */
    Date joinedAt;

    /** When this person deleted the account. The record stays, so that its code is never given out again. */
    Date leaving;

    /** When everything of a deleted account was gone */
    Date left;

    /** When the sweep has to look at this record again, because a join or a deletion is not finished */
    Date sweepAt;

    /** Only until Apple was told that this person left */
    @ToString.Exclude
    String appleRefresh;

    /** Had an account before and deleted it, so there are no first credits */
    Boolean noGift;

    /** The job that uses the free picture, see FreePictures */
    String freeJob;

    /** We marked a phone at Apple for this user */
    Boolean freeDevice;

    /** Since then there is no free picture any more */
    Date freeAt;

    /** Somebody else had the free picture on the phone of this user. Says nothing about the account a guest joins. */
    Date freeRefused;
}
