package com.av.pixel.numbers;

import com.av.pixel.notices.Ideas;
import com.av.pixel.notices.OfferNotices;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Set;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Counts a few things that people do. Only names from this list, never words, photos or effects. */
@Component
public class Events {

    static final String OPEN = "open";
    static final String SAVED = "saved";
    static final String SHARED = "shared";
    static final String CREDITS = "credits";
    /** A message was tapped. Only the server writes it */
    static final String TAPPED = "tapped";

    static final Set<String> NAMES = Set.of(OPEN, SAVED, SHARED, CREDITS);
    static final int MOST = 10;

    private static final String IDEA = "idea", OFFER = "offer";
    private static final Set<String> ABOUT_ITEMS = Set.of("ready", "failed");
    private static final FindAndModifyOptions UPSERT = FindAndModifyOptions.options().upsert(true).returnNew(true);

    private final MongoTemplate mongoTemplate;
    private final Ideas ideas;
    private final OfferNotices offers;
    private final Clock clock;

    @Autowired
    public Events (MongoTemplate mongoTemplate, Ideas ideas, OfferNotices offers) {
        this(mongoTemplate, ideas, offers, Clock.systemUTC());
    }

    Events (MongoTemplate mongoTemplate, Ideas ideas, OfferNotices offers, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.ideas = ideas;
        this.offers = offers;
        this.clock = clock;
    }

    /** What is not known is left out, because an app can be newer than the server. */
    public void add (String userCode, List<String> names) {
        if (names == null) {
            return;
        }
        List<String> known = names.stream().limit(MOST).filter(name -> name != null && NAMES.contains(name)).distinct().toList();
        known.forEach(name -> add(userCode, name));
        if (known.contains(OPEN)) {
            visit(userCode);
        }
    }

    /** Somebody tapped on a message. */
    public void opened (String userCode, String kind, String id) {
        if (kind != null && ABOUT_ITEMS.contains(kind) || id != null && (IDEA.equals(kind) && ideas.opened(userCode, id)
                || OFFER.equals(kind) && offers.opened(userCode, id))) {
            add(userCode, TAPPED);
        }
    }

    private void add (String userCode, String name) {
        String day = today().toString();
        try {
            mongoTemplate.insert(new Event().setId(userCode + ":" + name + ":" + day).setUserCode(userCode).setName(name).setDay(day).setAt(now()));
        } catch (DuplicateKeyException e) {
            // Counted on this day already
        }
    }

    private void visit (String userCode) {
        Query mine = Query.query(where("_id").is(userCode));
        Update change = new Update().set("at", now()).setOnInsert("userCode", userCode).setOnInsert("first", today().toString());
        Visit visit;
        try {
            visit = mongoTemplate.findAndModify(mine, change, UPSERT, Visit.class);
        } catch (DuplicateKeyException e) {
            visit = mongoTemplate.findAndModify(mine, change, UPSERT, Visit.class);
        }
        long days = ChronoUnit.DAYS.between(LocalDate.parse(visit.getFirst()), today());
        String back = days == 1 ? "day1" : days >= 7 && days <= 13 ? "day7" : days >= 30 && days <= 36 ? "day30" : null;
        if (back != null) {
            mongoTemplate.updateFirst(mine, Update.update(back, true), Visit.class);
        }
    }

    private LocalDate today () {
        return LocalDate.now(clock);
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
