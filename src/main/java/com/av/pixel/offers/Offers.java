package com.av.pixel.offers;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Identities;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferPerson.Given;
import com.av.pixel.offers.OfferPerson.Unfinished;
import com.av.pixel.offers.OfferSettings.Pair;
import com.mongodb.client.MongoCollection;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * A lower price for people who closed Apple's window and did not buy. Only the server decides who gets one, and its end
 * never moves. Credits never depend on anything here: what was paid is given by {@code ApplePurchases}, which only tells us.
 */
@Component
@Slf4j
public class Offers {

    private static final Duration REMEMBERED = Duration.ofDays(30);
    private static final long LONGEST_AGO = Duration.ofDays(7).toSeconds();

    private final MongoTemplate mongoTemplate;
    private final Codes codes;
    private final OfferDesk desk;
    private final Steps steps;
    private final Clock clock;

    @Autowired
    public Offers (MongoTemplate mongoTemplate, Codes codes, OfferDesk desk, Steps steps) {
        this(mongoTemplate, codes, desk, steps, Clock.systemUTC());
    }

    public Offers (MongoTemplate mongoTemplate, Codes codes, OfferDesk desk, Steps steps, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.codes = codes;
        this.desk = desk;
        this.steps = steps;
        this.clock = clock;
    }

    /**
     * Somebody closed Apple's window, or the payment failed. The pack that was tapped last counts.
     *
     * @param ago seconds, by the phone, or null
     */
    public void unfinished (String userCode, String productId, Double ago) {
        OfferSettings settings = OfferSettings.now(mongoTemplate);
        if (!settings.isOn() || pair(settings, productId) == null) {
            return;
        }
        Date now = now();
        List<String> family = codes.of(userCode);
        if (!mayGet(family, before(now, days(settings)))) {
            return;
        }
        Date at = before(now, Duration.ofSeconds(Math.clamp(ago == null ? 0 : ago.longValue(), 0, LONGEST_AGO)));
        Update change = new Update().set("unfinished", new Unfinished(productId, at)).max("goneAt", after(at, REMEMBERED));
        // Not over something newer, and not when an offer was given at this very moment
        write(family.getFirst(), new Criteria().andOperator(where("unfinished.at").not().gt(at), noOfferSince(before(now, days(settings)))), change);
    }

    /** Somebody opened the app. If this person almost bought something, an offer begins now. */
    public void opened (String userCode) {
        begin(codes.of(userCode), newKey());
    }

    /**
     * Somebody who almost bought something and can get an offer now.
     *
     * @param at when that was
     */
    public record Almost (Pair pair, int credits, Date at) {
    }

    /** @param family all codes of one person @return null when nothing would begin now */
    public Almost almost (List<String> family) {
        return almost(family, OfferSettings.now(mongoTemplate), now());
    }

    private Almost almost (List<String> family, OfferSettings settings, Date now) {
        if (!settings.isOn()) {
            return null;
        }
        Unfinished last = rows(family).stream().map(OfferPerson::getUnfinished).filter(Objects::nonNull).max(Comparator.comparing(Unfinished::at)).orElse(null);
        if (last == null || last.at().after(before(now, Duration.ofHours(settings.getWait()))) || !last.at().after(before(now, REMEMBERED))) {
            return null;
        }
        Pair pair = pair(settings, last.productId());
        Integer credits = pair == null || !mayGet(family, before(now, days(settings))) ? null : desk.ready(pair);
        return credits == null ? null : new Almost(pair, credits, last.at());
    }

    /** For an offer that begins later. */
    public static String newKey () {
        return new ObjectId().toHexString();
    }

