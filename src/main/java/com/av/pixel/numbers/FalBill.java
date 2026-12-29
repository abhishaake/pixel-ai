package com.av.pixel.numbers;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.credits.SpendDay;
import com.av.pixel.engines.FalAccount;
import com.av.pixel.engines.FalAccount.Bill;
import com.av.pixel.engines.FalAccount.State;
import com.av.pixel.engines.FalAccount.Use;
import com.av.pixel.engines.FalEngine;
import com.av.pixel.engines.FalText;
import com.av.pixel.exception.Refusal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** What is left at fal.ai and what they billed, beside what we counted ourselves, see {@link SpendDay}. Only the page of the admin asks them. */
@Component
public class FalBill {

    static final Set<Integer> PERIODS = Set.of(1, 7, 30, 90);
    /** One answer serves everybody for this time. A failure too, so nobody asks them again and again. */
    static final Duration KEEP = Duration.ofMinutes(5);
    /** Always read, because the warning looks at it */
    private static final int WEEK = 7;
    private static final int ENOUGH_DAYS = 3;
    private static final double ENOUGH_USD = 10;
    private static final double MICROS = 1_000_000;

    private final MongoTemplate mongoTemplate;
    private final FalAccount account;
    private final Clock clock;
    private final ReentrantLock one = new ReentrantLock();
    private volatile Known known;
    private volatile Credit credit;

    @Autowired
    public FalBill (MongoTemplate mongoTemplate, FalAccount account) {
        this(mongoTemplate, account, Clock.systemUTC());
    }

    public FalBill (MongoTemplate mongoTemplate, FalAccount account, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.account = account;
        this.clock = clock;
    }

    /**
     * @param at        when it was read
     * @param warnBelow what 3 days cost at the pace of the last 7, and at least 10 dollars
     */
    public record Credit (double usd, Date at, double warnBelow, boolean low) {
    }

    /** @param fal null when it could not be read. @param own what we counted */
    public record Day (String day, Double fal, double own) {
    }

    /** @param name the name on our pages, or the address of the model when we do not know it */
    public record Model (String name, String unit, double quantity, double usd) {
    }

    /**
     * @param at     when fal.ai was asked, also when that failed
     * @param credit the last one we could read, so it can be older
     * @param fal    null when it could not be read
     * @param models those that cost most first
     */
    public record Report (String from, String to, State state, Date at, Credit credit, Double fal, double own, List<Day> days, List<Model> models, boolean cut) {
    }

    private record Known (Instant at, LocalDate today, int days, Bill bill) {
    }

    /** The last known credit. Never asks anybody, so it is null until somebody has opened the page. */
    public Credit credit () {
        return credit;
    }

    /** @param days 1, 7, 30 or 90, and today is one of them. @param again ask fal.ai also when the last answer is new */
    public Report of (int days, boolean again) {
        if (!PERIODS.contains(days)) {
            throw Refusal.form();
        }
        Known now = known(Math.max(days, WEEK), again);
        LocalDate today = now.today(), from = today.minusDays(days - 1);
        Map<String, Double> own = own(from, today);
        List<Use> uses = now.bill().uses() == null ? null : now.bill().uses().stream().filter(use -> !use.day().isBefore(from)).toList();
        Map<LocalDate, Double> fal = uses == null ? Map.of() : uses.stream().collect(Collectors.groupingBy(Use::day, Collectors.summingDouble(Use::usd)));
        List<Day> list = new ArrayList<>();
        for (LocalDate day = today; !day.isBefore(from); day = day.minusDays(1)) {
            list.add(new Day(day.toString(), uses == null ? null : fal.getOrDefault(day, 0.0), own.getOrDefault(day.toString(), 0.0)));
        }
        return new Report(from.toString(), today.toString(), now.bill().state(), now.bill().state() == State.no_key ? null : Date.from(now.at()), credit,
                uses == null ? null : sum(uses), list.stream().mapToDouble(Day::own).sum(), list, uses == null ? List.of() : models(uses), now.bill().cut());
    }

