package com.av.pixel.payments;

import com.av.pixel.credits.MoneyBench.TestClock;
import com.av.pixel.offers.OfferBench;
import com.av.pixel.offers.OfferPerson;
import com.av.pixel.offers.OfferSettings;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.ApplePurchases.State;
import com.av.pixel.payments.ApplePurchases.Taken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static com.av.pixel.offers.OfferBench.BIG;
import static com.av.pixel.offers.OfferBench.BIG_OFFER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * What Apple took money for always gives its credits. Every test of normal packs runs here again with the pack of a special
 * offer while the buyer has one, and then those that are only about offers.
 */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OfferPurchasesMongoTest extends ApplePurchasesMongoTest {

    /** Purchases are written down with the time of this computer, so offers need it too */
    private final TestClock clock = new TestClock();
    private OfferBench offerBench;
    private boolean isBroken;

    @BeforeEach
    void giveAnOffer () {
        // The pair of these tests: 140 credits, as in the tests of normal packs
        bench.mongo.save(OfferBench.settings().setOn(true));
        offerBench.offers.unfinished("P1", BIG, 7200.0);
        offerBench.offers.opened("P1");
        assertNotNull(offerBench.shown("P1"));
    }

    @Override
    Offers offers () {
        pack = "cheap";
        if (isBroken) {
            Offers broken = mock(Offers.class);
            doThrow(new IllegalStateException("down")).when(broken).bought(any(), any(), any());
            return broken;
        }
        if (offerBench == null) {
            clock.move(Duration.between(clock.instant(), Instant.now().minusSeconds(60)));
            offerBench = new OfferBench(bench, clock);
        }
        return offerBench.server();
    }

    private String buy (String id, String product) {
        return bought(id).productId(product).getTransactionId();
    }

    private void isPaid (String id) {
        int before = bench.wallet.balance("P1").credits();
        assertEquals(new Taken(State.ADDED, 1050), one.take("P1", buy(id, BIG_OFFER)));
        assertEquals(new Taken(State.BEFORE, 1050), one.take("P1", id));
        assertEquals(before + 1050, bench.wallet.balance("P1").credits());
    }

    @Test
    void whileItRuns () {
        isPaid("o1");
        assertNull(offerBench.shown("P1"));
        assertEquals("offer", offerBench.row("P1").getOffer().getEnd());
        assertEquals(1, offerBench.sums().get("offer_bought"));
        isPaid("o2");
        assertEquals(1, offerBench.sums().get("offer_bought"), "the credits twice, the offer once");
    }

    @Test
    void aMinuteAfterTheEnd () {
        bench.mongo.updateFirst(new Query(),
                Update.update("offer.from", Date.from(Instant.now().minus(Duration.ofHours(48)))).set("offer.to", Date.from(Instant.now().minusSeconds(120))),
                OfferPerson.class);
        assertNull(offerBench.shown("P1"));
        isPaid("o1");
        assertEquals("offer", offerBench.row("P1").getOffer().getEnd());
    }

    @Test
    void switchedOffPairRemovedOrNeverSaved () {
        offerBench.change(Update.update("on", false));
        isPaid("o1");
        offerBench.change(new Update().set("on", true).set("pairs", List.of()));
        isPaid("o2");
        bench.mongo.dropCollection(OfferSettings.class);
        isPaid("o3");
        bench.mongo.dropCollection(PackHistory.class);
        isPaid("o4");
    }

    @Test
    void whoNeverHadAnOffer () {
        bench.user("P2", 0);
        assertEquals(new Taken(State.ADDED, 1050), one.take("P2", buy("o1", BIG_OFFER)));
        assertNull(offerBench.row("P2"));
        assertEquals(Map.of("offer_given", 1L), offerBench.sums());
    }

    /** Somebody else sends the purchase that P1 paid with the offer. */
    @Test
    void anotherAccountGetsNothingAndClosesNothing () {
        bench.user("P2", 0);
        assertEquals(State.ADDED, one.take("P2", buy("o1", BIG_OFFER)).state());
        assertEquals(new Taken(State.USED, 0), one.take("P1", "o1"));
        assertNotNull(offerBench.shown("P1"));
    }

    @Test
    void aRefundGivesNothingAndClosesNothing () {
        bought("o1").productId(BIG_OFFER).setRevocationDate(1L);
        assertEquals(new Taken(State.REFUNDED, 0), one.take("P1", "o1"));
        assertNotNull(offerBench.shown("P1"));
    }

    @Test
    void whenTheOffersFailThePurchaseDoesNot () {
        isBroken = true;
        one = server();
        isPaid("o1");
        assertEquals(new Taken(State.ADDED, 1050), one.take("P1", buy("o2", BIG_OFFER)));
    }
}
