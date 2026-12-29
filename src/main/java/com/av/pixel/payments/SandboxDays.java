package com.av.pixel.payments;

import com.av.pixel.payments.SandboxDay.Claim;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/** Purchases by Apple's reviewers and our testers cost nothing but give real credits, so there are only a few of them. */
@Component
@Slf4j
public class SandboxDays {

    static final int PER_USER = 3;
    static final int PER_DAY = 20;

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    @Autowired
    public SandboxDays (MongoTemplate mongoTemplate) {
        this(mongoTemplate, Clock.systemUTC());
    }

    SandboxDays (MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /**
     * Safe to repeat.
     *
     * @param family all codes of the user
     * @return false when this user or this day had enough
     */
    public boolean reserve (String claim, List<String> family) {
        List<String> before = claims(family);
        if (!before.contains(claim)) {
            if (before.size() >= PER_USER) {
                return false;
            }
            add(claim, family.getFirst());
        }
        // Nothing is ever taken out, so the place in the list stays. Of two at the same moment only one gets the last one.
        return claims(family).stream().limit(PER_USER).anyMatch(claim::equals);
    }

    /** All days, oldest first */
    private List<String> claims (List<String> family) {
        return mongoTemplate.find(Query.query(Criteria.where("claims.user").in(family)).with(Sort.by("_id")), SandboxDay.class).stream()
                .flatMap(day -> day.getClaims().stream()).filter(one -> family.contains(one.user())).map(Claim::claim).toList();
    }

    private void add (String claim, String userCode) {
        String day = LocalDate.now(clock).toString();
        try {
            mongoTemplate.upsert(byId(day), new Update().setOnInsert("claims", List.of()), SandboxDay.class);
        } catch (DuplicateKeyException e) {
            // Another purchase made it at the same moment.
        }
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(day).and("claims.claim").ne(claim).and("claims." + (PER_DAY - 1)).exists(false)),
                new Update().push("claims", new Claim(claim, userCode)), SandboxDay.class);
        boolean isFullNow = mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(day).and("claims." + (PER_DAY - 1)).exists(true).and("told").is(null)),
                Update.update("told", true), SandboxDay.class).getModifiedCount() == 1;
        if (isFullNow) {
            log.error("[CRITICAL] {} test purchases on {}. No more are paid out today", PER_DAY, day);
        }
    }

    private static Query byId (String day) {
        return Query.query(Criteria.where("_id").is(day));
    }
}
