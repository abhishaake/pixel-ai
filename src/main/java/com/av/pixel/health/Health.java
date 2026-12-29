package com.av.pixel.health;

import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserCredit.Hold;
import com.av.pixel.help.HelpRequest;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.NoticeDesk;
import com.av.pixel.numbers.FalBill;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.numbers.Numbers.Came;
import com.av.pixel.numbers.Numbers.People;
import com.av.pixel.numbers.Numbers.Told;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** How the 8.0 app is doing. Only items of real people: tests of the admin page are left out, except in what the AI costs. */
@Component
public class Health {

    /** The page asks again and again. Counting is not free, so one answer serves everybody for this time. */
    static final Duration KEEP = Duration.ofSeconds(30);
    /** By then every item has ended, see JobSteps. One that has not is stuck. */
    private static final Duration LONGEST_JOB = Duration.ofMinutes(30);
    /** Many more rows are read for these, and they move slowly */
    static final Duration KEEP_PEOPLE = Duration.ofMinutes(10);
    private static final int DAYS = 7;
    private static final int PEOPLE_DAYS = 30;
    static final int MOST = 20_000;
    private static final int REASONS = 50;
    private static final String CONSENT_WARNING = "Apple wants apps to ask before photos go to an outside AI company (rule 5.1.2). Without the sheet the app can be "
            + "refused or removed. The sheet is also where people confirm that they are 18 and that everyone in the photo agreed.";

    private final MongoTemplate mongoTemplate;
    private final ContentPublisher publisher;
    private final Notes notes;
    private final NoticeDesk desk;
    private final Numbers numbers;
    private final FalBill bill;
    private final double limitUsd;
    private final Clock clock;
    private volatile Counted counted;
    private volatile Coming coming;

    @Autowired
    public Health (MongoTemplate mongoTemplate, ContentPublisher publisher, Notes notes, NoticeDesk desk, Numbers numbers, FalBill bill,
                   @Value("${jobs.daily-limit-usd:20}") BigDecimal limitUsd) {
        this(mongoTemplate, publisher, notes, desk, numbers, bill, limitUsd, Clock.systemUTC());
    }

    Health (MongoTemplate mongoTemplate, ContentPublisher publisher, Notes notes, NoticeDesk desk, Numbers numbers, FalBill bill, BigDecimal limitUsd, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.publisher = publisher;
        this.notes = notes;
        this.desk = desk;
        this.numbers = numbers;
        this.bill = bill;
        this.limitUsd = limitUsd.doubleValue();
        this.clock = clock;
    }

    /** @param share how many of 100 were made, null when nothing ended */
    public record Total (int made, int failed, int refused, Integer share) {
    }

    public record Sum (int made, int failed, int refused) {
    }

    /** @param code of the AI company or our own */
    public record Reason (String code, int day, int week) {
    }

    /**
     * @param id    of an effect, or model:ID for somebody's own ideas
     * @param usual seconds that half of them needed at most, null when nothing was made
     */
    public record EffectHealth (String id, String title, Sum day, Sum week, Long usual) {
    }

    public record DayCost (String day, double usd) {
    }

    public record Cost (double limitUsd, List<DayCost> days) {
    }

    public record Held (int credits, int people) {
    }

    /**
     * The page draws every switch that is in the list, so a new one needs no change there.
     *
     * @param warning said when somebody wants to switch it off, or null
     */
    public record Switch (String id, String label, String line, String warning, boolean on) {

        Switch (String id, String label, String line, boolean on) {
            this(id, label, line, null, on);
        }
    }

    /** More to show, for parts that come later. Each row has cells. */
    public record Extra (String title, List<List<String>> rows) {
    }

    /**
     * @param running  items that are being made
     * @param waiting  accepted, but nothing was sent to the AI company yet
     * @param late     not finished after 30 minutes. They are in one of the other two as well
     * @param credit   left at fal.ai, as the page fal.ai read it last. Null until somebody opened that page
     * @param messages of users that nobody has answered
     */
    public record Report (Date at, long running, long waiting, long late, Total day, Total week, List<Reason> reasons, List<EffectHealth> effects,
                          Cost cost, FalBill.Credit credit, Held held, long messages, List<Notes.View> notes, List<Switch> switches, List<String> offEffects,
                          List<String> offModels, List<Extra> extra) {
    }

    private record Counted (Instant at, long running, long waiting, long late, Total day, Total week, List<Reason> reasons, List<EffectHealth> effects,
                            Cost cost, Held held) {
    }

    private record Coming (Instant at, List<Extra> tables) {
    }

