package com.av.pixel.credits;

import com.av.pixel.accounts.Codes;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class GiftsMongoTest {

    private MoneyBench bench;
    private Gifts gifts;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        gifts = new Gifts(bench.mongo, bench.users, bench.userCredits, bench.history, bench.wallet, new Codes(bench.mongo));
        bench.user("P1", 10);
        bench.user("P2", 10);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void theSameIdTwentyTimesAtOnceGivesOnce () throws Exception {
        List<Callable<Balance>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> gifts.give("P1", "sorry-1", 500, "the video was broken"));
        }
        atOnce(calls);
        assertEquals(new Balance(510, 0), gifts.give("P1", "sorry-1", 500, "the video was broken"));
        assertEquals(1, bench.rows().size());
        Transactions row = bench.rows().getFirst();
        assertEquals(OrderTypeEnum.GIFT, row.getOrderType());
        assertEquals(List.of(10, 500, 510), List.of(row.getCreditsBefore(), row.getCreditsInvolved(), row.getCreditsAfter()));
        assertEquals(List.of("P1 +500 (gift:sorry-1): the video was broken"),
                bench.mongo.findAll(AdminLogEntry.class).stream().map(AdminLogEntry::getDetail).toList());
        assertEquals("server", bench.mongo.findAll(AdminLogEntry.class).getFirst().getWho());
    }

    @Test
    void oneIdIsForOneGift () {
        gifts.give("P1", "a", 500, "sorry");
        assertEquals("different", assertThrows(Refusal.class, () -> gifts.give("P2", "a", 500, "sorry")).getData().get("code"));
        assertEquals("different", assertThrows(Refusal.class, () -> gifts.give("P1", "a", 501, "sorry")).getData().get("code"));
        assertEquals(new Balance(10, 0), bench.wallet.balance("P2"));
        assertEquals(new Balance(510, 0), bench.wallet.balance("P1"));
    }

    @Test
    void finishesAGiftThatStoppedHalfWay () {
        bench.mongo.insert(new CreditClaim().setId("gift:a").setUserCode("P1").setCredits(500).setCreated(new Date()));
        bench.userCredits.addCreditsOnce("P1", 500, "gift:a");
        assertEquals(new Balance(510, 0), gifts.give("P1", "a", 500, "sorry"));
        assertEquals(1, bench.rows().size());
        assertEquals(1, bench.mongo.findAll(AdminLogEntry.class).size());
    }

    /** The person signed in since. The old code still stands in the messages. */
    @Test
    void theOldCodeOfAGuestGivesToTheAccount () {
        gifts.give("P2", "before", 5, "sorry");
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("P2")), Update.update("joinedTo", "P1"), User.class);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("P1")), Update.update("joined", List.of("P2")), User.class);
        bench.mongo.updateFirst(Query.query(Criteria.where("userCode").is("P2")), Update.update("movedTo", "P1").set("available", 0), UserCredit.class);
        bench.mongo.updateFirst(Query.query(Criteria.where("userCode").is("P1")), Update.update("available", 25), UserCredit.class);

        assertEquals(new Balance(125, 0), gifts.give("P2", "a", 100, "sorry"));
        assertEquals(new Balance(125, 0), gifts.give("P1", "a", 100, "sorry"), "the same gift, whichever code is used");
        assertEquals(new Balance(125, 0), gifts.give("P2", "before", 5, "sorry"), "from before the join");
        Transactions row = bench.rows().getLast();
        assertEquals(List.of("P1", 25, 100, 125), List.of(row.getUserCode(), row.getCreditsBefore(), row.getCreditsInvolved(), row.getCreditsAfter()));
        assertEquals(2, bench.rows().size());
    }

    @Test
    void refusesWhatIsNotAProperGift () {
        assertThrows(Error.class, () -> gifts.give("P1", "a", 0, "sorry"));
        assertThrows(Error.class, () -> gifts.give("P1", "a", 5001, "sorry"));
        assertThrows(Error.class, () -> gifts.give("P1", "a", null, "sorry"));
        assertThrows(Error.class, () -> gifts.give("P1", "a", 5, " "));
        assertThrows(Error.class, () -> gifts.give("P1", "a b", 5, "sorry"));
        assertThrows(Error.class, () -> gifts.give("P1", null, 5, "sorry"));
        assertEquals(404, assertThrows(Error.class, () -> gifts.give("P404", "a", 5, "sorry")).getHttpStatus().value());
        assertEquals(new Balance(10, 0), bench.wallet.balance("P1"));
        assertEquals(new Balance(5010, 0), gifts.give("P1", "a", 5000, "sorry"));
    }
}
