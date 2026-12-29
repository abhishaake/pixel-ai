package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.LiveContent;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.notices.ApplePush.Letter;
import com.av.pixel.offers.OfferPerson;
import com.av.pixel.offers.OfferPerson.Given;
import com.av.pixel.offers.OfferSettings;
import com.av.pixel.offers.Offers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * One message on the day after a special offer began, for people who said yes to offers and did not come back. It counts
 * as an idea: the same hours, the same week and the same end after three that nobody opened. See {@link Ideas}. It has its
 * own switch. Those that somebody sends from the admin page are in {@link OfferMail}, and an offer gets one of the two.
 */
@Component
public class OfferNotices {

    /** With less than this it is not worth a message */
    static final Duration SHORTEST = Duration.ofHours(1);
    /** The day after begins at most so long after the beginning, in every zone and also when the clocks change */
    private static final Duration LONGEST = Duration.ofHours(50);
    private static final int BATCH = 1000;
    private static final int IN_ONE_STEP = 25;
    static final String TITLE = "Your offer is still there", TITLE_BY_HAND = "Price drop for you";

    private final MongoTemplate mongoTemplate;
    private final Notices notices;
    private final Features features;
    private final LiveContent content;
    private final Offers offers;
    private final Ideas ideas;
    private final Devices devices;
    private final Codes codes;
    private final Outbox outbox;
    private final Clock clock;

    // How far the look at all offers is. Only the thread of NoticeWorker comes here
    private final Queue<OfferPerson> waiting = new ArrayDeque<>();
    private String last = "";
    private int left;

    @Autowired
    public OfferNotices (MongoTemplate mongoTemplate, Notices notices, Features features, LiveContent content, Offers offers, Ideas ideas, Devices devices,
                         Codes codes, Outbox outbox) {
        this(mongoTemplate, notices, features, content, offers, ideas, devices, codes, outbox, Clock.systemUTC());
    }

