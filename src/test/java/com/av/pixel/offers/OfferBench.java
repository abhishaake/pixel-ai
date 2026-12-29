package com.av.pixel.offers;

import com.av.pixel.accounts.Codes;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.draft.StorePage.Pack;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferSettings.Pair;
import com.av.pixel.payments.Packs;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Special offers on a real MongoDB, with the credits page of today and both prices that the owner decided. */
public class OfferBench {

    public static final String SMALL = "pixel_v8_credits_285", SMALL_OFFER = "pixel_v8_offer_285";
    public static final String BIG = "pixel_v8_credits_1050", BIG_OFFER = "pixel_v8_offer_1050";
    public static final String TINY = "pixel_v8_credits_140";

    public final MongoTemplate mongo;
    public final Clock clock;
    public final ContentPublisher content;
    public final OfferDesk desk;
    public final Offers offers;

    public OfferBench (MoneyBench bench, Clock clock) {
        this(bench.mongo, clock, mock(ContentPublisher.class));
    }

    public OfferBench (MongoTemplate mongo, Clock clock, ContentPublisher content) {
        this.mongo = mongo;
        this.clock = clock;
        this.content = content;
        when(content.livePacks()).thenReturn(packs());
        desk = new OfferDesk(mongo, content, new Packs(mongo), new AdminLog(mongo), clock);
        offers = server();
    }

    /** Another server. They share only the database. */
    public Offers server () {
        return new Offers(mongo, new Codes(mongo), desk, new Steps(mongo, 600, clock), clock);
    }

    public static List<Pack> packs () {
        return new ArrayList<>(List.of(pack(TINY, 140, 99), pack(SMALL, 285, 199), pack(BIG, 1050, 699), pack("pixel_v8_credits_2400", 2400, 1499),
                pack("pixel_v8_credits_5200", 5200, 2999)));
    }

    public static Pack pack (String id, int credits, int cents) {
        return new Pack().setProductId(id).setCredits(credits).setUsdCents(cents);
    }

    public static OfferSettings settings () {
        return new OfferSettings().setPairs(List.of(new Pair(SMALL, SMALL_OFFER, 149), new Pair(BIG, BIG_OFFER, 499)));
    }

    public void on () {
        mongo.save(settings().setOn(true));
        desk.keepPacks();
    }

    public void change (Update change) {
        mongo.updateFirst(new Query(), change, OfferSettings.class);
    }

    public OfferPerson row (String user) {
        return mongo.findById(user, OfferPerson.class);
    }

    public Offer shown (String user) {
        return offers.shown(new Codes(mongo).of(user));
    }

    /** This person closes the window now and opens the app an hour later. */
    public Offer give (String user, String pack) {
        offers.unfinished(user, pack, 3600.0);
        offers.opened(user);
        return shown(user);
    }

    public String paid (String user, String pack, Date at) {
        String id = "paid-" + System.nanoTime();
        Transactions row = new Transactions().setUserCode(user).setOrderId(id).setPackageId(pack).setOrderType(OrderTypeEnum.PURCHASE_CREDIT)
                .setStatus(OrderStatusEnum.SUCCESS);
        row.setCreated(at);
        mongo.insert(row);
        return id;
    }

    public Date ago (Duration time) {
        return Date.from(clock.instant().minus(time));
    }

    /** What sign-in does when a guest joins an account that is already there */
    public void join (String guest, String account) {
        mongo.updateFirst(Query.query(Criteria.where("code").is(account)), new Update().addToSet("joined", guest), User.class);
        mongo.updateFirst(Query.query(Criteria.where("code").is(guest)), new Update().set("joinedTo", account), User.class);
    }

    /** Somebody signed in to this code, and had deleted another account with the same Apple ID */
    public void left (String user, Date at) {
        mongo.updateFirst(Query.query(Criteria.where("code").is(user)), new Update().set("appleSubject", "sub-" + user), User.class);
        mongo.getCollection("left_identities").insertOne(new Document("_id", UserTokenHelper.hash("APPLE:sub-" + user)).append("at", at));
    }

    /** The sums about offers and nothing else, without the day */
    public Map<String, Long> sums () {
        Map<String, Long> sums = new TreeMap<>();
        mongo.getCollection("step_sums").find().forEach(row -> sums.merge(row.getString("name"), ((Number) row.get("count")).longValue(), Long::sum));
        return sums;
    }
}
