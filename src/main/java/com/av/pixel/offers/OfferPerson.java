package com.av.pixel.offers;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.util.Date;

/**
 * The last purchase that somebody did not finish, and the last offer. The database deletes it at {@code goneAt}, and
 * {@link Offers#tidy} takes away the one of the two that is to go earlier.
 */
@Data
@Accessors(chain = true)
@Document(collection = "offer_people")
public class OfferPerson {

    /** Bought: the offer pack, the normal pack, or something else */
    static final String END_OFFER = "offer", END_NORMAL = "normal", END_OTHER = "other";

    /** The first of all codes of this person at that time */
    @Id
    private String id;
    private String userCode;
    private Unfinished unfinished;
    private Given offer;
    private Date goneAt;

    public record Unfinished (String productId, Date at) {
    }

    /** Copied when it is given, so later changes of the settings do not touch it. */
    @Data
    @Accessors(chain = true)
    public static class Given {
        /** Not called id, or the database would take it for one of its own */
        @Field("id")
        private String key;
        private String productId;
        private String instead;
        private int credits;
        /** The pause of the settings at that time. Later changes neither hide this offer nor bring it back */
        private int days;
        private Date from;
        /** Never written again */
        private Date to;
        private Date seen;
        /** Closed on Home */
        private Date hidden;
        /** What ended it by a purchase. Null when it ends by time */
        private String end;
        private Date endAt;
        /** A guest joined this person, and the two together may not have it. Null when it may be shown */
        private Date refused;
    }
}
