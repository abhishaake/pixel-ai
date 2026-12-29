package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.LiveContent;
import com.av.pixel.notices.Edits.Problem;
import com.av.pixel.offers.OfferPerson.Given;
import com.av.pixel.offers.OfferSettings;
import com.av.pixel.offers.Offers;
import com.av.pixel.offers.Offers.Almost;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Messages about a lower price that somebody sends from the admin page. Whoever almost bought something and has no offer
 * yet gets one when it goes out, see {@link OfferNotices#byHand}. What we promise in the app counts here too: only with a yes to offers, one in a week, and none at
 * night. At night it waits until 10 o'clock there. For each offer there is one message, also when they go out by themselves.
 */
@Component
@Slf4j
public class OfferMail {

    /** Who can get one: on the page, and in one go */
    static final int MOST = 50;
    /** Who cannot, on the page */
    static final int MOST_OTHERS = 20;
    private static final int CLOSELY = 300;
    private static final int ROWS = 5000;
    /** It must still be worth it when it goes out a little later */
    private static final Duration SHORTEST = OfferNotices.SHORTEST.plusMinutes(10);

    /** Can be sent: now, or in the morning */
    static final String READY = "ready", NIGHT = "night";
    /** Was sent before: it waits, Apple took it, it was tapped, or it did not go out */
    static final String WAITING = "waiting", SENT = "sent", OPENED = "opened", FAILED = "failed";
    /** Cannot be sent: something else in the same week, three that were not opened, or the offer ends too soon */
    static final String WEEK = "week", TIRED = "tired", ENDS = "ends";

    private final MongoTemplate mongoTemplate;
    private final Notices notices;
    private final Features features;
    private final LiveContent content;
    private final Offers offers;
    private final OfferNotices offerNotices;
    private final Ideas ideas;
    private final Devices devices;
    private final Codes codes;
    private final Outbox outbox;
    private final AdminLog adminLog;
    private final Clock clock;

    @Autowired
    public OfferMail (MongoTemplate mongoTemplate, Notices notices, Features features, LiveContent content, Offers offers, OfferNotices offerNotices, Ideas ideas,
                      Devices devices, Codes codes, Outbox outbox, AdminLog adminLog) {
        this(mongoTemplate, notices, features, content, offers, offerNotices, ideas, devices, codes, outbox, adminLog, Clock.systemUTC());
    }

    OfferMail (MongoTemplate mongoTemplate, Notices notices, Features features, LiveContent content, Offers offers, OfferNotices offerNotices, Ideas ideas,
               Devices devices, Codes codes, Outbox outbox, AdminLog adminLog, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.notices = notices;
        this.features = features;
        this.content = content;
        this.offers = offers;
        this.offerNotices = offerNotices;
        this.ideas = ideas;
        this.devices = devices;
        this.codes = codes;
        this.outbox = outbox;
        this.adminLog = adminLog;
        this.clock = clock;
    }

    /**
     * @param almost when this person almost bought it, null when there is an offer already
     * @param until  the end of the offer, null when it begins with the message
     * @param due    when it goes out, null when that is now or never
     */
    public record Person (String code, String instead, int credits, Long almost, Long until, String state, Long due) {
    }

    /**
     * @param problem why nobody can get one now: off, push, ideas or making, or null
     * @param people  first those who can get one
     * @param more    not everybody stands here
     * @param others  people who almost bought or have an offer, but did not say yes to messages about offers. Some may have bought since
     * @param sent    after sending: how many go out now, or null
     * @param later   after sending: how many wait for the morning, or null
     */
    public record View (String problem, List<Person> people, boolean more, int others, Integer sent, Integer later) {
    }

    /** One person as it is now. One of offer and almost is null. */
    private record Look (List<String> family, Given offer, Almost almost, String state, Instant due) {
    }

    public View view () {
        return view(null, null);
    }

    private View view (Integer sent, Integer later) {
        Set<String> phones = new HashSet<>();
        devices.eachLiving(where("offers").is(true), phone -> phones.add(phone.getUserCode()));
        Map<String, String> owners = codes.owners(phones);
        List<String> all = offers.people(ROWS);
        Set<String> reached = new LinkedHashSet<>(), others = new HashSet<>();
        for (String code : all) {
            String owner = owners.get(code);
            if (owner == null) {
                others.add(code);
            } else {
                reached.add(owner);
            }
        }
        // Those who had something in this week come last, or they would take the places of the others
        Set<String> busy = ideas.busy(reached);
        List<String> order = Stream.concat(reached.stream().filter(code -> !busy.contains(code)), reached.stream().filter(busy::contains)).toList();
        List<Person> able = new ArrayList<>(), unable = new ArrayList<>();
        boolean isMore = all.size() >= ROWS;
        int looks = 0;
        for (String code : order) {
            if (looks++ == CLOSELY || able.size() == MOST && unable.size() == MOST_OTHERS) {
                isMore = true;
                break;
            }
            Look look = look(code);
            if (look == null) {
                continue;
            }
            List<Person> list = canGet(look) ? able : unable;
            if (list.size() == (list == able ? MOST : MOST_OTHERS)) {
                isMore = true;
            } else {
                list.add(person(look));
            }
        }
        able.addAll(unable);
        return new View(problem(), able, isMore, others.size(), sent, later);
    }

    private static boolean canGet (Look look) {
        return READY.equals(look.state()) || NIGHT.equals(look.state());
    }

    private static Person person (Look look) {
        Given offer = look.offer();
        Almost almost = look.almost();
        Long due = look.due() == null ? null : look.due().toEpochMilli();
        String code = look.family().getFirst();
        return offer == null ? new Person(code, almost.pair().instead(), almost.credits(), almost.at().getTime(), null, look.state(), due)
                : new Person(code, offer.getInstead(), offer.getCredits(), null, offer.getTo().getTime(), look.state(), due);
    }

    /** To each of these people who can still get it. Whoever got one in the meantime gets no second one. */
    public View send (List<String> wanted) {
        Set<String> people = new LinkedHashSet<>(wanted == null ? List.of() : wanted);
        people.remove(null);
        if (people.isEmpty() || people.size() > MOST) {
            Edits.check(List.of(new Problem("codes", "It must be 1 to " + MOST + " people")));
        }
        int sent = 0, later = 0;
        if (problem() == null) {
            for (String code : people) {
                String how = send(code);
                sent += READY.equals(how) ? 1 : 0;
                later += NIGHT.equals(how) ? 1 : 0;
            }
        }
        if (sent + later > 0) {
            adminLog.write("send offer messages", sent + " now, " + later + " in the morning");
        }
        return view(sent, later);
    }

    /** @return {@link #READY} or {@link #NIGHT} when it goes out, or null. One person that fails does not stop the others */
    private String send (String code) {
        try {
            Look look = look(code);
            if (look == null || !canGet(look)) {
                return null;
            }
            List<String> family = look.family();
            String key = look.offer() == null ? Offers.newKey() : look.offer().getKey();
            Instant due = look.due() == null ? clock.instant() : look.due();
            // First the week begins and then the message is written. A stop in between loses it, the other way round it could come twice
            if (!ideas.beginWeek(family, OutboxRow.OFFER + ":" + key, due)) {
                return null;
            }
            String person = family.getFirst();
            // Its hour, after which it is too late, begins when it is due
            outbox.add(new OutboxRow().setId(OutboxRow.offer(key, person)).setUserCode(person).setKind(OutboxRow.OFFER).setIdea(key)
                    .setByHand(true).setCreated(Date.from(due)).setDue(Date.from(due)));
            return look.state();
        } catch (RuntimeException e) {
            log.error("A message about an offer could not be written: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private String problem () {
        return !OfferSettings.now(mongoTemplate).isOn() ? "off" : !notices.isOn() ? "push" : !features.now().isIdeas() ? "ideas" : content.isMakingOff() ? "making" : null;
    }

    /** @return null when there is nothing to tell this person, or no phone to tell it to */
    private Look look (String code) {
        List<String> family = codes.of(code);
        Device phone = offerNotices.phone(family);
        if (phone == null || phone.getZone() == null || !codes.isOpen(family.getFirst()) || StoppedUsers.find(mongoTemplate, family) != null) {
            return null;
        }
        Given offer = offers.running(family);
        Almost almost = offer == null ? offers.almost(family) : null;
        if (offer == null ? almost == null : !offers.isLive(offer)) {
            return null;
        }
        OutboxRow row = row(family, offer);
        if (row == null) {
            return look(family, phone, offer, almost);
        }
        boolean isWaiting = OutboxRow.WAITING.equals(row.getState());
        String state = isWaiting ? WAITING : !OutboxRow.SENT.equals(row.getState()) ? FAILED : Boolean.TRUE.equals(row.getOpened()) ? OPENED : SENT;
        return new Look(family, offer, almost, state, isWaiting && row.getDue().toInstant().isAfter(clock.instant()) ? row.getDue().toInstant() : null);
    }

    /** @return the message about this offer, or one that still waits and will be about it, or null */
    private OutboxRow row (List<String> family, Given offer) {
        Criteria waits = where("userCode").in(family).and("kind").is(OutboxRow.OFFER).and("state").is(OutboxRow.WAITING);
        Criteria mine = offer == null ? waits
                : new Criteria().orOperator(waits, where("_id").in(family.stream().map(one -> OutboxRow.offer(offer.getKey(), one)).toList()));
        return mongoTemplate.findOne(Query.query(mine), OutboxRow.class);
    }

    private Look look (List<String> family, Device phone, Given offer, Almost almost) {
        Instant due = ideas.nextDaytime(phone);
        boolean isNow = !due.isAfter(clock.instant());
        String state = ideas.isTired(family) ? TIRED : !ideas.isWeekOver(family) || ideas.hasPlan(phone) ? WEEK
                : offer != null && offer.getTo().toInstant().isBefore(due.plus(SHORTEST)) ? ENDS : isNow ? READY : NIGHT;
        return new Look(family, offer, almost, state, NIGHT.equals(state) ? due : null);
    }
}
