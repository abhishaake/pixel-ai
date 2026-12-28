package com.av.pixel.payments;

import com.av.pixel.dao.Packages;
import lombok.AllArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

/** What a pack gives. Also one that left the credits page, or that only the old apps sell. */
@Component
@AllArgsConstructor
public class Packs {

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
        return old == null ? null : old.getCredits();
    }
}