    /** @param family all codes of one person @param key from {@link #newKey} @return whether an offer began now */
    public boolean begin (List<String> family, String key) {
        OfferSettings settings = OfferSettings.now(mongoTemplate);
        // The offer begins here, before anything is looked at. So a purchase that arrives in between hides it
        Date now = now();
        Almost almost = almost(family, settings, now);
        if (almost == null) {
            return false;
        }
        Pair pair = almost.pair();
        Given offer = new Given().setKey(key).setProductId(pair.productId()).setInstead(pair.instead()).setCredits(almost.credits())
                .setDays(settings.getDays()).setFrom(now).setTo(after(now, Duration.ofHours(settings.getHours())));
        Update change = new Update().set("offer", offer).unset("unfinished").set("goneAt", after(now, days(settings)));
        if (!write(family.getFirst(), noOfferSince(before(now, days(settings))), change)) {
            return false;
        }
        forget(family);
        steps.count(Steps.OFFER_GIVEN);
        return true;
    }

    /** One step in the database. @return false when the record of this person is not like this */
    private boolean write (String person, Criteria like, Update change) {
        Query query = Query.query(new Criteria().andOperator(where("_id").is(person), like));
        try {
            mongoTemplate.upsert(query, change.setOnInsert("userCode", person), OfferPerson.class);
            return true;
        } catch (DuplicateKeyException e) {
            // It is there. Either it is not like this, or another request made it just now
            return mongoTemplate.updateFirst(query, change, OfferPerson.class).getMatchedCount() == 1;
        }
    }

    private static Criteria noOfferSince (Date moment) {
        return where("offer.from").not().gt(moment);
    }

    /** Nobody who has left or was stopped, and nobody who had an offer, bought something or deleted an account after this moment. */
    private boolean mayGet (List<String> family, Date since) {
        return codes.isOpen(family.getFirst()) && StoppedUsers.find(mongoTemplate, family) == null
                && !mongoTemplate.exists(Query.query(where("_id").in(family).and("offer.from").gt(since)), OfferPerson.class)
                && !hasBought(where("created").gt(since), family)
                && !hasLeft(family, since);
    }

    /**
     * First those who almost bought something and then those who have an offer now, each with the newest first. Not all of
     * them can get a message, so each has to be looked at again.
     *
     * @param most of each of the two
     */
    public List<String> people (int most) {
        Date now = now();
        List<String> people = new ArrayList<>(ids(where("unfinished.at").gt(before(now, REMEMBERED)), "unfinished.at", most));
        people.addAll(ids(where("offer.to").gt(now).and("offer.end").is(null).and("offer.refused").is(null), "offer.to", most));
        return people;
    }

    private List<String> ids (Criteria which, String newest, int most) {
        Query query = Query.query(which).with(Sort.by(Sort.Direction.DESC, newest, "_id")).limit(most);
        query.fields().include("_id");
        return mongoTemplate.find(query, OfferPerson.class).stream().map(OfferPerson::getId).toList();
    }

    private boolean hasLeft (List<String> family, Date since) {
        return Identities.hasLeftSince(mongoTemplate, mongoTemplate.findOne(Query.query(where("code").is(family.getFirst())), User.class), since);
    }

    /** In an old app and on Android too. */
    private boolean hasBought (Criteria when, List<String> family) {
        return mongoTemplate.exists(Query.query(when.and("userCode").in(family).and("orderType").is(OrderTypeEnum.PURCHASE_CREDIT)
                .and("status").is(OrderStatusEnum.SUCCESS)), Transactions.class);
    }

    /** @param family all codes of one person @return what the app shows now, or null */
    public Offer shown (List<String> family) {
        Given offer = running(family);
        return offer == null ? null : new Offer(offer.getKey(), offer.getProductId(), offer.getInstead(), offer.getCredits(), offer.getTo().getTime(),
                Math.max(1, (offer.getTo().getTime() - clock.millis()) / 1000), offer.getSeen() == null ? null : true, offer.getHidden() == null ? null : true);
    }