    OfferNotices (MongoTemplate mongoTemplate, Notices notices, Features features, LiveContent content, Offers offers, Ideas ideas, Devices devices,
                  Codes codes, Outbox outbox, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.notices = notices;
        this.features = features;
        this.content = content;
        this.offers = offers;
        this.ideas = ideas;
        this.devices = devices;
        this.codes = codes;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** Once a minute, before the ideas. */
    void begin () {
        left = 0;
        if (!mayGo(false) || !mongoTemplate.exists(Query.query(where("offers").is(true)), Device.class)) {
            waiting.clear();
            last = "";
            return;
        }
        if (waiting.isEmpty()) {
            Date now = Date.from(clock.instant());
            Criteria open = where("_id").gt(last).and("offer.from").gt(Date.from(clock.instant().minus(LONGEST))).lte(now)
                    .and("offer.to").gt(now).and("offer.seen").ne(null).and("offer.end").is(null);
            List<OfferPerson> some = mongoTemplate.find(Query.query(open).with(Sort.by("_id")).limit(BATCH), OfferPerson.class);
            last = some.size() < BATCH ? "" : some.getLast().getId();
            waiting.addAll(some);
        }
        left = Ideas.AT_ONCE;
    }

    /** One short step, so that messages about items never wait for all people. @return whether there is more to do in this minute */
    boolean goOn () {
        for (int i = 0; i < IN_ONE_STEP && left > 0 && !waiting.isEmpty(); i++) {
            if (tell(waiting.remove())) {
                left--;
            }
        }
        return left > 0 && !waiting.isEmpty();
    }

    private boolean mayGo (boolean isByHand) {
        OfferSettings settings = OfferSettings.now(mongoTemplate);
        return notices.isOn() && settings.isOn() && (isByHand || settings.isMessages()) && features.now().isIdeas() && !content.isMakingOff();
    }

    /** @return whether this person gets one now */
    private boolean tell (OfferPerson row) {
        List<String> family = codes.of(row.getId());
        Given offer = offer(family, row.getOffer().getKey());
        Device phone = offer == null ? null : phone(family);
        if (phone == null || !isNextDay(phone, offer) || ideas.hasPlan(phone) || ideas.wasHereToday(family, phone)) {
            return false;
        }
        String person = family.getFirst(), id = offer.getKey();
        // First the week begins and then the message is written. A stop in between loses it, the other way round it could come twice
        if (!ideas.beginWeek(family, OutboxRow.OFFER + ":" + id)) {
            return false;
        }
        Date now = Date.from(clock.instant());
        outbox.add(new OutboxRow().setId(OutboxRow.offer(id, person)).setUserCode(person).setKind(OutboxRow.OFFER).setIdea(id).setCreated(now).setDue(now));
        return true;
    }

    /** @return the offer with this id, or null when it may not be told now. Asked again right before it is sent */
    Given offer (List<String> family, String id) {
        Given offer = mayGo(false) && mayHear(family) ? offers.running(family) : null;
        return offer != null && offer.getKey().equals(id) && offer.getSeen() != null && isWorthIt(offer) ? offer : null;
    }

    /**
     * For a message that somebody sends from the admin page. Whoever has no offer yet gets one now, right before the message,
     * so nobody loses any of its time and none is used up without a message.
     *
     * @param id for an offer that begins now. One that began in the meantime counts too
     * @return null when there is nothing to tell this person any more
     */
    Given byHand (List<String> family, String id) {
        if (!mayGo(true) || !mayHear(family)) {
            return null;
        }
        Given offer = offers.running(family);
        if (offer == null && offers.begin(family, id)) {
            offer = offers.running(family);
        }
        return offer != null && isWorthIt(offer) ? offer : null;
    }

    /** While offers are on, but nobody can make anything or suggestions are off. That can end soon. */
    boolean isPaused () {
        return OfferSettings.now(mongoTemplate).isOn() && !mayGo(true);
    }

    private boolean mayHear (List<String> family) {
        return codes.isOpen(family.getFirst()) && StoppedUsers.find(mongoTemplate, family) == null;
    }

    /** Without the normal pack on the credits page the app does not show the offer any more. */
    private boolean isWorthIt (Given offer) {
        return !offer.getTo().toInstant().isBefore(clock.instant().plus(SHORTEST)) && offers.isLive(offer);
    }

    /** The one used last of those that said yes to offers. */
    Device phone (List<String> family) {
        return devices.living(where("userCode").in(family).and("offers").is(true)).stream().findFirst().orElse(null);
    }

    /** In the daytime of the phone, and on the day after the one on which the offer began. */
    boolean isNextDay (Device phone, Given offer) {
        if (!ideas.isDaytime(phone)) {
            return false;
        }
        ZoneId zone = ZoneId.of(phone.getZone());
        return LocalDate.ofInstant(clock.instant(), zone).equals(LocalDate.ofInstant(offer.getFrom().toInstant(), zone).plusDays(1));
    }

    /** Somebody tapped on it. @return true the first time, and only when it was sent to this person */
    public boolean opened (String userCode, String id) {
        return ideas.isOpened(codes.of(userCode), code -> OutboxRow.offer(id, code));
    }

    /** Without a price, because we do not know what the App Store asks for in this country. */
    Letter letter (OutboxRow row, Given offer, Device phone) {
        ZoneId zone = ZoneId.of(phone.getZone());
        Map<String, Object> texts = new LinkedHashMap<>();
        texts.put("title", row.isByHand() ? TITLE_BY_HAND : TITLE);
        texts.put("body", String.format(Locale.US, "%,d credits for less, until %s.", offer.getCredits(),
                when(clock.instant().atZone(zone), offer.getTo().toInstant().atZone(zone))));
        Map<String, Object> aps = new LinkedHashMap<>();
        aps.put("alert", texts);
        aps.put("sound", "default");
        aps.put("thread-id", "offers");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("aps", aps);
        body.put("kind", OutboxRow.OFFER);
        body.put("idea", row.getIdea());
        body.put("link", "page:credits");
        Duration rest = Duration.between(clock.instant(), offer.getTo().toInstant()), evening = ideas.untilEvening(phone);
        return new Letter(ApplePush.ALERT, 10, rest.compareTo(evening) < 0 ? rest : evening, UserTokenHelper.hash(row.getId()).substring(0, 32), body);
    }

    /** Such as "tomorrow, 6:17 pm". The app has the same words. */
    static String when (ZonedDateTime now, ZonedDateTime end) {
        long days = ChronoUnit.DAYS.between(now.toLocalDate(), end.toLocalDate());
        String day = days == 0 ? "today" : days == 1 ? "tomorrow" : DateTimeFormatter.ofPattern(days < 7 ? "EEEE" : "d MMMM", Locale.ENGLISH).format(end);
        int hour = end.getHour() % 12 == 0 ? 12 : end.getHour() % 12;
        String minutes = end.getMinute() == 0 ? "" : String.format(Locale.ROOT, ":%02d", end.getMinute());
        return day + ", " + hour + minutes + (end.getHour() < 12 ? " am" : " pm");
    }
}
