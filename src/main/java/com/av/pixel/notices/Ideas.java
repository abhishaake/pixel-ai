package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.LiveContent;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.notices.ApplePush.Letter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Who gets an idea, and when. At most one in a week, in the daytime of the phone, not on a day on which somebody was
 * here anyway, and none any more after three that were not opened. A server that stops can lose one, never send two.
 * None leads to something that was switched off, and none goes out while nobody can make anything.
 */
@Component
public class Ideas {

    static final int FIRST_HOUR = 10;
    static final int LAST_HOUR = 19;
    static final Duration WEEK = Duration.ofDays(7);
    static final int MOST_UNOPENED = 3;
    /** People who get one in a minute */
    static final int AT_ONCE = 200;
    /** People we look at one by one in a minute, whether they get one or not */
    private static final int CLOSELY = 1000;
    /** Phones we read in a minute */
    private static final int PHONES = 20_000;
    /** People we look at one by one before messages about items have their turn */
    private static final int IN_ONE_STEP = 25;
    /** Every open hour is at least so long after midnight, also on the day the clocks change. */
    private static final Duration SINCE_MIDNIGHT = Duration.ofHours(FIRST_HOUR - 1);

    private final MongoTemplate mongoTemplate;
    private final Features features;
    private final LiveContent content;
    private final Devices devices;
    private final Codes codes;
    private final Outbox outbox;
    private final Clock clock;

    // How far the look at all people is. Only the thread of NoticeWorker comes here
    private final Queue<String> waiting = new ArrayDeque<>();
    private String last = "";
    private int phonesLeft;
    private int closelyLeft;
    private int ideasLeft;
    private boolean isAtEnd;
    private boolean isLooking;

    @Autowired
    public Ideas (MongoTemplate mongoTemplate, Features features, LiveContent content, Devices devices, Codes codes, Outbox outbox) {
        this(mongoTemplate, features, content, devices, codes, outbox, Clock.systemUTC());
    }