    /** @return the offer that this person has now, or null. For messages too */
    public Given running (List<String> family) {
        if (!OfferSettings.now(mongoTemplate).isOn()) {
            return null;
        }
        Date now = now();
        List<Given> all = begun(family, now).stream().map(OfferPerson::getOffer).toList();
        for (int i = 0; i < all.size(); i++) {
            Given one = all.get(i);
            if (one.getEnd() != null || one.getRefused() != null || !now.before(one.getTo())) {
                continue;
            }
            if (isAllowed(one, all.subList(0, i), family)) {
                return StoppedUsers.find(mongoTemplate, family) != null || hasBought(where("created").gte(one.getFrom()), family) ? null : one;
            }
            // Written down, because the database may delete the reason while this one would still run
            change(where("_id").in(family).and("offer.key").is(one.getKey()).and("offer.refused").is(null), Update.update("offer.refused", now));
        }
        return null;
    }

    /**
     * The same as in {@link #mayGet}, for the moment at which it was given. At that time we did not know yet that a guest and
     * an account are one person, or that this person deleted an account.
     *
     * @param earlier the offers of this person that began before this one
     */
    private boolean isAllowed (Given offer, List<Given> earlier, List<String> family) {
        Date since = before(offer.getFrom(), Duration.ofDays(offer.getDays()));
        return earlier.stream().noneMatch(one -> one.getFrom().after(since)) && !hasBought(where("created").gt(since).lt(offer.getFrom()), family)
                && !hasLeft(family, since);
    }

    /** Whether the normal pack is on the credits page, so that "instead of" is true. */
    public boolean isLive (Given offer) {
        return desk.isLive(offer.getInstead());
    }

    /** The card was on the screen, or closed on Home. What is not known, is over or belongs to somebody else changes nothing. */
    public void seen (String userCode, String id, boolean isSeen, boolean isHidden) {
        if (id == null || !isSeen && !isHidden) {
            return;
        }
        List<String> family = codes.of(userCode);
        if (mark(family, id, "seen")) {
            steps.count(Steps.OFFER_SEEN);
        }
        if (isHidden) {
            mark(family, id, "hidden");
        }
    }

    /** @return true the first time */
    private boolean mark (List<String> family, String id, String what) {
        return change(where("_id").in(family).and("offer.key").is(id).and("offer.to").gt(now()).and("offer.end").is(null).and("offer." + what).is(null),
                Update.update("offer." + what, now()));
    }

    /**
     * Somebody has the credits of this purchase, now or before. Whatever goes wrong here must not change that.
     *
     * @param purchase the number that the App Store gave it
     */
    public void bought (String userCode, String productId, String purchase) {
        List<String> family = codes.of(userCode);
        forget(family);
        Transactions paid = mongoTemplate.findOne(Query.query(where("orderId").is(purchase).and("userCode").in(family)
                .and("status").is(OrderStatusEnum.SUCCESS)), Transactions.class);
        Date at = paid == null || paid.getCreated() == null ? now() : paid.getCreated();
        List<OfferPerson> begun = begun(family, at);
        Given counted = counted(begun, productId, at);
        for (OfferPerson row : begun) {
            Given offer = row.getOffer();
            boolean isCounted = offer == counted;
            if (offer.getEnd() != null || !isCounted && !at.before(offer.getTo())) {
                continue;
            }
            String end = !isCounted ? OfferPerson.END_OTHER : offer.getProductId().equals(productId) ? OfferPerson.END_OFFER : OfferPerson.END_NORMAL;
            // Whoever wrote it counts, so a purchase that is sent twice counts once
            if (change(where("_id").is(row.getId()).and("offer.key").is(offer.getKey()).and("offer.end").is(null),
                    new Update().set("offer.end", end).set("offer.endAt", at)) && isCounted) {
                steps.count(OfferPerson.END_OFFER.equals(end) ? Steps.OFFER_BOUGHT : Steps.OFFER_NORMAL);
            }
        }
    }

