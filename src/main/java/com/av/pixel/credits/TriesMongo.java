package com.av.pixel.credits;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;

/** Stops somebody who keeps sending work that we pay for and that can never be delivered. */
@Component
public class TriesMongo implements Tries {

    static final int REFUSED = 5;
    static final int ANY = 10;
    static final long MICROS = 6_000_000;
    static final int IDEAS = 60;
    static final int HELPS = 5;

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    @Autowired
    public TriesMongo (MongoTemplate mongoTemplate) {
        this(mongoTemplate, Clock.systemUTC());
    }

    TriesMongo (MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    @Override
    public boolean reached (String userCode) {
        UserTries today = mongoTemplate.findById(id(userCode, today()), UserTries.class);
        return today != null && (today.getRefused() >= REFUSED || today.getAll() >= ANY || today.getMicros() >= MICROS);
    }

    @Override
    public void ended (String userCode, String jobKey, boolean refused, long costMicros) {
        String today = id(userCode, today()), yesterday = id(userCode, today().minusDays(1));
        if (mongoTemplate.exists(Query.query(Criteria.where("_id").in(List.of(today, yesterday)).and("jobs").is(jobKey)), UserTries.class)) {
            return;
        }
        make(today);
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(today).and("jobs").ne(jobKey)), new Update()
                .inc("refused", refused ? 1 : 0)
                .inc("all", 1)
                .inc("micros", Math.max(0, costMicros))
                .push("jobs", jobKey), UserTries.class);
    }

    @Override
    public boolean idea (String userCode) {
        return count(userCode, "ideas", IDEAS);
    }

    @Override
    public boolean better (String userCode, int most) {
        return most > 0 && count(userCode, "betters", most);
    }

    @Override
    public boolean help (String userCode) {
        return count(userCode, "helps", HELPS);
    }

    private boolean count (String userCode, String field, int most) {
        String today = id(userCode, today());
        make(today);
        // Not "less than", because a row from before may not have the field
        return mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(today).and(field).not().gte(most)),
                new Update().inc(field, 1), UserTries.class).getModifiedCount() == 1;
    }

    private void make (String today) {
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("_id").is(today)),
                    new Update().setOnInsert("at", Date.from(clock.instant())), UserTries.class);
        } catch (DuplicateKeyException e) {
            // Another server made it at the same moment.
        }
    }

    private static String id (String userCode, LocalDate day) {
        return userCode + ":" + day;
    }

    private LocalDate today () {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
