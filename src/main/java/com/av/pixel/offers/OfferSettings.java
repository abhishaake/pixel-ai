package com.av.pixel.offers;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.List;

/** What the admin page says about special offers. One record. Without it, and for what is not in it, this here counts. */
@Data
@Accessors(chain = true)
@Document(collection = "offer_settings")
public class OfferSettings {

    static final String ID = "offer";

    /**
     * @param instead   the normal pack
     * @param productId the cheaper one with the same credits
     * @param usdCents  only to work out what is left for us, or null
     */
    public record Pair (String instead, String productId, Integer usdCents) {
    }

    @Id
    private String id = ID;
    private boolean on;
    /** Whether a message goes out by itself on the day after an offer began. Those sent from the admin page do not need it */
    private boolean messages;
    /** Hours after the unfinished purchase, at least */
    private int wait = 1;
    /** So long an offer lasts */
    private int hours = 48;
    /** The pause after an offer and after a purchase */
    private int days = 90;
    private List<Pair> pairs = List.of(new Pair("pixel_v8_credits_285", "pixel_v8_offer_285", null),
            new Pair("pixel_v8_credits_1050", "pixel_v8_offer_1050", null));
    private Date updated;

    /** Read each time, so a change works at once on all servers. */
    public static OfferSettings now (MongoTemplate mongoTemplate) {
        OfferSettings saved = mongoTemplate.findById(ID, OfferSettings.class);
        return saved == null ? new OfferSettings() : saved;
    }
}