    private Known known (int days, boolean again) {
        Instant asked = clock.instant();
        Known now = known;
        if (!again && serves(now, days)) {
            return now;
        }
        // Only one asks at a time, and the others who came meanwhile take its answer
        one.lock();
        try {
            now = known;
            if (serves(now, days) && (!again || now.at().isAfter(asked))) {
                return now;
            }
            LocalDate today = LocalDate.now(clock);
            Bill bill = account.read(today.minusDays(days - 1), today);
            now = new Known(clock.instant(), today, days, bill);
            if (bill.credit() != null) {
                credit = credit(now);
            }
            known = now;
            return now;
        } finally {
            one.unlock();
        }
    }

    private boolean serves (Known now, int days) {
        if (now == null || !clock.instant().isBefore(now.at().plus(KEEP)) || !now.today().equals(LocalDate.now(clock))) {
            return false;
        }
        // Fewer days may fit where many were cut
        return now.bill().uses() == null || now.days() == days || now.days() > days && !now.bill().cut();
    }

    private Credit credit (Known now) {
        LocalDate from = now.today().minusDays(WEEK - 1);
        double week = now.bill().uses() == null || now.bill().cut() ? own(from, now.today()).values().stream().mapToDouble(usd -> usd).sum()
                : sum(now.bill().uses().stream().filter(use -> !use.day().isBefore(from)).toList());
        double warnBelow = Math.max(ENOUGH_USD, week / WEEK * ENOUGH_DAYS);
        return new Credit(now.bill().credit(), Date.from(now.at()), warnBelow, now.bill().credit() < warnBelow);
    }

    private static double sum (List<Use> uses) {
        return uses.stream().mapToDouble(Use::usd).sum();
    }

    /** What we counted ourselves in dollars, by day: everything that counts against the daily limit, so tests too. Both days are included. */
    public Map<String, Double> own (LocalDate from, LocalDate to) {
        Query query = Query.query(where("_id").gte(from.toString()).lte(to.toString()));
        query.fields().include("spent");
        return mongoTemplate.find(query, SpendDay.class).stream().collect(Collectors.toMap(SpendDay::getId, day -> day.getSpent() / MICROS));
    }

    /** What is counted in another unit is another row, because the two cannot be added. */
    private List<Model> models (List<Use> uses) {
        Map<String, String> names = names();
        Map<List<String>, List<Use>> all = uses.stream().collect(Collectors.groupingBy(use -> Stream.of(use.endpoint(), use.unit()).map(text -> text == null ? "" : text).toList()));
        return all.entrySet().stream().map(row -> new Model(names.getOrDefault(row.getKey().getFirst(), row.getKey().getFirst()), row.getKey().getLast(),
                        row.getValue().stream().mapToDouble(Use::quantity).sum(), sum(row.getValue())))
                .sorted(Comparator.comparingDouble(Model::usd).reversed().thenComparing(Model::name).thenComparing(Model::unit)).toList();
    }

    /** By address. More than one of our models can use the same. */
    private Map<String, String> names () {
        Query query = Query.query(where("provider").is(FalEngine.PROVIDER));
        query.fields().include("name", "endpoint", "textEndpoint");
        Map<String, Set<String>> found = new HashMap<>();
        mongoTemplate.find(query, AiModel.class).stream().filter(model -> model.getName() != null).forEach(model -> Stream.of(model.getEndpoint(), model.getTextEndpoint())
                .filter(address -> address != null && !address.isBlank()).forEach(address -> found.computeIfAbsent(address, key -> new TreeSet<>()).add(model.getName())));
        Map<String, String> names = new HashMap<>(Map.of(FalText.ENDPOINT, "Improve my words"));
        found.forEach((address, all) -> names.put(address, String.join(", ", all)));
        return names;
    }
}
