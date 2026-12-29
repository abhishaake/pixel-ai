package com.av.pixel.numbers;

import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.User;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.notices.Devices;
import com.av.pixel.notices.Outbox;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** How many people came back, made something and bought something. Only sums, never who. Tests of the admin page are nobody. */
@Component
public class Numbers {

    static final Set<Integer> PERIODS = Set.of(7, 30, 90);
    private static final String WHO = "People who made something, bought, or signed in. Days in UTC.";
    private static final String MADE = "made";
    private static final String BOUGHT = "bought";
    /** Ads and gifts are in the same table */
    private static final String PURCHASE = "^(APPLE|GOOGLE):";

    private final MongoTemplate mongoTemplate;
    private final Devices devices;
    private final Outbox outbox;
    private final Clock clock;

    @Autowired
    public Numbers (MongoTemplate mongoTemplate, Devices devices, Outbox outbox) {
        this(mongoTemplate, devices, outbox, Clock.systemUTC());
    }

    Numbers (MongoTemplate mongoTemplate, Devices devices, Outbox outbox, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.devices = devices;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** @param of those who had the chance, because the day is over */
    public record Came (int of, int came) {
    }

    public record Back (Came day1, Came day7, Came day30) {
    }

    /**
     * @param phones that are signed in and said yes to messages
     * @param sent   messages in this time
     * @param opened how often somebody tapped on one, counted once for each person and day
     */
    public record Told (int phones, long work, long ideas, long sent, long opened) {
    }

    public record People (int open, int made, int madeSecond, int saved, int shared, int credits, int bought) {
    }

    public record Day (String day, int open, int made, int saved, int shared, int credits, int bought) {
    }

    public record Report (String from, String to, String who, Back back, Told messages, People people, List<Day> days) {
    }

    /** Who did what on which day. A guest who joined an account is the same person as the account. */
    private class Tally {
        private final Map<String, String> accounts = new HashMap<>();
        private final Map<String, Set<String>> all = new HashMap<>();

        Tally () {
            Query joined = Query.query(where("joinedTo").ne(null));
            joined.fields().include("code", "joinedTo");
            read(joined, User.class, user -> accounts.put(user.getCode(), user.getJoinedTo()));
        }

        boolean isJoined (String userCode) {
            return accounts.containsKey(userCode);
        }

        String person (String userCode) {
            return accounts.getOrDefault(userCode, userCode);
        }

        void add (String name, String day, String userCode) {
            all.computeIfAbsent(name, key -> new HashSet<>()).add(person(userCode));
            all.computeIfAbsent(name + day, key -> new HashSet<>()).add(person(userCode));
        }

        int count (String name) {
            return all.getOrDefault(name, Set.of()).size();
        }

        Day day (String day) {
            return new Day(day, count(Events.OPEN + day), count(MADE + day), count(Events.SAVED + day), count(Events.SHARED + day),
                    count(Events.CREDITS + day), count(BOUGHT + day));
        }
    }

    /** @param days 7, 30 or 90, and today is one of them */
    public Report of (int days) {
        if (!PERIODS.contains(days)) {
            throw Refusal.form();
        }
        LocalDate today = LocalDate.now(clock);
        LocalDate from = today.minusDays(days - 1);
        Date start = Date.from(from.atStartOfDay(ZoneOffset.UTC).toInstant());
        Tally tally = new Tally();

        Query events = Query.query(where("day").gte(from.toString()).and("name").in(Events.NAMES));
        events.fields().include("userCode", "name", "day");
        read(events, Event.class, event -> tally.add(event.getName(), event.getDay(), event.getUserCode()));

        Map<String, Integer> items = new HashMap<>();
        Query made = Query.query(where("outcome").is(Outcome.DONE).and("ended").gte(start).and("userCode").ne(EffectTests.USER));
        made.fields().include("userCode", "ended");
        read(made, Job.class, job -> {
            tally.add(MADE, day(job.getEnded()), job.getUserCode());
            items.merge(tally.person(job.getUserCode()), 1, Integer::sum);
        });

        Query bought = Query.query(where("_id").regex(PURCHASE).and("creditedAt").gte(start));
        bought.fields().include("userCode", "creditedAt");
        read(bought, CreditClaim.class, claim -> tally.add(BOUGHT, day(claim.getCreditedAt()), claim.getUserCode()));

        List<Day> list = new ArrayList<>();
        for (LocalDate day = today; !day.isBefore(from); day = day.minusDays(1)) {
            list.add(tally.day(day.toString()));
        }
        People people = new People(tally.count(Events.OPEN), tally.count(MADE), (int) items.values().stream().filter(count -> count > 1).count(),
                tally.count(Events.SAVED), tally.count(Events.SHARED), tally.count(Events.CREDITS), tally.count(BOUGHT));
        return new Report(from.toString(), today.toString(), WHO, back(from, today, tally), told(from, start), people, list);
    }

    private Back back (LocalDate from, LocalDate today, Tally tally) {
        Query first = Query.query(where("first").gte(from.toString()));
        List<Visit> visits = new ArrayList<>();
        read(first, Visit.class, visit -> {
            if (!tally.isJoined(visit.getUserCode())) {
                visits.add(visit);
            }
        });
        return new Back(came(visits, today.minusDays(1), Visit::getDay1), came(visits, today.minusDays(13), Visit::getDay7),
                came(visits, today.minusDays(36), Visit::getDay30));
    }

    /** @param before only those who were here first before this day have had all their time */
    private static Came came (List<Visit> visits, LocalDate before, Function<Visit, Boolean> back) {
        List<Visit> over = visits.stream().filter(visit -> visit.getFirst().compareTo(before.toString()) < 0).toList();
        return new Came(over.size(), (int) over.stream().filter(visit -> Boolean.TRUE.equals(back.apply(visit))).count());
    }

    private Told told (LocalDate from, Date start) {
        Map<String, Integer> phones = new HashMap<>();
        devices.eachLiving(new Criteria(), phone -> {
            phones.merge("all", 1, Integer::sum);
            phones.merge("work", phone.isWork() ? 1 : 0, Integer::sum);
            phones.merge("ideas", Boolean.TRUE.equals(phone.getIdeas()) ? 1 : 0, Integer::sum);
        });
        long opened = mongoTemplate.count(Query.query(where("day").gte(from.toString()).and("name").is(Events.TAPPED)), Event.class);
        return new Told(phones.getOrDefault("all", 0), phones.getOrDefault("work", 0), phones.getOrDefault("ideas", 0),
                outbox.sentSince(start), opened);
    }

    private static String day (Date time) {
        return time.toInstant().atZone(ZoneOffset.UTC).toLocalDate().toString();
    }

    /** One after the other, because there can be many. */
    private <T> void read (Query query, Class<T> type, Consumer<T> each) {
        try (Stream<T> rows = mongoTemplate.stream(query, type)) {
            rows.forEach(each);
        }
    }
}