    /** Switches, notes and messages are always fresh, because the owner has just pressed a button there. */
    public Report read () {
        Counted now = counted();
        ContentState state = publisher.state();
        long messages = mongoTemplate.count(Query.query(Criteria.where("state").is(HelpRequest.State.open)), HelpRequest.class);
        return new Report(Date.from(now.at()), now.running(), now.waiting(), now.late(), now.day(), now.week(), now.reasons(), now.effects(), now.cost(),
                bill.credit(), now.held(), messages, notes.open(), switches(state), state.getOffEffects(), state.getOffModels(), people());
    }

    /** @return all switches afterwards */
    public List<Switch> turn (String id, boolean on) {
        if (NoticeDesk.WEEKLY.equals(id) || NoticeDesk.FRIEND.equals(id)) {
            desk.turn(id, on);
            return switches(publisher.state());
        }
        return switches(publisher.turn(id, on));
    }

    private List<Switch> switches (ContentState state) {
        NoticeDesk.Shown more = desk.features();
        return List.of(
                new Switch("making", "Making new pictures and videos", "When off, the app says: please try again later. What runs now is finished. "
                        + "Older versions of the app are not touched.", !state.isOffMaking()),
                new Switch("free", "The free picture", "When off, nobody gets the first picture for free.", !state.isOffFree()),
                new Switch("ads", "Ads", "When off, the app shows no ads for credits. A phone notices it when it looks for news.", !state.isOffAds()),
                new Switch("consent", "The OK sheet before the first photo", "When on, people agree once before something is made. When off, nobody sees it, also not the first time. "
                        + "Who said stop in Account is still asked.", CONSENT_WARNING, !state.isOffConsent()),
                new Switch(NoticeDesk.WEEKLY, "A free picture each week", "For people with an account who never bought anything and made nothing for 7 days. "
                        + "When the free picture is off, this one is off too.", more.weekly()),
                new Switch(NoticeDesk.FRIEND, "Bring a friend", "When off, the app does not show it. Friends who came before still get their credits.", more.friend()));
    }

    /** How many people come back and hear from us. The page draws these tables as they are. */
    private List<Extra> people () {
        Coming known = coming;
        if (known != null && clock.instant().isBefore(known.at().plus(KEEP_PEOPLE))) {
            return known.tables();
        }
        synchronized (numbers) {
            if (coming == known) {
                coming = new Coming(clock.instant(), tables(numbers.of(PEOPLE_DAYS)));
            }
            return coming.tables();
        }
    }

    private static List<Extra> tables (Numbers.Report report) {
        People people = report.people();
        Told told = report.messages();
        return List.of(
                new Extra("Coming back", List.of(back("After 1 day", report.back().day1()), back("After 7 days", report.back().day7()),
                        back("After 30 days", report.back().day30()))),
                new Extra("People in " + PEOPLE_DAYS + " days", List.of(row("Opened the app", people.open()), row("Made something", people.made()),
                        row("Made a second one", people.madeSecond()), row("Saved", people.saved()), row("Shared", people.shared()),
                        row("Looked at the credits", people.credits()), row("Bought", people.bought()))),
                new Extra("Messages to phones", List.of(row("Phones that allow messages", told.phones()), row("Want to hear when an item is ready", told.work()),
                        row("Want ideas", told.ideas()), row("Sent in " + PEOPLE_DAYS + " days", told.sent()), row("Opened in " + PEOPLE_DAYS + " days", told.opened()))));
    }

    /** Whoever was here first only a few days ago could not come back yet. */
    private static List<String> back (String when, Came came) {
        return came.of() == 0 ? List.of(when, "not yet", "") : List.of(when, Math.round(100.0 * came.came() / came.of()) + "%", came.came() + " of " + came.of());
    }

    private static List<String> row (String name, long count) {
        return List.of(name, String.valueOf(count));
    }

    private Counted counted () {
        Counted known = counted;
        if (known != null && clock.instant().isBefore(known.at().plus(KEEP))) {
            return known;
        }
        // Only one counts, and the others who came meanwhile take its answer
        synchronized (this) {
            if (counted == known) {
                counted = count();
            }
            return counted;
        }
    }

    private Counted count () {
        Instant now = clock.instant();
        Query query = Query.query(Criteria.where("ended").gt(Date.from(now.minus(Duration.ofDays(DAYS)))))
                .with(Sort.by(Sort.Direction.DESC, "ended")).limit(MOST);
        query.fields().include("userCode", "effect", "model", "outcome", "reason", "attempts.code", "created", "ended");
        List<Job> week = mongoTemplate.find(query, Job.class).stream()
                .filter(job -> !EffectTests.USER.equals(job.getUserCode()) && job.getOutcome() != null && job.getOutcome() != Outcome.UNPAID).toList();
        Date yesterday = Date.from(now.minus(Duration.ofDays(1)));
        List<Job> day = week.stream().filter(job -> job.getEnded().after(yesterday)).toList();
        long active = mongoTemplate.count(Query.query(active()), Job.class);
        long waiting = mongoTemplate.count(Query.query(active().and("stage").in(Stage.HOLDING, Stage.READY).and("attempts.0").exists(false)), Job.class);
        long late = mongoTemplate.count(Query.query(active().and("created").lt(Date.from(now.minus(LONGEST_JOB)))), Job.class);
        return new Counted(now, active - waiting, waiting, late, total(day), total(week), reasons(day, week), effects(day, week), cost(now), held());
    }

