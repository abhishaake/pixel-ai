package com.av.pixel.accounts;

import com.av.pixel.helper.UserTokenHelper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/** Counts what comes from one network in this hour. In the database, so all servers count together, and never with the address itself. */
public class HourCounts {

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    public HourCounts (MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /**
     * @param what    keeps different counts apart, such as steps:
     * @param network one of {@link ClientAddress#networks}
     * @return how many there are now, with this one
     */
    public int add (String what, String network) {
        Instant hour = hour();
        return add(hour + ":" + what + UserTokenHelper.hash(hour + network));
    }

    int addToAll () {
        return add(hour() + ":all");
    }

    private Instant hour () {
        return clock.instant().truncatedTo(ChronoUnit.HOURS);
    }

    private int add (String id) {
        Query query = Query.query(Criteria.where("_id").is(id));
        Update update = new Update().inc("count", 1).setOnInsert("at", Date.from(clock.instant()));
        FindAndModifyOptions options = FindAndModifyOptions.options().upsert(true).returnNew(true);
        try {
            return mongoTemplate.findAndModify(query, update, options, SessionCount.class).getCount();
        } catch (DuplicateKeyException e) {
            // Another request made it at the same moment, so now it is there.
            return mongoTemplate.findAndModify(query, update, options, SessionCount.class).getCount();
        }
    }
}
