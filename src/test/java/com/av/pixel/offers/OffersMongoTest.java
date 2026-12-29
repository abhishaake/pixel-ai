package com.av.pixel.offers;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.Packages;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.notices.NoticeIndexes;
import com.av.pixel.offers.OfferSettings.Pair;
import com.av.pixel.payments.PackHistory;
import com.av.pixel.payments.Packs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.offers.OfferBench.BIG;
import static com.av.pixel.offers.OfferBench.BIG_OFFER;
import static com.av.pixel.offers.OfferBench.SMALL;
import static com.av.pixel.offers.OfferBench.SMALL_OFFER;
import static com.av.pixel.offers.OfferBench.TINY;
import static com.av.pixel.offers.OfferBench.pack;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** Who gets a special offer, when it ends, and what a purchase does to it. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OffersMongoTest {

    private static final Duration DAY = Duration.ofDays(1);

    private MoneyBench money;
    private MoneyBench.TestClock clock;
    private OfferBench bench;
    private Offers offers;

    /** It is 12:30 on 10 January 2027. */
    @BeforeEach
    void setUp () {
        money = new MoneyBench();
        new NoticeIndexes(money.mongo).create();
        clock = money.clock;
        bench = new OfferBench(money, clock);
        offers = bench.offers;
        bench.on();
        money.user("P1", 0);
    }

    @AfterEach
    void tearDown () {
        money.close();
    }

    private Date now () {
        return Date.from(clock.instant());
    }

    private OfferPerson.Unfinished unfinished (String user) {
        OfferPerson row = bench.row(user);
        return row == null ? null : row.getUnfinished();
    }

    // ---- The switch

    @Test
    void withoutSettingsItIsOff () {
        money.mongo.dropCollection(OfferSettings.class);
        OfferSettings now = OfferSettings.now(money.mongo);
        assertEquals(List.of(false, 1, 48, 90), List.of(now.isOn(), now.getWait(), now.getHours(), now.getDays()));
        assertEquals(List.of(new Pair(SMALL, SMALL_OFFER, null), new Pair(BIG, BIG_OFFER, null)), now.getPairs());
        assertNull(bench.give("P1", BIG));
        assertEquals(0, money.mongo.count(new Query(), OfferPerson.class));
    }

    @Test
    void switchedOffHidesItAndSwitchedOnBringsItBackWithTheSameEnd () {
        Offer offer = bench.give("P1", BIG);
        bench.change(Update.update("on", false));
        assertNull(bench.shown("P1"));
        clock.move(DAY);
        bench.change(Update.update("on", true));
        assertEquals(offer.until(), bench.shown("P1").until());
        assertEquals(DAY.toSeconds(), bench.shown("P1").left());
        clock.move(DAY);
        assertNull(bench.shown("P1"));
    }

    // ---- What was not finished

    @Test
    void onlyNormalPacksOfAPairAreRemembered () {
        for (String pack : new String[]{BIG_OFFER, SMALL_OFFER, TINY, "nobody", "", null, "x".repeat(100_000)}) {
            offers.unfinished("P1", pack, 0.0);
            assertNull(bench.row("P1"), pack);
        }
        offers.unfinished("P1", BIG, 0.0);
        assertEquals(new OfferPerson.Unfinished(BIG, now()), unfinished("P1"));
        assertEquals("P1", bench.row("P1").getUserCode());
        assertEquals(Date.from(clock.instant().plus(Duration.ofDays(30))), bench.row("P1").getGoneAt());
        assertNull(bench.row("P1").getOffer());
    }

    @Test
    void howLongAgoItWas () {
        Object[][] cases = {{null, 0}, {-5.0, 0}, {0.9, 0}, {61.0, 61}, {604_800.0, 604_800}, {604_801.0, 604_800}, {1e300, 604_800}, {Double.NaN, 0},
                {Double.POSITIVE_INFINITY, 604_800}, {Double.NEGATIVE_INFINITY, 0}};
        for (Object[] one : cases) {
            money.mongo.remove(new Query(), OfferPerson.class);
            offers.unfinished("P1", BIG, (Double) one[0]);
            assertEquals(bench.ago(Duration.ofSeconds((int) one[1])), unfinished("P1").at(), String.valueOf(one[0]));
        }
    }

    @Test
    void thePackThatWasTappedLastCounts () {
        offers.unfinished("P1", BIG, 100.0);
        offers.unfinished("P1", SMALL, 200.0);
        assertEquals(new OfferPerson.Unfinished(BIG, bench.ago(Duration.ofSeconds(100))), unfinished("P1"));
        Date gone = bench.row("P1").getGoneAt();
        offers.unfinished("P1", SMALL, 50.0);
        assertEquals(new OfferPerson.Unfinished(SMALL, bench.ago(Duration.ofSeconds(50))), unfinished("P1"));
        assertTrue(bench.row("P1").getGoneAt().after(gone));
        assertEquals(1, money.mongo.count(new Query(), OfferPerson.class));
    }

    /** With a shorter pause an old offer can still be there. It must not go earlier than it was to go. */
    @Test
    void aReportNeverMakesTheRecordGoEarlier () {
        bench.give("P1", BIG);
        Date gone = bench.row("P1").getGoneAt();
        assertEquals(Date.from(clock.instant().plus(Duration.ofDays(90))), gone);
        bench.change(Update.update("days", 30));
        clock.move(Duration.ofDays(31));
        offers.unfinished("P1", BIG, 0.0);
        assertNotNull(unfinished("P1"));
        assertEquals(gone, bench.row("P1").getGoneAt());
    }

    // ---- Who may

    @Test
    void nobodyWhoBoughtHadOneWasStoppedOrLeftInTheLast90Days () {
        for (int days : List.of(89, 91)) {
            boolean isAllowed = days == 91;
            Date at = bench.ago(Duration.ofDays(days));
            String name = "-" + days;

            money.user("buyer" + name, 0);
            bench.paid("buyer" + name, "any", at);
            money.user("had" + name, 0);
            money.mongo.insert(new OfferPerson().setId("had" + name).setUserCode("had" + name).setOffer(new OfferPerson.Given().setKey("k").setProductId("x")
                    .setInstead("y").setCredits(1).setFrom(at).setTo(at)));
            for (String user : List.of("buyer" + name, "had" + name)) {
                offers.unfinished(user, BIG, 3600.0);
                assertEquals(isAllowed, unfinished(user) != null, user);
                // Also when it was remembered before
                money.mongo.upsert(Query.query(Criteria.where("_id").is(user)), Update.update("unfinished", new OfferPerson.Unfinished(BIG, bench.ago(Duration.ofHours(2))))
                        .set("userCode", user), OfferPerson.class);
                offers.opened(user);
                assertEquals(isAllowed, bench.shown(user) != null, user);
            }
        }
        money.user("stopped", 0);
        money.mongo.save(new StoppedUser().setUserCode("stopped").setReason("x").setAt(now()));
        money.user("leaving", 0);
        money.mongo.updateFirst(Query.query(Criteria.where("code").is("leaving")), Update.update("leaving", now()), User.class);
        for (String user : List.of("stopped", "leaving", "nobody")) {
            assertNull(bench.give(user, BIG), user);
            assertNull(bench.row(user), user);
        }
    }

    @Test
    void onlyRealPurchasesCountAndRefundsChangeNothing () {
        money.mongo.insert(row(OrderTypeEnum.AD_CREDIT, OrderStatusEnum.SUCCESS));
        money.mongo.insert(row(OrderTypeEnum.GIFT, OrderStatusEnum.SUCCESS));
        money.mongo.insert(row(OrderTypeEnum.PURCHASE_CREDIT, OrderStatusEnum.ERROR));
        assertNotNull(bench.give("P1", BIG));
    }

    private Transactions row (OrderTypeEnum type, OrderStatusEnum status) {
        Transactions row = new Transactions().setUserCode("P1").setOrderType(type).setStatus(status);
        row.setCreated(now());
        return row;
    }

    @Test
    void theDaysOfTodayCount () {
        bench.paid("P1", "any", bench.ago(Duration.ofDays(40)));
        assertNull(bench.give("P1", BIG));
        bench.change(Update.update("days", 30));
        assertNotNull(bench.give("P1", BIG));
    }

    // ---- When it begins and ends

    @Test
    void notBeforeAnHourAndNotAfterAMonth () {
        offers.unfinished("P1", BIG, 0.0);
        clock.move(Duration.ofMinutes(60).minusMillis(1));
        offers.opened("P1");
        assertNull(bench.shown("P1"));
        clock.move(Duration.ofMillis(1));
        offers.opened("P1");
        assertNotNull(bench.shown("P1"));

        for (long left : new long[]{0, 1}) {
            String user = money.user("late" + left, 0);
            offers.unfinished(user, BIG, 0.0);
            clock.move(Duration.ofDays(30).minusMillis(left));
            offers.opened(user);
            assertEquals(left == 1, bench.shown(user) != null, left + " ms before");
        }
        bench.change(Update.update("wait", 5));
        money.user("P5", 0);
        offers.unfinished("P5", BIG, 4 * 3600.0);
        offers.opened("P5");
        assertNull(bench.shown("P5"));
        clock.move(Duration.ofHours(1));
        offers.opened("P5");
        assertNotNull(bench.shown("P5"));
    }

    @Test
    void theOfferIsAsTheAppNeedsItAndItsEndNeverMoves () {
        Offer offer = bench.give("P1", BIG);
        long end = clock.instant().plus(Duration.ofHours(48)).toEpochMilli();
        assertTrue(offer.id().matches("[a-z0-9]{1,40}"));
        assertEquals(new Offer(offer.id(), BIG_OFFER, BIG, 1050, end, 172_800, null, null), offer);
        assertNull(unfinished("P1"), "it is not needed any more");
        assertEquals(Date.from(clock.instant().plus(Duration.ofDays(90))), bench.row("P1").getGoneAt());

        // Settings change and everything is opened again
        bench.change(new Update().set("hours", 24).set("wait", 72).set("days", 30).set("pairs", List.of()));
        clock.move(Duration.ofHours(47));
        offers.unfinished("P1", BIG, 0.0);
        offers.opened("P1");
        assertEquals(new Offer(offer.id(), BIG_OFFER, BIG, 1050, end, 3600, null, null), bench.shown("P1"));
        clock.move(Duration.ofHours(1).minusMillis(1));
        assertEquals(1, bench.shown("P1").left(), "never 0");
        clock.move(Duration.ofMillis(1));
        assertNull(bench.shown("P1"));
        assertEquals(end, bench.row("P1").getOffer().getTo().getTime());
    }

    @Test
    void theHoursOfTheSettingsCountForNewOnes () {
        bench.change(Update.update("hours", 24));
        assertEquals(clock.instant().plus(DAY).toEpochMilli(), bench.give("P1", SMALL).until());
    }

    @Test
    void neverAgainWithin90DaysAndThenWithAnotherId () {
        Offer first = bench.give("P1", BIG);
        clock.move(Duration.ofDays(90).minusMillis(1));
        assertNull(bench.give("P1", BIG));
        assertNull(unfinished("P1"), "not even remembered");
        clock.move(Duration.ofMillis(1));
        Offer second = bench.give("P1", SMALL);
        assertEquals(SMALL_OFFER, second.productId());
        assertNotEquals(first.id(), second.id());
        assertEquals(Map.of("offer_given", 2L), bench.sums());
    }

    @Test
    void fiftyOpeningsAtOnceOnTwoServersGiveOne () throws Exception {
        Offers other = bench.server();
        for (int round = 0; round < 5; round++) {
            String user = money.user("R" + round, 0);
            if (round % 2 == 0) {
                offers.unfinished(user, BIG, 7200.0);
            } else {
                // Remembered as a guest, so the record of the account is not there yet
                money.user("G" + round, 0);
                offers.unfinished("G" + round, BIG, 7200.0);
                bench.join("G" + round, user);
            }
            List<Callable<Offer>> calls = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                Offers server = i % 2 == 0 ? offers : other;
                calls.add(() -> {
                    server.opened(user);
                    return server.shown(new Codes(money.mongo).of(user));
                });
            }
            assertEquals(1, atOnce(calls).stream().map(Offer::id).distinct().count(), "everybody sees the same one");
            assertEquals(Map.of("offer_given", round + 1L), bench.sums());
        }
    }

    // ---- Pairs that give nothing now

    @Test
    void aPairThatIsNotReadyGivesNothingButIsNotForgotten () {
        offers.unfinished("P1", BIG, 7200.0);
        List<Runnable> wrong = List.of(
                () -> when(bench.content.livePacks()).thenReturn(OfferBench.packs().stream().filter(pack -> !pack.getProductId().equals(BIG)).toList()),
                () -> when(bench.content.livePacks()).thenReturn(List.of(pack(BIG, 1050, 499))),
                () -> when(bench.content.livePacks()).thenReturn(List.of(pack(BIG, 1050, 699), pack(BIG_OFFER, 1050, 499))),
                () -> when(bench.content.livePacks()).thenReturn(List.of(pack(BIG, 1100, 699))),
                () -> bench.change(Update.update("pairs", List.of(new Pair(BIG, BIG_OFFER, null)))),
                () -> bench.change(Update.update("pairs", List.of(new Pair(SMALL, SMALL_OFFER, 149)))));
        for (Runnable one : wrong) {
            bench.on();
            one.run();
            offers.opened("P1");
            assertNull(bench.shown("P1"));
            assertNotNull(unfinished("P1"));
            when(bench.content.livePacks()).thenReturn(OfferBench.packs());
        }
        assertEquals(Map.of(), bench.sums());
        bench.on();
        offers.opened("P1");
        assertNotNull(bench.shown("P1"));
    }

    // ---- One person with several codes

    @Test
    void whatAGuestDidCountsForTheAccount () {
        for (String code : List.of("G1", "G2", "G3", "A2", "A3")) {
            money.user(code, 0);
        }
        offers.unfinished("G1", BIG, 7200.0);
        bench.join("G1", "P1");
        offers.opened("P1");
        assertEquals(BIG_OFFER, bench.shown("P1").productId());
        assertNull(unfinished("G1"));
        assertEquals("P1", bench.row("P1").getUserCode());

        bench.paid("G2", "any", bench.ago(DAY));
        bench.join("G2", "A2");
        assertNull(bench.give("A2", BIG), "the guest bought");

        Offer ofGuest = bench.give("G3", SMALL);
        bench.join("G3", "A3");
        assertEquals(ofGuest, bench.shown("A3"));
        clock.move(Duration.ofDays(50));
        assertNull(bench.give("A3", BIG), "the guest had one");
    }

    @Test
    void ofTwoOffersOnlyTheFirstIsEverShown () {
        money.user("G1", 0);
        Offer first = bench.give("G1", BIG);
        clock.move(Duration.ofHours(47));
        Offer second = bench.give("P1", SMALL);
        assertNotNull(second);
        bench.join("G1", "P1");
        assertEquals(first.id(), bench.shown("P1").id());
        clock.move(Duration.ofHours(2));
        assertNull(bench.shown("P1"), "the second one began while the first one was running");

        // Also when nothing of the first one was left: never again within 90 days
        money.user("G2", 0);
        money.user("P2", 0);
        bench.give("G2", BIG);
        clock.move(Duration.ofHours(48));
        assertNotNull(bench.give("P2", SMALL));
        bench.join("G2", "P2");
        assertNull(bench.shown("P2"));
    }

    /** The account may not have an offer. So a guest may not bring one either, whatever is asked when it is given. */
    @Test
    void aGuestBringsNoOfferThatTheAccountMayNotHave () {
        for (int days : List.of(89, 91)) {
            for (String why : List.of("offer", "bought", "left")) {
                String account = money.user(why + days, 0), guest = money.user("guest" + why + days, 0);
                Date at = bench.ago(Duration.ofDays(days));
                switch (why) {
                    case "offer" -> money.mongo.insert(new OfferPerson().setId(account).setUserCode(account).setOffer(new OfferPerson.Given().setKey("k")
                            .setProductId(BIG_OFFER).setInstead(BIG).setCredits(1050).setDays(90).setFrom(at).setTo(at)));
                    case "bought" -> bench.paid(account, "any", at);
                    default -> bench.left(account, at);
                }
                Offer offer = bench.give(guest, BIG);
                assertNotNull(offer);
                bench.join(guest, account);
                assertEquals(days == 91 ? offer : null, bench.shown(account), account);
                // The guest who becomes the account keeps its code
                if (why.equals("left")) {
                    String same = money.user("same" + days, 0);
                    offer = bench.give(same, BIG);
                    bench.left(same, at);
                    assertEquals(days == 91 ? offer : null, bench.shown(same), same);
                }
            }
        }
    }

    /** What the guest did counts for the offer of the account as well. */
    @Test
    void theAccountLosesItsOfferWhenTheGuestHadBought () {
        money.user("G1", 0);
        bench.paid("G1", "any", bench.ago(DAY));
        assertNotNull(bench.give("P1", BIG));
        bench.join("G1", "P1");
        assertNull(bench.shown("P1"));
    }

    /** The number of days when it was given counts, not the one of today. */
    @Test
    void laterSettingsNeitherHideNorBringBackAnOffer () {
        money.user("G1", 0);
        money.user("P2", 0);
        money.user("G2", 0);
        bench.change(Update.update("days", 30));
        bench.paid("P1", "any", bench.ago(Duration.ofDays(40)));
        Offer offer = bench.give("G1", BIG);
        bench.join("G1", "P1");
        bench.change(Update.update("days", 90));
        assertEquals(offer, bench.shown("P1"));

        bench.paid("P2", "any", bench.ago(Duration.ofDays(40)));
        assertNotNull(bench.give("G2", BIG));
        bench.join("G2", "P2");
        bench.change(Update.update("days", 30));
        assertNull(bench.shown("P2"));
    }

    /** The database deletes the first offer after 90 days, while the second one would still run. */
    @Test
    void anOfferThatWasRefusedStaysAway () {
        money.user("G1", 0);
        bench.give("P1", BIG);
        clock.move(Duration.ofDays(89));
        bench.give("G1", BIG);
        bench.join("G1", "P1");
        assertNull(bench.shown("P1"));
        clock.move(DAY);
        deleteWhatIsOver();
        assertNull(bench.row("P1"));
        assertNull(bench.shown("P1"));
    }

    // ---- How long it is kept

    private void deleteWhatIsOver () {
        money.mongo.remove(Query.query(Criteria.where("goneAt").lte(now())), OfferPerson.class);
    }

    @Test
    void whatWasNotFinishedGoesAfter30DaysAlsoWhenAnOldOfferStays () {
        bench.change(Update.update("days", 365));
        bench.give("P1", BIG);
        clock.move(Duration.ofDays(40));
        bench.change(Update.update("days", 30));
        offers.unfinished("P1", BIG, 0.0);
        clock.move(Duration.ofDays(30).minusMillis(1));
        offers.tidy();
        assertNotNull(unfinished("P1"));
        clock.move(Duration.ofMillis(1));
        bench.change(Update.update("on", false));
        offers.tidy();
        assertNull(unfinished("P1"));
        assertNotNull(bench.row("P1").getOffer(), "for this one 365 days were said");
    }

    /** The other way round: a new report does not keep an old offer longer. */
    @Test
    void anOldOfferGoesInTimeAlsoWhenSomethingWasNotFinished () {
        bench.give("P1", BIG);
        bench.change(Update.update("days", 30));
        clock.move(Duration.ofDays(80));
        offers.unfinished("P1", BIG, 0.0);
        clock.move(Duration.ofDays(10).minusMillis(1));
        offers.tidy();
        assertNotNull(bench.row("P1").getOffer());
        clock.move(Duration.ofMillis(1));
        offers.tidy();
        assertNull(bench.row("P1").getOffer());
        assertNotNull(unfinished("P1"));
    }

    /** Also when it was given by a server that did not know the new number yet. */
    @Test
    void theHourlyLookKeepsOffersAsLongAsTheDaysOfToday () {
        bench.change(Update.update("days", 30));
        bench.give("P1", BIG);
        bench.change(Update.update("days", 90));
        offers.tidy();
        clock.move(Duration.ofDays(31));
        offers.tidy();
        deleteWhatIsOver();
        assertNull(bench.give("P1", BIG));
        clock.move(Duration.ofDays(59));
        deleteWhatIsOver();
        assertNotNull(bench.give("P1", BIG));
    }

    // ---- When it is not shown

    @Test
    void notWhileStoppedAndNotAfterAnyPurchase () {
        bench.give("P1", BIG);
        money.mongo.save(new StoppedUser().setUserCode("P1").setReason("x").setAt(now()));
        assertNull(bench.shown("P1"));
        money.mongo.remove(new Query(), StoppedUser.class);
        assertNotNull(bench.shown("P1"));
        // Also one of an old app, which never tells us here
        bench.paid("P1", "old", now());
        assertNull(bench.shown("P1"));
    }

    @Test
    void seenAndClosed () {
        Offer offer = bench.give("P1", BIG);
        money.user("P2", 0);
        Offer other = bench.give("P2", BIG);
        offers.seen("P1", offer.id(), false, false);
        offers.seen("P1", null, true, true);
        offers.seen("P1", "nobody", true, true);
        offers.seen("P1", other.id(), true, true);
        assertEquals(List.of(offer, other), List.of(bench.shown("P1"), bench.shown("P2")));

        offers.seen("P1", offer.id(), true, false);
        Date first = bench.row("P1").getOffer().getSeen();
        assertEquals(now(), first);
        assertEquals(List.of(true, false), List.of(bench.shown("P1").seen(), Boolean.TRUE.equals(bench.shown("P1").hidden())));
        clock.move(Duration.ofMinutes(5));
        offers.seen("P1", offer.id(), true, false);
        assertEquals(first, bench.row("P1").getOffer().getSeen());
        assertEquals(1, bench.sums().get("offer_seen"));

        offers.seen("P2", other.id(), false, true);
        assertEquals(List.of(true, true), List.of(bench.shown("P2").seen(), bench.shown("P2").hidden()));
        assertEquals(2, bench.sums().get("offer_seen"));

        clock.move(Duration.ofDays(3));
        offers.seen("P1", offer.id(), true, true);
        assertNull(bench.row("P1").getOffer().getHidden(), "it is over");
    }

    // ---- Buying

    private String end (String user) {
        return bench.row(user).getOffer().getEnd();
    }

    @Test
    void whatWasBoughtEndsTheOfferAndCountsOnce () {
        Duration before = Duration.ofHours(1), after = Duration.ofHours(49);
        Object[][] cases = {{BIG_OFFER, before, "offer", "offer_bought"}, {BIG_OFFER, after, "offer", "offer_bought"}, {BIG, before, "normal", "offer_normal"},
                {TINY, before, "other", null}, {SMALL_OFFER, before, "other", null}, {BIG, after, null, null}, {TINY, after, null, null}};
        int number = 0;
        for (Object[] one : cases) {
            String user = money.user("B" + number++, 0);
            bench.give(user, BIG);
            clock.move((Duration) one[1]);
            money.mongo.dropCollection("step_sums");
            String purchase = bench.paid(user, (String) one[0], now());
            offers.bought(user, (String) one[0], purchase);
            clock.move(Duration.ofMinutes(5));
            offers.bought(user, (String) one[0], purchase);
            String what = one[0] + " after " + one[1];
            assertEquals(one[2], end(user), what);
            assertEquals(one[3] == null ? Map.of() : Map.of((String) one[3], 1L), bench.sums(), what);
            assertNull(bench.shown(user), what);
            assertEquals(one[2] != null, bench.row(user).getOffer().getEndAt() != null, what);
        }
    }

    @Test
    void theVeryEndCountsAsOver () {
        for (long before : new long[]{1, 0}) {
            String user = money.user("E" + before, 0);
            Offer offer = bench.give(user, BIG);
            offers.bought(user, BIG, bench.paid(user, BIG, new Date(offer.until() - before)));
            assertEquals(before == 1 ? "normal" : null, end(user));
        }
    }

    @Test
    void anOldPurchaseThatIsSentAgainEndsNothing () {
        String old = bench.paid("P1", BIG_OFFER, bench.ago(Duration.ofDays(100)));
        Offer offer = bench.give("P1", BIG);
        offers.bought("P1", BIG_OFFER, old);
        assertEquals(offer, bench.shown("P1"));
        assertEquals(Map.of("offer_given", 1L), bench.sums());
    }

    @Test
    void anyPurchaseForgetsWhatWasNotFinished () {
        money.user("G1", 0);
        offers.unfinished("G1", BIG, 0.0);
        bench.join("G1", "P1");
        offers.unfinished("P1", SMALL, 0.0);
        offers.bought("P1", TINY, bench.paid("P1", TINY, now()));
        assertNull(unfinished("P1"));
        assertNull(unfinished("G1"));
    }

    /** An old offer of the account, and a running one that the guest brought, both for the same pack. */
    @Test
    void onePurchaseCountsForOneOfferOnly () {
        money.user("G1", 0);
        bench.give("P1", BIG);
        clock.move(Duration.ofDays(3));
        bench.give("G1", BIG);
        bench.join("G1", "P1");
        String purchase = bench.paid("P1", BIG_OFFER, now());
        for (int i = 0; i < 2; i++) {
            offers.bought("P1", BIG_OFFER, purchase);
            clock.move(Duration.ofMinutes(5));
            assertEquals(Map.of("offer_given", 2L, "offer_bought", 1L), bench.sums());
            assertEquals("offer", end("G1"), "it ran at that time");
            assertNull(end("P1"));
        }
        // A second purchase does not look for another offer
        offers.bought("P1", BIG_OFFER, bench.paid("P1", BIG_OFFER, now()));
        assertNull(end("P1"));
        assertEquals(1, bench.sums().get("offer_bought"));
    }

    @Test
    void ofTwoThatAreOverTheLastOneCounts () {
        money.user("G1", 0);
        bench.give("P1", BIG);
        clock.move(Duration.ofDays(3));
        bench.give("G1", BIG);
        bench.join("G1", "P1");
        clock.move(Duration.ofDays(3));
        String purchase = bench.paid("P1", BIG_OFFER, now());
        offers.bought("P1", BIG_OFFER, purchase);
        offers.bought("P1", BIG_OFFER, purchase);
        assertNull(end("P1"));
        assertEquals("offer", end("G1"));
        assertEquals(1, bench.sums().get("offer_bought"));
    }

    @Test
    void ofTwoThatRunTheFirstCountsAndTheOtherIsClosed () {
        for (String pack : List.of(BIG_OFFER, BIG)) {
            String account = money.user("A" + pack, 0), guest = money.user("G" + pack, 0);
            bench.give(account, BIG);
            clock.move(Duration.ofHours(1));
            bench.give(guest, BIG);
            bench.join(guest, account);
            money.mongo.dropCollection("step_sums");
            String purchase = bench.paid(account, pack, now());
            offers.bought(account, pack, purchase);
            offers.bought(account, pack, purchase);
            boolean isOffer = pack.equals(BIG_OFFER);
            assertEquals(List.of(isOffer ? "offer" : "normal", "other"), List.of(end(account), end(guest)));
            assertEquals(Map.of(isOffer ? "offer_bought" : "offer_normal", 1L), bench.sums());
        }
    }

    /** The guest bought and then joined an account whose own offer ran at that time too. Apple sends the purchase again. */
    @Test
    void sentAgainAfterJoiningItStillCountsOnce () {
        money.user("G1", 0);
        bench.give("P1", BIG);
        clock.move(Duration.ofHours(1));
        bench.give("G1", BIG);
        String purchase = bench.paid("G1", BIG_OFFER, now());
        offers.bought("G1", BIG_OFFER, purchase);
        bench.join("G1", "P1");
        offers.bought("P1", BIG_OFFER, purchase);
        assertEquals(List.of("other", "offer"), List.of(end("P1"), end("G1")));
        assertEquals(1, bench.sums().get("offer_bought"));
    }

    /** Nobody saw this offer any more, so the normal pack was not bought instead of it. The offer pack still counts. */
    @Test
    void anOfferThatWasRefusedCountsOnlyWhenItWasBought () {
        for (String pack : List.of(BIG, BIG_OFFER)) {
            String account = money.user("A" + pack, 0), guest = money.user("G" + pack, 0);
            bench.paid(account, "any", bench.ago(DAY));
            bench.give(guest, BIG);
            bench.join(guest, account);
            assertNull(bench.shown(account));
            money.mongo.dropCollection("step_sums");
            offers.bought(account, pack, bench.paid(account, pack, now()));
            assertEquals(pack.equals(BIG) ? "other" : "offer", end(guest));
            assertEquals(pack.equals(BIG) ? Map.of() : Map.of("offer_bought", 1L), bench.sums());
        }
    }

    @Test
    void whoNeverHadOneChangesNothing () {
        offers.bought("P1", BIG_OFFER, bench.paid("P1", BIG_OFFER, now()));
        offers.bought("P1", BIG_OFFER, "a row that is missing");
        assertNull(bench.row("P1"));
        assertEquals(Map.of(), bench.sums());
    }

    @Test
    void manyPurchasesAtOnceCountOnce () throws Exception {
        bench.give("P1", BIG);
        List<Callable<Object>> calls = new ArrayList<>();
        Offers other = bench.server();
        for (int i = 0; i < 30; i++) {
            Offers server = i % 2 == 0 ? offers : other;
            String purchase = bench.paid("P1", BIG_OFFER, now());
            calls.add(() -> {
                server.bought("P1", BIG_OFFER, purchase);
                return true;
            });
        }
        atOnce(calls);
        assertEquals(1, bench.sums().get("offer_bought"));
    }

    // ---- What an offer pack gives, whatever happens

    @Test
    void theFirstOfferPacksAreAlwaysKnown () {
        Packs packs = new Packs(money.mongo);
        money.mongo.dropCollection(PackHistory.class);
        money.mongo.dropCollection(OfferSettings.class);
        assertEquals(List.of(285, 1050), List.of(packs.credits(SMALL_OFFER), packs.credits(BIG_OFFER)));
        assertNull(packs.credits(BIG));
        money.mongo.insert(new Packages().setPackageId(BIG).setCredits(1050));
        assertEquals(1050, packs.credits(BIG));
    }

    @Test
    void theyAreWrittenDownWhenTheServerStartsAlsoWhenSwitchedOff () {
        money.mongo.dropCollection(PackHistory.class);
        money.mongo.dropCollection(OfferSettings.class);
        bench.desk.keepPacks();
        bench.desk.keepPacks();
        assertEquals(2, money.mongo.count(new Query(), PackHistory.class));
        // Another pair, whose offer pack nobody has written down yet
        money.mongo.insert(new PackHistory().setId("n").setCredits(2400));
        money.mongo.save(new OfferSettings().setPairs(List.of(new Pair("n", "o", 1), new Pair("unknown", "p", 1))));
        bench.desk.keepPacks();
        Packs packs = new Packs(money.mongo);
        assertEquals(2400, packs.credits("o"));
        assertNull(packs.credits("p"));
        // Taken away again
        money.mongo.dropCollection(OfferSettings.class);
        bench.desk.keepPacks();
        assertEquals(2400, packs.credits("o"));
    }

    @Test
    void theDatabaseDeletesIt () {
        boolean[] expires = {false};
        money.mongo.getCollection("offer_people").listIndexes().forEach(index -> expires[0] |= index.containsKey("expireAfterSeconds")
                && ((Number) index.get("expireAfterSeconds")).intValue() == 0 && index.get("key").toString().contains("goneAt"));
        assertTrue(expires[0]);
        assertFalse(bench.sums().containsKey("offer_given"));
    }
}