    Ideas (MongoTemplate mongoTemplate, Features features, LiveContent content, Devices devices, Codes codes, Outbox outbox, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.features = features;
        this.content = content;
        this.devices = devices;
        this.codes = codes;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Once a minute. From here on {@link #goOn} looks at people again, and begins where it stopped. */
    void begin () {
        finish();
        phonesLeft = PHONES;
        closelyLeft = CLOSELY;
        ideasLeft = AT_ONCE;
        isAtEnd = false;
        isLooking = true;
    }

    /** One short step, so that messages about items never wait for all people. @return whether there is more to do in this minute */
    boolean goOn () {
        if (!isLooking) {
            return false;
        }
        // Not after an error: then it goes on in the next minute
        isLooking = false;
        List<Suggestion> running = running();
        if (running.isEmpty()) {
            waiting.clear();
            last = "";
            return false;
        }
        if (waiting.isEmpty()) {
            readSome(running);
        }
        for (int i = 0; i < IN_ONE_STEP && !waiting.isEmpty(); i++) {
            if (closelyLeft == 0 || ideasLeft == 0) {
                return false;
            }
            closelyLeft--;
            if (offer(waiting.remove(), running)) {
                ideasLeft--;
            }
        }
        isLooking = !waiting.isEmpty() || !isAtEnd && phonesLeft > 0;
        return isLooking;
    }

    /** What is over does not run any more. */
    void finish () {
        mongoTemplate.updateMulti(Query.query(where("state").is(Suggestion.ON).and("to").lte(now())), Update.update("state", Suggestion.DONE), Suggestion.class);
    }

    /** The one that began first comes first. */
    private List<Suggestion> running () {
        if (!mayGo()) {
            return List.of();
        }
        return mongoTemplate.find(Query.query(runs()).with(Sort.by("from", "_id")), Suggestion.class).stream().filter(this::leadsSomewhere).toList();
    }

    /** @return null when it was stopped, is over or leads nowhere now */
    Suggestion running (String id) {
        Suggestion idea = mayGo() ? mongoTemplate.findOne(Query.query(runs().and("_id").is(id)), Suggestion.class) : null;
        return idea != null && leadsSomewhere(idea) ? idea : null;
    }

    private boolean mayGo () {
        return features.now().isIdeas() && !content.isMakingOff();
    }

    /** The effect or model can be switched off while the idea runs. It goes on by itself when that is on again. */
    private boolean leadsSomewhere (Suggestion idea) {
        return content.linkProblem(idea.getLink()) == null;
    }

    private Criteria runs () {
        return where("state").is(Suggestion.ON).and("from").lte(now()).and("to").gt(now());
    }

    /** The next phones, and who of their people perhaps gets one now. The exact look at each of them comes later. */
    private void readSome (List<Suggestion> running) {
        Criteria quiet = where("ideas").is(true).and("zone").ne(null).and("seenAt").lt(Date.from(clock.instant().minus(SINCE_MIDNIGHT)));
        List<Device> phones = devices.part(quiet, last);
        phonesLeft -= phones.size();
        isAtEnd = phones.size() < Devices.BATCH;
        last = isAtEnd ? "" : phones.getLast().getId();
        List<String> people = devices.signedIn(phones.stream().filter(phone -> isDaytime(phone) && !hasPlan(phone)).toList()).stream()
                .map(Device::getUserCode).distinct().toList();
        Map<String, String> owners = codes.owners(people);
        Map<String, List<IdeaPerson>> before = mongoTemplate.find(Query.query(where("_id").in(owners.keySet())), IdeaPerson.class).stream()
                .collect(Collectors.groupingBy(row -> owners.get(row.getId())));
        people.stream().filter(code -> next(before.getOrDefault(code, List.of()), running) != null).forEach(waiting::add);
    }

    /** @param before what this person got, also as a guest @return the idea that comes next, or null when it is too early or there is none */
    private Suggestion next (List<IdeaPerson> before, List<Suggestion> running) {
        if (isTooEarly(before)) {
            return null;
        }
        return running.stream().filter(one -> before.stream().noneMatch(row -> row.getGiven().contains(one.getId()))).findFirst().orElse(null);
    }

    /** @return whether this person gets one now */
    private boolean offer (String userCode, List<Suggestion> running) {
        List<String> family = codes.of(userCode);
        String person = family.getFirst();
        Device phone = phone(family);
        if (phone == null || !isDaytime(phone) || hasPlan(phone) || wasHereToday(family, phone) || !codes.isOpen(person)
                || StoppedUsers.find(mongoTemplate, family) != null) {
            return false;
        }
        // What somebody got as a guest counts for the account too
        List<IdeaPerson> before = mongoTemplate.find(Query.query(where("_id").in(family)), IdeaPerson.class);
        Suggestion idea = next(before, running);
        if (idea == null) {
            return false;
        }
        // First the week begins and then the message is written. A stop in between loses it, the other way round it could come twice
        if (!beginWeek(person, before, idea.getId(), clock.instant())) {
            return false;
        }
        outbox.add(new OutboxRow().setId(OutboxRow.idea(idea.getId(), person)).setUserCode(person).setKind(OutboxRow.IDEA).setIdea(idea.getId())
                .setCreated(now()).setDue(now()));
        return true;
    }

    /** For another message that counts as an idea. @return false when it is too early, or this person got this one before */
    boolean beginWeek (List<String> family, String what) {
        return beginWeek(family, what, clock.instant());
    }

    /** @param start when the message goes out, so that the week after it is a whole one */
    boolean beginWeek (List<String> family, String what, Instant start) {
        List<IdeaPerson> before = mongoTemplate.find(Query.query(where("_id").in(family)), IdeaPerson.class);
        return !isTooEarly(before) && before.stream().noneMatch(row -> row.getGiven().contains(what)) && beginWeek(family.getFirst(), before, what, start);
    }

    /** The message goes out later than was planned, so the week after it begins later too. */
    void moveWeek (List<String> family, String what, Instant start) {
        mongoTemplate.updateMulti(Query.query(where("_id").in(family).and("given").is(what)), Update.update("next", Date.from(start.plus(WEEK))), IdeaPerson.class);
    }

    /**
     * Between choosing and sending, a guest can become the same person as an account that got something in this week.
     *
     * @return whether something else comes first in the week of this message
     */
    boolean isWeekTaken (List<String> family, String what) {
        List<IdeaPerson> rows = mongoTemplate.find(Query.query(where("_id").in(family).and("next").gt(now())), IdeaPerson.class);
        Comparator<IdeaPerson> first = Comparator.comparing(IdeaPerson::getNext).thenComparing(IdeaPerson::getId);
        return rows.stream().min(first).filter(row -> !row.getGiven().contains(what)).isPresent();
    }

    /** @return false when this person got something in the last week, or has it still to come */
    boolean isWeekOver (List<String> family) {
        return mongoTemplate.find(Query.query(where("_id").in(family)), IdeaPerson.class).stream().noneMatch(row -> row.getNext() != null && row.getNext().after(now()));
    }

    /** @return those of them who got something in the last week, or have it still to come */
    Set<String> busy (Collection<String> people) {
        return mongoTemplate.find(Query.query(where("_id").in(people).and("next").gt(now())), IdeaPerson.class).stream().map(IdeaPerson::getId).collect(Collectors.toSet());
    }

    /** @return whether this person did not open the last ones, so that no more go out */
    boolean isTired (List<String> family) {
        return mongoTemplate.exists(Query.query(where("_id").in(family).and("unopened").gte(MOST_UNOPENED)), IdeaPerson.class);
    }

    /** One step, so two servers never both do it. */
    private boolean beginWeek (String person, List<IdeaPerson> before, String what, Instant start) {
        if (before.stream().noneMatch(row -> row.getId().equals(person))) {
            try {
                mongoTemplate.insert(new IdeaPerson().setId(person).setUserCode(person).setNext(new Date(0)));
            } catch (DuplicateKeyException e) {
                // Another server made it
            }
        }
        Criteria free = where("_id").is(person).and("next").lte(now()).and("unopened").lt(MOST_UNOPENED).and("given").ne(what);
        Update taken = new Update().set("next", Date.from(start.plus(WEEK))).push("given", what).set("updated", now());
        return mongoTemplate.updateFirst(Query.query(free), taken, IdeaPerson.class).getMatchedCount() == 1;
    }

    private boolean isTooEarly (List<IdeaPerson> before) {
        return before.stream().anyMatch(row -> row.getNext() != null && row.getNext().after(now()) || row.getUnopened() >= MOST_UNOPENED);
    }

    /** The one phone that gets it: the one used last of those that want ideas. */
    Device phone (List<String> family) {
        return devices.living(where("userCode").in(family).and("ideas").is(true)).stream().findFirst().orElse(null);
    }

    /** Between 10 and 20 o'clock where the phone is. */
    boolean isDaytime (Device phone) {
        if (phone.getZone() == null) {
            return false;
        }
        int hour = clock.instant().atZone(ZoneId.of(phone.getZone())).getHour();
        return hour >= FIRST_HOUR && hour <= LAST_HOUR;
    }

    /** Now, or when it is 10 o'clock there the next time. */
    Instant nextDaytime (Device phone) {
        ZonedDateTime there = clock.instant().atZone(ZoneId.of(phone.getZone()));
        if (isDaytime(phone)) {
            return there.toInstant();
        }
        return there.toLocalDate().plusDays(there.getHour() < FIRST_HOUR ? 0 : 1).atTime(FIRST_HOUR, 0).atZone(there.getZone()).toInstant();
    }

    /** The phone has a reminder of its own in the same week, before or after. */
    boolean hasPlan (Device phone) {
        return phone.getPlanned() != null && Duration.between(clock.instant(), phone.getPlanned().toInstant()).abs().compareTo(WEEK) <= 0;
    }

    boolean wasHereToday (List<String> family, Device phone) {
        ZoneId zone = ZoneId.of(phone.getZone());
        Instant midnight = clock.instant().atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        return mongoTemplate.exists(Query.query(where("userCode").in(family).and("seenAt").gte(Date.from(midnight))), Device.class);
    }

    /** Apple took it for this person. */
    void sent (OutboxRow row) {
        mongoTemplate.updateFirst(Query.query(where("_id").is(row.getUserCode())), new Update().inc("unopened", 1).set("updated", now()), IdeaPerson.class);
        if (OutboxRow.IDEA.equals(row.getKind())) {
            mongoTemplate.updateFirst(Query.query(where("_id").is(row.getIdea())), new Update().inc("sent", 1), Suggestion.class);
        }
    }

    /** Somebody tapped on it. @return true the first time, and only when it was sent to this person */
    public boolean opened (String userCode, String id) {
        if (!isOpened(codes.of(userCode), code -> OutboxRow.idea(id, code))) {
            return false;
        }
        mongoTemplate.updateFirst(Query.query(where("_id").is(id)), new Update().inc("opened", 1), Suggestion.class);
        return true;
    }

    /** @param row the id of the message for each code of this person @return true the first time */
    boolean isOpened (List<String> family, UnaryOperator<String> row) {
        Criteria mine = where("_id").in(family.stream().map(row).toList()).and("done.0").exists(true);
        if (!mongoTemplate.exists(Query.query(mine), OutboxRow.class)) {
            return false;
        }
        startAgain(mongoTemplate, family);
        return mongoTemplate.updateFirst(Query.query(mine.and("opened").is(null)), Update.update("opened", true), OutboxRow.class).getMatchedCount() == 1;
    }

    /** This person likes them again, so the unopened ones are forgotten. */
    static void startAgain (MongoTemplate mongoTemplate, Collection<String> family) {
        mongoTemplate.updateMulti(Query.query(where("_id").in(family).and("unopened").gt(0)), Update.update("unopened", 0), IdeaPerson.class);
    }

    /** How many people could get one, if they are not here on that day. Not a promise. */
    int wouldGet () {
        Set<String> people = new HashSet<>();
        devices.eachLiving(where("ideas").is(true), phone -> people.add(phone.getUserCode()));
        mongoTemplate.find(Query.query(where("unopened").gte(MOST_UNOPENED)), IdeaPerson.class).forEach(person -> people.remove(person.getId()));
        return people.size();
    }

    /** So long Apple may keep it for a phone that is off: until 20 o'clock there, because an idea must not come at night. */
    Duration untilEvening (Device phone) {
        ZonedDateTime now = clock.instant().atZone(ZoneId.of(phone.getZone()));
        return Duration.between(now, now.toLocalDate().atTime(LAST_HOUR + 1, 0).atZone(now.getZone()));
    }

    /**
     * @param row   id of the message
     * @param lasts so long Apple keeps it for a phone that is off
     */
    static Letter letter (String row, Suggestion idea, String title, Duration lasts) {
        Map<String, Object> texts = new LinkedHashMap<>();
        texts.put("title", title);
        texts.put("body", idea.getBody());
        Map<String, Object> aps = new LinkedHashMap<>();
        aps.put("alert", texts);
        aps.put("sound", "default");
        aps.put("thread-id", "ideas");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("aps", aps);
        body.put("kind", OutboxRow.IDEA);
        body.put("idea", idea.getId());
        body.put("link", idea.getLink());
        return new Letter(ApplePush.ALERT, 10, lasts, UserTokenHelper.hash(row).substring(0, 32), body);
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
