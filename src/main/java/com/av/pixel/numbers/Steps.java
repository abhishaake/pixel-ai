package com.av.pixel.numbers;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.accounts.HourCounts;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Adds up which steps phones reached, also before anybody agreed or has a session. The phone remembers what it reported.
 * Here are only sums, so nobody can be recognised.
 */
@Component
public class Steps {

    static final String OPEN = "open";
    /** The way to the first result */
    static final List<String> RESULT = List.of(OPEN, "effect", "input", "create", "ok_shown", "ok_yes", "started", "done");
    /** The way to the first payment */
    static final List<String> PAY = List.of(OPEN, "credits", "buy", "paid");
    /** What gets in the way */
    static final List<String> BLOCKERS = List.of("ok_no", "photo_bad", "words_bad", "wall", "not_now", "failed", "no_prices",
            "buy_cancelled", "buy_waiting", "buy_failed");
    /** What phones may send */
    static final Set<String> NAMES = Stream.of(RESULT, PAY, BLOCKERS).flatMap(List::stream).collect(Collectors.toUnmodifiableSet());
    /** About special offers. Only the server counts these, so no phone may send them */
    public static final String OFFER_GIVEN = "offer_given", OFFER_SEEN = "offer_seen", OFFER_BOUGHT = "offer_bought", OFFER_NORMAL = "offer_normal";

    /** By the day on which a phone was first here */
    static final String FIRST = "first";
    /** By the day on which it was done */
    static final String DAY = "day";

    private static final int FIRST_BACK = 90, DAYS_BACK = 7;
    static final int MOST_DAYS = 8, MOST_NAMES = 30;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final MongoTemplate mongoTemplate;
    private final HourCounts counts;
    private final int limit;
    private final Clock clock;

    @Autowired
    public Steps (MongoTemplate mongoTemplate, @Value("${steps.per-network-hour:600}") int limit) {
        this(mongoTemplate, limit, Clock.systemUTC());
    }

    public Steps (MongoTemplate mongoTemplate, int limit, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.counts = new HourCounts(mongoTemplate, clock);
        this.limit = limit;
        this.clock = clock;
    }

    private record Sum (String kind, LocalDate day, String name) {
        String id () {
            return kind + ":" + day + ":" + name;
        }
    }

    /**
     * What is odd or not known is left out, because an app can be newer than the server. Never a refusal.
     *
     * @param address from {@link ClientAddress}
     * @param body    as it was sent, or null
     */
    public void add (String address, byte[] body) {
        Set<Sum> sums = read(body);
        if (sums.isEmpty()) {
            return;
        }
        // The smallest network first: whoever sends too much must not use up the places of the neighbours
        for (String network : ClientAddress.networks(address)) {
            if (counts.add("steps:", network) > limit) {
                return;
            }
        }
        sums.forEach(this::add);
    }

    /** For what only the server knows. Once more on the day of today. */
    public void count (String name) {
        add(new Sum(DAY, LocalDate.now(clock), name));
    }

    /** Each sum only once, also when a day was sent twice. */
    private Set<Sum> read (byte[] body) {
        Set<Sum> sums = new LinkedHashSet<>();
        JsonNode sent;
        try {
            sent = body == null ? null : JSON.readTree(body);
        } catch (IOException e) {
            return sums;
        }
        if (sent == null) {
            return sums;
        }
        add(sums, FIRST, day(sent.path("first"), FIRST_BACK), sent.path("reached"));
        list(sent.path("days")).limit(MOST_DAYS).forEach(one -> add(sums, DAY, day(one.path("day"), DAYS_BACK), one.path("names")));
        return sums;
    }

    private static void add (Collection<Sum> sums, String kind, LocalDate day, JsonNode names) {
        if (day != null) {
            list(names).limit(MOST_NAMES).filter(JsonNode::isTextual).map(JsonNode::textValue).filter(NAMES::contains)
                    .forEach(name -> sums.add(new Sum(kind, day, name)));
        }
    }

    private static Stream<JsonNode> list (JsonNode node) {
        return node.isArray() ? StreamSupport.stream(node.spliterator(), false) : Stream.empty();
    }

    /** @return null when it is no day, too old, or later than tomorrow. The clock of a phone can be a little ahead */
    private LocalDate day (JsonNode node, int back) {
        LocalDate today = LocalDate.now(clock);
        try {
            LocalDate day = node.isTextual() ? LocalDate.parse(node.textValue()) : null;
            return day == null || day.isBefore(today.minusDays(back)) || day.isAfter(today.plusDays(1)) ? null : day;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private void add (Sum sum) {
        Query query = Query.query(where("_id").is(sum.id()));
        Update change = new Update().inc("count", 1).set("at", Date.from(clock.instant())).setOnInsert("kind", sum.kind())
                .setOnInsert("day", sum.day().toString()).setOnInsert("name", sum.name());
        try {
            mongoTemplate.upsert(query, change, StepSum.class);
        } catch (DuplicateKeyException e) {
            // Another request made it at the same moment, so now it is there
            mongoTemplate.upsert(query, change, StepSum.class);
        }
    }
}