    private static Criteria active () {
        return Criteria.where("active").is(true).and("userCode").ne(EffectTests.USER);
    }

    private static int number (Collection<Job> jobs, Outcome outcome) {
        return (int) jobs.stream().filter(job -> job.getOutcome() == outcome).count();
    }

    private static Total total (Collection<Job> jobs) {
        Sum sum = sum(jobs);
        return new Total(sum.made(), sum.failed(), sum.refused(), jobs.isEmpty() ? null : (int) Math.round(100.0 * sum.made() / jobs.size()));
    }

    private static Sum sum (Collection<Job> jobs) {
        return new Sum(number(jobs, Outcome.DONE), number(jobs, Outcome.FAILED), number(jobs, Outcome.REFUSED));
    }

    private static List<Reason> reasons (List<Job> day, List<Job> week) {
        Map<String, Integer> today = codes(day);
        return codes(week).entrySet().stream().map(one -> new Reason(one.getKey(), today.getOrDefault(one.getKey(), 0), one.getValue()))
                .sorted(Comparator.comparingInt(Reason::week).reversed().thenComparing(Reason::code)).limit(REASONS).toList();
    }

    private static Map<String, Integer> codes (List<Job> jobs) {
        Map<String, Integer> codes = new HashMap<>();
        jobs.stream().filter(job -> job.getOutcome() != Outcome.DONE).map(Job::whyNot).forEach(code -> codes.merge(code == null ? "unknown" : code, 1, Integer::sum));
        return codes;
    }

    /** Those with the most items first. */
    private List<EffectHealth> effects (List<Job> day, List<Job> week) {
        Map<String, List<Job>> today = day.stream().collect(Collectors.groupingBy(Job::what));
        Map<String, List<Job>> all = week.stream().collect(Collectors.groupingBy(Job::what));
        Map<String, String> titles = titles();
        return all.entrySet().stream().sorted(Comparator.<Map.Entry<String, List<Job>>>comparingInt(one -> one.getValue().size()).reversed().thenComparing(Map.Entry::getKey))
                .map(one -> new EffectHealth(one.getKey(), titles.getOrDefault(one.getKey(), one.getKey()), sum(today.getOrDefault(one.getKey(), List.of())),
                        sum(one.getValue()), usual(one.getValue()))).toList();
    }

    private Map<String, String> titles () {
        Map<String, String> titles = new HashMap<>();
        Query effects = new Query(), models = new Query();
        effects.fields().include("title");
        models.fields().include("name");
        mongoTemplate.find(effects, Effect.class).stream().filter(effect -> effect.getTitle() != null).forEach(effect -> titles.put(effect.getId(), effect.getTitle()));
        mongoTemplate.find(models, AiModel.class).forEach(model -> titles.put("model:" + model.getId(), "Own idea, " + model.getName()));
        return titles;
    }

    private static Long usual (List<Job> jobs) {
        List<Long> seconds = jobs.stream().filter(job -> job.getOutcome() == Outcome.DONE)
                .map(job -> (job.getEnded().getTime() - job.getCreated().getTime()) / 1000).sorted().toList();
        return seconds.isEmpty() ? null : seconds.get(seconds.size() / 2);
    }

    /** Everything that counts against the daily limit, so tests too. */
    private Cost cost (Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        List<String> days = IntStream.range(0, DAYS).mapToObj(back -> today.minusDays(back).toString()).toList();
        Map<String, Double> spent = bill.own(today.minusDays(DAYS - 1), today);
        return new Cost(limitUsd, days.stream().map(day -> new DayCost(day, spent.getOrDefault(day, 0.0))).toList());
    }

    private Held held () {
        Query query = Query.query(Criteria.where("holds.at").exists(true).and("deleted").is(false).and("userCode").ne(EffectTests.USER));
        query.fields().include("holds");
        List<List<Hold>> holds = new ArrayList<>();
        mongoTemplate.find(query, UserCredit.class).forEach(credit -> holds.add(credit.getHolds()));
        return new Held(holds.stream().flatMap(List::stream).mapToInt(Hold::credits).sum(), holds.size());
    }
}
