package com.av.pixel.credits;

import com.av.pixel.credits.SpendDay.Entry;
import com.av.pixel.jobs.EffectTests;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;

/** The most that AI work may cost us in one UTC day, for everybody and for each user. */
@Component
@Slf4j
public class SpendLimitMongo implements SpendLimit {

    private static final int USER_PERCENT = 25;
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]+");

    private final MongoTemplate mongoTemplate;
    private final Clock clock;
    private final long limit;
    private final long userLimit;

    @Autowired
    public SpendLimitMongo (MongoTemplate mongoTemplate, @Value("${jobs.daily-limit-usd:20}") BigDecimal dollars) {
        this(mongoTemplate, dollars, Clock.systemUTC());
    }

    SpendLimitMongo (MongoTemplate mongoTemplate, BigDecimal dollars, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
        this.limit = dollars.movePointRight(6).longValueExact();
        this.userLimit = limit / 100 * USER_PERCENT;
    }

    @Override
    public Full full (String userCode, long micros) {
        SpendDay day = read(today().toString(), userCode, null);
        return report(why(day == null ? new SpendDay() : day, userCode, micros));
    }

    @Override
    public Reserved reserve (String jobKey, String userCode, long micros) {
        check(userCode, micros);
        LocalDate today = today();
        SpendDay counted = recent(jobKey);
        if (counted != null) {
            return new Reserved(counted.getId(), null);
        }
        create(today.toString());

        SpendDay after = micros > most(userCode) ? null : change(room(today, userCode, micros).and("jobs.job").ne(jobKey), new Update()
                .inc("spent", micros)
                .inc("users." + userCode, micros)
                .push("jobs", new Entry(jobKey, userCode, micros, null)));
        if (after != null) {
            reportSum(after);
            return new Reserved(after.getId(), null);
        }
        SpendDay now = read(today.toString(), userCode, jobKey);
        if (now.of(jobKey) != null) {
            return new Reserved(now.getId(), null);
        }
        Full why = report(why(now, userCode, micros));
        // Room that appeared this very moment is for the next one who asks.
        return new Reserved(null, why == null ? Full.DAY : why);
    }

    @Override
    public void correct (String jobKey, String day, long realMicros) {
        SpendDay found = day == null ? recent(jobKey) : read(day, null, jobKey);
        Entry entry = found == null ? null : found.of(jobKey);
        if (entry == null || entry.real() != null || realMicros < 0) {
            return;
        }
        long change = realMicros - entry.micros();
        SpendDay after = change(Criteria.where("_id").is(found.getId())
                .and("jobs").elemMatch(Criteria.where("job").is(jobKey).and("real").is(null)), new Update()
                .inc("spent", change)
                .inc("users." + entry.user(), change)
                .set("jobs.$.real", realMicros));
        if (after != null) {
            reportSum(after);
        }
    }

    @Override
    public Reserved reserveSmall (String userCode, long micros) {
        check(userCode, micros);
        LocalDate today = today();
        create(today.toString());
        SpendDay after = micros > most(userCode) ? null
                : change(room(today, userCode, micros), new Update().inc("spent", micros).inc("users." + userCode, micros));
        if (after != null) {
            reportSum(after);
            return new Reserved(after.getId(), null);
        }
        Full why = report(why(read(today.toString(), userCode, null), userCode, micros));
        return new Reserved(null, why == null ? Full.DAY : why);
    }

    @Override
    public void correctSmall (String day, String userCode, long reservedMicros, long realMicros) {
        long change = Math.max(0, realMicros) - reservedMicros;
        SpendDay after = change(Criteria.where("_id").is(day), new Update().inc("spent", change).inc("users." + userCode, change));
        if (after != null) {
            reportSum(after);
        }
    }

    private static void check (String userCode, long micros) {
        if (micros <= 0 || !CODE.matcher(userCode).matches()) {
            throw new IllegalArgumentException("A job needs a cost and a user");
        }
    }

    /** The tests of the admin page have a limit of their own, so only that of the whole day counts for them. */
    private long most (String userCode) {
        return EffectTests.USER.equals(userCode) ? limit : userLimit;
    }

    private Criteria room (LocalDate day, String userCode, long micros) {
        String userSum = "users." + userCode;
        return Criteria.where("_id").is(day.toString()).and("spent").lte(limit - micros)
                .orOperator(Criteria.where(userSum).lte(most(userCode) - micros), Criteria.where(userSum).exists(false));
    }

    private SpendDay recent (String jobKey) {
        LocalDate today = today();
        Query query = Query.query(Criteria.where("_id").in(today.toString(), today.minusDays(1).toString()).and("jobs.job").is(jobKey));
        return mongoTemplate.findOne(only(query, null, jobKey), SpendDay.class);
    }

    private SpendDay read (String day, String userCode, String jobKey) {
        return mongoTemplate.findOne(only(Query.query(Criteria.where("_id").is(day)), userCode, jobKey), SpendDay.class);
    }

    /** The record of a busy day is large, and one user or job is a small part of it. */
    private static Query only (Query query, String userCode, String jobKey) {
        query.fields().include("spent", "alerts");
        if (userCode != null) {
            query.fields().include("users." + userCode);
        }
        if (jobKey != null) {
            query.fields().elemMatch("jobs", Criteria.where("job").is(jobKey));
        }
        return query;
    }

    private Full why (SpendDay day, String userCode, long micros) {
        if (day.getSpent() + micros > limit) {
            return Full.DAY;
        }
        return day.getUsers().getOrDefault(userCode, 0L) + micros > most(userCode) ? Full.USER : null;
    }

    private void create (String day) {
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("_id").is(day)), new Update()
                    .setOnInsert("spent", 0L)
                    .setOnInsert("jobs", List.of())
                    .setOnInsert("alerts", List.of()), SpendDay.class);
        } catch (DuplicateKeyException e) {
            // Another job made it at the same moment.
        }
    }

    private void reportSum (SpendDay day) {
        if (day.getSpent() >= limit) {
            alert(day.getId(), 100);
        } else if (day.getSpent() >= limit / 100 * 80) {
            alert(day.getId(), 80);
        }
    }

    /** The last job seldom fills the day exactly. It is full when somebody has to be sent away. */
    private Full report (Full why) {
        if (why == Full.DAY) {
            create(today().toString());
            alert(today().toString(), 100);
        }
        return why;
    }

    private void alert (String day, int percent) {
        boolean first = mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(day).and("alerts").ne(percent)),
                new Update().push("alerts", percent), SpendDay.class).getModifiedCount() == 1;
        if (first) {
            log.error("[CRITICAL] {}% of the daily limit for AI work is used on {}", percent, day);
        }
    }

    private SpendDay change (Criteria which, Update update) {
        return mongoTemplate.findAndModify(only(Query.query(which), null, null), update, FindAndModifyOptions.options().returnNew(true), SpendDay.class);
    }

    private LocalDate today () {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