    /**
     * One purchase counts for one offer. It can be one that has its end already. Then nothing is counted.
     *
     * @param begun the offers of this person that began before the purchase, the first one first
     */
    private static Given counted (List<OfferPerson> begun, String productId, Date at) {
        List<Given> same = begun.stream().map(OfferPerson::getOffer).filter(offer -> offer.getProductId().equals(productId)
                || offer.getInstead().equals(productId) && at.before(offer.getTo()) && offer.getRefused() == null).toList();
        // The one that this purchase has ended before, the one that ran, or the one that ended last
        return same.stream().filter(offer -> at.equals(offer.getEndAt()) && !OfferPerson.END_OTHER.equals(offer.getEnd())).findFirst()
                .or(() -> same.stream().filter(offer -> at.before(offer.getTo())).findFirst())
                .or(() -> same.stream().max(Comparator.comparing(Given::getTo))).orElse(null);
    }

    /** One record has one time to go, but an offer and an unfinished purchase are kept for different times. Also while it is off. */
    @Scheduled(fixedRate = 3_600_000, initialDelay = 120_000)
    public void tidy () {
        try {
            Date now = now();
            int days = OfferSettings.now(mongoTemplate).getDays();
            // Another server may have given one while the days were changed
            keepFor(mongoTemplate, days, now);
            mongoTemplate.updateMulti(Query.query(where("unfinished.at").lte(before(now, REMEMBERED))), new Update().unset("unfinished"), OfferPerson.class);
            // Not before the days that counted when it was given
            Document said = new Document("$add", List.of("$offer.from", new Document("$multiply", List.of("$offer.days", Duration.ofDays(1).toMillis()))));
            table(mongoTemplate).updateMany(new Document("offer.from", new Document("$lte", before(now, Duration.ofDays(days))))
                    .append("$expr", new Document("$lte", List.of(said, now))), new Document("$unset", new Document("offer", "")));
        } catch (RuntimeException e) {
            log.error("Old offers could not be removed: {}", e.getClass().getSimpleName());
        }
    }

    /** After a longer pause was set. What was given before is kept so long too, or the same person could get a second one. */
    static void keepFor (MongoTemplate mongoTemplate, int days, Date now) {
        Duration pause = Duration.ofDays(days);
        Document end = new Document("$add", List.of("$offer.from", pause.toMillis()));
        table(mongoTemplate).updateMany(new Document("offer.from", new Document("$gt", before(now, pause))),
                List.of(new Document("$set", new Document("goneAt", new Document("$max", List.of("$goneAt", end))))));
    }

    private void forget (List<String> family) {
        mongoTemplate.updateMulti(Query.query(where("_id").in(family).and("unfinished").exists(true)), new Update().unset("unfinished"), OfferPerson.class);
    }

    private boolean change (Criteria which, Update change) {
        return mongoTemplate.updateFirst(Query.query(which), change, OfferPerson.class).getModifiedCount() == 1;
    }

    private List<OfferPerson> rows (List<String> family) {
        return mongoTemplate.find(Query.query(where("_id").in(family)), OfferPerson.class);
    }

    /** The offers that had begun by then, the first one first. */
    private List<OfferPerson> begun (List<String> family, Date moment) {
        return rows(family).stream().filter(row -> row.getOffer() != null && !row.getOffer().getFrom().after(moment))
                .sorted(Comparator.comparing((OfferPerson row) -> row.getOffer().getFrom()).thenComparing(row -> row.getOffer().getKey())).toList();
    }

    private static MongoCollection<Document> table (MongoTemplate mongoTemplate) {
        return mongoTemplate.getCollection(mongoTemplate.getCollectionName(OfferPerson.class));
    }

    private static Pair pair (OfferSettings settings, String instead) {
        return settings.getPairs().stream().filter(pair -> pair.instead().equals(instead)).findFirst().orElse(null);
    }

    private static Duration days (OfferSettings settings) {
        return Duration.ofDays(settings.getDays());
    }

    private Date now () {
        return Date.from(clock.instant());
    }

    private static Date before (Date moment, Duration time) {
        return new Date(moment.getTime() - time.toMillis());
    }

    private static Date after (Date moment, Duration time) {
        return new Date(moment.getTime() + time.toMillis());
    }
}
