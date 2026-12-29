package com.av.pixel.payments;

import com.av.pixel.dao.Packages;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.Map;

/** What a pack gives. Also one that left the credits page, that only the old apps sell, or that is a special offer. */
@Component
@AllArgsConstructor
public class Packs {

    /** The first two offer packs. Here too, so that whoever paid gets the credits even when the database does not know them. */
    static final Map<String, Integer> FIRST_OFFERS = Map.of("pixel_v8_offer_285", 285, "pixel_v8_offer_1050", 1050);

    private final MongoTemplate mongoTemplate;

    /** @return null for a pack nobody knows */
    public Integer credits (String productId) {
        if (productId == null) {
            return null;
        }
        PackHistory published = mongoTemplate.findById(productId, PackHistory.class);
        if (published != null) {
            return published.getCredits();
        }
        Packages old = mongoTemplate.findOne(Query.query(Criteria.where("packageId").is(productId)
                .and("deleted").ne(true).and("credits").gt(0)), Packages.class);
        return old == null ? FIRST_OFFERS.get(productId) : old.getCredits();
    }

    /**
     * From now on somebody may buy it, and then it counts for ever, whatever the pages say later.
     *
     * @return what it gives. Another number than the wanted one when it was kept before
     */
    public static int keep (MongoTemplate mongoTemplate, String productId, int credits, Date now) {
        Query query = Query.query(Criteria.where("_id").is(productId));
        try {
            mongoTemplate.upsert(query, new Update().setOnInsert("credits", credits).setOnInsert("at", now), PackHistory.class);
        } catch (DuplicateKeyException e) {
            // Somebody else kept it at the same moment.
        }
        return mongoTemplate.findOne(query, PackHistory.class).getCredits();
    }
}
