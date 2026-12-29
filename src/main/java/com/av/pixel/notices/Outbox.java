package com.av.pixel.notices;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.Date;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Messages that wait to be sent. Each change is one step in the database, and only whoever claimed a message last may change it. */
@Component
public class Outbox {

    /** Longer than one call to Apple */
    static final Duration LEASE = Duration.ofSeconds(30);
    /** So long after the end a phone that says yes still gets the message. */
    static final Duration LATE_PHONE = Duration.ofMinutes(10);
    private static final Duration[] PAUSES = {Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(30), Duration.ofMinutes(1),
            Duration.ofMinutes(2), Duration.ofMinutes(5)};

    private static final FindAndModifyOptions NEW = FindAndModifyOptions.options().returnNew(true);

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    @Autowired
    public Outbox (MongoTemplate mongoTemplate) {
        this(mongoTemplate, Clock.systemUTC());
    }

    Outbox (MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /** Once for each id, however often it is called. */
    void add (OutboxRow row) {
        try {
            mongoTemplate.insert(row.setState(OutboxRow.WAITING));
        } catch (DuplicateKeyException e) {
            // It is there
        }
    }

    /** Gives the message that waits longest to this server. Counts as a try, so a stop counts too. Ideas and offers have time. */
    OutboxRow claim () {
        OutboxRow row = claim(where("kind").nin(OutboxRow.IDEA, OutboxRow.OFFER));
        return row != null ? row : claim(where("kind").in(OutboxRow.IDEA, OutboxRow.OFFER));
    }

    private OutboxRow claim (Criteria kind) {
        Criteria free = kind.and("state").is(OutboxRow.WAITING).and("due").lte(now())
                .orOperator(where("leaseUntil").is(null), where("leaseUntil").lte(now()));
        return mongoTemplate.findAndModify(Query.query(free).with(Sort.by("due")),
                new Update().inc("tries", 1).set("leaseUntil", in(LEASE)), NEW, OutboxRow.class);
    }

    /** Before each call to Apple. @return false when somebody else has it now */
    boolean renew (OutboxRow row) {
        return change(mine(row), Update.update("leaseUntil", in(LEASE)));
    }

    /** Apple took it for this phone. */
    boolean taken (OutboxRow row, String phone) {
        row.getDone().add(phone);
        return change(mine(row), new Update().addToSet("done", phone).set("leaseUntil", in(LEASE)));
    }

    /** @return false when somebody else has it now */
    boolean end (OutboxRow row, String state) {
        Update change = Update.update("state", state).unset("leaseUntil");
        return change(mine(row), OutboxRow.SENT.equals(state) ? change.set("sentAt", now()) : change);
    }

    /** Another try after a pause that grows. */
    void later (OutboxRow row) {
        Duration pause = PAUSES[Math.clamp(row.getTries() - 1, 0, PAUSES.length - 1)];
        change(mine(row), Update.update("due", in(pause)).unset("leaseUntil"));
    }

    /** It may only go out at this moment, and its hour begins there. */
    void postpone (OutboxRow row, Date moment) {
        change(mine(row), Update.update("due", moment).set("created", moment).unset("leaseUntil"));
    }

    /** There was no phone. When one came while we were looking, it goes on at once. */
    void nobody (OutboxRow row) {
        if (!change(mine(row).and("phones").is(row.getPhones()), Update.update("state", OutboxRow.NOBODY).unset("leaseUntil"))) {
            change(mine(row), new Update().unset("leaseUntil"));
        }
    }

    /** Somebody has a phone now. Called after it was saved, so one of the two sees the other. */
    void phoneCame (Collection<String> codes) {
        mongoTemplate.updateMulti(Query.query(where("userCode").in(codes).and("state").in(OutboxRow.WAITING, OutboxRow.NOBODY)
                        .and("kind").in(OutboxRow.READY, OutboxRow.FAILED_ITEM).and("created").gt(in(LATE_PHONE.negated()))),
                Update.update("state", OutboxRow.WAITING).inc("phones", 1), OutboxRow.class);
    }

    /** The idea was stopped, so nobody else gets it. */
    void stop (String idea) {
        mongoTemplate.updateMulti(Query.query(where("state").is(OutboxRow.WAITING).and("kind").is(OutboxRow.IDEA).and("idea").is(idea)),
                Update.update("state", OutboxRow.NOT_NEEDED).unset("leaseUntil"), OutboxRow.class);
    }

    /** A test that was sent already. It is only written down. */
    void tested (OutboxRow row) {
        try {
            mongoTemplate.insert(row);
        } catch (DuplicateKeyException e) {
            // A second one in the same millisecond. It was sent too, and one line about it is enough
        }
    }

    /** @param created today, in UTC */
    long givenUpSince (Date created) {
        return count(where("state").is(OutboxRow.GIVEN_UP).and("created").gte(created));
    }

    /** Tests do not count. */
    public long sentSince (Date time) {
        // The first part is only for the index: nothing is sent much later than it was due
        return count(where("state").is(OutboxRow.SENT).and("due").gte(Date.from(time.toInstant().minus(NoticeWorker.GIVE_UP.multipliedBy(2))))
                .and("sentAt").gte(time).and("kind").ne(OutboxRow.TEST));
    }

    long waiting () {
        return count(where("state").is(OutboxRow.WAITING));
    }

    private long count (Criteria which) {
        return mongoTemplate.count(Query.query(which), OutboxRow.class);
    }

    private boolean change (Criteria which, Update change) {
        return mongoTemplate.updateFirst(Query.query(which), change, OutboxRow.class).getMatchedCount() == 1;
    }

    private static Criteria mine (OutboxRow row) {
        return where("_id").is(row.getId()).and("state").is(OutboxRow.WAITING).and("tries").is(row.getTries());
    }

    private Date now () {
        return Date.from(clock.instant());
    }

    private Date in (Duration time) {
        return Date.from(clock.instant().plus(time));
    }
}
