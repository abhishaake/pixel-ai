package com.av.pixel.credits;

import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.credits.Wallet.Held;
import com.av.pixel.credits.Wallet.Settled;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.jobs.Job;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class WalletMongoTest {

    private MoneyBench bench;
    private WalletMongo wallet;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        wallet = bench.wallet;
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void fiftyJobsAtOnceWithCreditsForThree () throws Exception {
        bench.user("P1", 3 * 240 + 239);
        List<Callable<Held>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String job = "P1:" + i;
            calls.add(() -> wallet.hold("P1", job, 240));
        }
        List<Held> answers = atOnce(calls);
        assertEquals(3, answers.stream().filter(Held.HELD::equals).count());
        assertEquals(47, answers.stream().filter(Held.TOO_FEW::equals).count());
        assertEquals(new Balance(239, 720), wallet.balance("P1"));
    }

    @Test
    void oneJobFortyTimesAtOnceIsSetAsideOnce () throws Exception {
        bench.user("P1", 1000);
        List<Callable<Held>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            calls.add(() -> wallet.hold("P1", "P1:a", 240));
        }
        assertTrue(atOnce(calls).stream().allMatch(Held.HELD::equals));
        assertEquals(new Balance(760, 240), wallet.balance("P1"));
    }

    @Test
    void takingAndReturningAtTheSameMomentCountsOnce () throws Exception {
        bench.user("P1", 100);
        int left = 100;
        for (int round = 0; round < 30; round++) {
            String job = "P1:" + round;
            if (wallet.hold("P1", job, 10) == Held.TOO_FEW) {
                break;
            }
            List<Callable<Settled>> calls = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                calls.add(() -> wallet.take("P1", job));
                calls.add(() -> wallet.giveBack("P1", job, 10));
            }
            List<Settled> answers = atOnce(calls);
            assertEquals(1, answers.stream().filter(Settled.NOW::equals).count());
            assertEquals(11, answers.stream().filter(Settled.BEFORE::equals).count());
            UserCredit now = bench.credit("P1");
            if (now.settledOf(job).how() == UserCredit.How.TAKEN) {
                left -= 10;
            }
            assertEquals(new Balance(left, 0), wallet.balance("P1"));
            assertEquals(100 - left, now.getUtilised());
        }
    }

    @Test
    void repeatsChangeNothing () {
        bench.user("P1", 300);
        assertEquals(Held.HELD, wallet.hold("P1", "P1:a", 100));
        assertEquals(Settled.NOW, wallet.take("P1", "P1:a"));
        assertEquals(Settled.BEFORE, wallet.take("P1", "P1:a"));
        assertEquals(Settled.BEFORE, wallet.giveBack("P1", "P1:a", 100));
        assertEquals(Held.SETTLED_BEFORE, wallet.hold("P1", "P1:a", 100));

        assertEquals(Held.HELD, wallet.hold("P1", "P1:b", 100));
        assertEquals(new Balance(100, 100), wallet.balance("P1"));
        assertEquals(Settled.NOW, wallet.giveBack("P1", "P1:b", 100));
        assertEquals(Settled.BEFORE, wallet.giveBack("P1", "P1:b", 100));
        assertEquals(Settled.BEFORE, wallet.take("P1", "P1:b"));
        assertEquals(new Balance(200, 0), wallet.balance("P1"));
        assertEquals(100, bench.credit("P1").getUtilised());
    }

    @Test
    void aJobThatHadTooFewCreditsMayTryAgain () {
        bench.user("P1", 50);
        assertEquals(Held.TOO_FEW, wallet.hold("P1", "P1:a", 100));
        bench.userCredits.addCreditsOnce("P1", 50, "gift:1");
        assertEquals(Held.HELD, wallet.hold("P1", "P1:a", 100));
    }

    @Test
    void nothingIsFree () {
        bench.user("P1", 50);
        assertThrows(IllegalArgumentException.class, () -> wallet.hold("P1", "P1:a", 0));
        assertThrows(IllegalArgumentException.class, () -> wallet.hold("P1", "P1:a", -5));
        assertEquals(new Balance(50, 0), wallet.balance("P1"));
    }

    @Test
    void oldAppsAndJobsCannotSpendTheSameCredits () throws Exception {
        for (int round = 0; round < 15; round++) {
            String user = bench.user("U" + round, 100);
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String job = user + ":" + i;
                calls.add(() -> wallet.hold(user, job, 60) == Held.HELD);
                calls.add(() -> debit(user, 60));
            }
            assertEquals(1, atOnce(calls).stream().filter(Boolean::booleanValue).count());
            assertEquals(40, wallet.balance(user).credits());
        }
    }

    @Test
    void oldAppsCannotTakeWhatIsSetAsideOrMissing () {
        bench.user("P1", 100);
        wallet.hold("P1", "P1:a", 60);
        Error refused = assertThrows(Error.class, () -> bench.userCredits.debitUserCredit("P1", 41, OrderTypeEnum.VIDEO_EFFECT, "SERVER", "g"));
        assertEquals(402, refused.getHttpStatus().value());
        assertEquals(List.of(), bench.rows());
        bench.userCredits.debitUserCredit("P1", 40, OrderTypeEnum.VIDEO_EFFECT, "SERVER", "g");
        assertEquals(new Balance(0, 60), wallet.balance("P1"));
    }

    @Test
    void aLostRecordReturnsThePriceOnce () throws Exception {
        bench.user("P1", 100);
        bench.job("P1:a", "video", Job.Stage.ENDING, Job.Outcome.FAILED);
        List<Callable<Settled>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> wallet.giveBack("P1", "P1:a", 240));
        }
        List<Settled> answers = atOnce(calls);
        assertEquals(1, answers.stream().filter(Settled.NOW::equals).count());
        assertEquals(new Balance(340, 0), wallet.balance("P1"));
        // The same id as addCreditsOnce would use, and no late hold can follow
        assertEquals(false, bench.userCredits.addCreditsOnce("P1", 240, "job:P1:a"));
        assertEquals(Held.SETTLED_BEFORE, wallet.hold("P1", "P1:a", 240));
    }

    @Test
    void aJobThatNeverPaidGetsNothingBack () {
        bench.user("P1", 100);
        bench.job("P1:a", "video", Job.Stage.HOLDING, null);
        bench.job("P1:b", "video", Job.Stage.ENDED, Job.Outcome.UNPAID);
        assertEquals(Settled.NOT_FOUND, wallet.giveBack("P1", "P1:a", 240));
        assertEquals(Settled.NOT_FOUND, wallet.giveBack("P1", "P1:b", 240));
        assertEquals(Settled.NOT_FOUND, wallet.take("P1", "P1:a"));
        assertEquals(new Balance(100, 0), wallet.balance("P1"));
    }

    @Test
    void whatWasTakenIsInTheHistoryOnce () {
        bench.user("P1", 300);
        bench.job("P1:a", "video", Job.Stage.ENDING, Job.Outcome.DONE);
        bench.job("P1:b", "image", Job.Stage.ENDING, Job.Outcome.DONE);
        bench.job("P1:c", "image", Job.Stage.ENDING, Job.Outcome.FAILED);
        wallet.hold("P1", "P1:a", 240);
        wallet.take("P1", "P1:a");
        wallet.take("P1", "P1:a");
        Transactions row = bench.rows().getFirst();
        assertEquals(1, bench.rows().size());
        assertEquals(List.of(300, 240, 60), List.of(row.getCreditsBefore(), row.getCreditsInvolved(), row.getCreditsAfter()));
        assertEquals(OrderTypeEnum.VIDEO_JOB, row.getOrderType());
        assertEquals("P1:a", row.getOrderId());

        // The server stopped between the credits and the row
        bench.mongo.remove(new Query(), Transactions.class);
        assertEquals(Settled.BEFORE, wallet.take("P1", "P1:a"));
        assertEquals(1, bench.rows().size());

        wallet.hold("P1", "P1:b", 10);
        wallet.take("P1", "P1:b");
        wallet.hold("P1", "P1:c", 10);
        wallet.giveBack("P1", "P1:c", 10);
        wallet.take("P1", "P1:c");
        assertEquals(List.of(OrderTypeEnum.VIDEO_JOB, OrderTypeEnum.PICTURE_JOB), bench.rows().stream().map(Transactions::getOrderType).toList());
    }

    @Test
    void remembersTheLastTwoHundred () {
        bench.user("P1", 1000);
        for (int i = 0; i < 205; i++) {
            wallet.hold("P1", "P1:" + i, 1);
            wallet.giveBack("P1", "P1:" + i, 1);
        }
        UserCredit now = bench.credit("P1");
        assertEquals(200, now.getSettled().size());
        assertEquals("P1:204", now.getSettled().getLast().job());
        assertEquals(1000, now.getAvailable());
    }

    @Test
    void guestsStartWithNothingWhoeverAsksFirst () {
        for (String code : List.of("G1", "G2", "G3")) {
            bench.users.save(new User().setCode(code).setGuest(true));
        }
        assertEquals(new Balance(0, 0), wallet.balance("G1"));
        bench.userCredits.addCreditsOnce("G2", 10, "gift:1");
        assertEquals(new Balance(10, 0), wallet.balance("G2"));
        assertEquals(Held.TOO_FEW, wallet.hold("G3", "G3:a", 1));

        bench.users.save(new User().setCode("P9"));
        assertEquals(new Balance(MoneyBench.FIRST, 0), wallet.balance("P9"));
    }

    @Test
    void anOldBalanceBelowZeroIsShownAsZero () {
        bench.user("P1", 0);
        bench.mongo.updateFirst(new Query(), Update.update("available", -30), UserCredit.class);
        assertEquals(new Balance(0, 0), wallet.balance("P1"));
        assertEquals(Held.TOO_FEW, wallet.hold("P1", "P1:a", 1));
    }

    private boolean debit (String user, int credits) {
        try {
            bench.userCredits.debitUserCredit(user, credits, OrderTypeEnum.IMAGE_GENERATION, "SERVER", "g");
            return true;
        } catch (Error e) {
            return false;
        }
    }

    /** Old records may hold null. MongoDB cannot add to that, so the job would try for ever and the user stay blocked. */
    @Test
    void emptyNumbersOfOldRecordsCountAsZero () {
        bench.user("P1", 100);
        bench.mongo.getCollection("user_credit").updateOne(new Document("userCode", "P1"), new Document("$set", new Document("utilised", null)));
        assertEquals(Held.HELD, bench.wallet.hold("P1", "P1:a", 30));
        assertEquals(Settled.NOW, bench.wallet.take("P1", "P1:a"));
        assertEquals(30, bench.credit("P1").getUtilised());
        assertEquals(new Balance(70, 0), bench.wallet.balance("P1"));

        bench.mongo.getCollection("user_credit").updateOne(new Document("userCode", "P1"), new Document("$set", new Document("available", null)));
        assertEquals(new Balance(0, 0), bench.wallet.balance("P1"));
        assertEquals(Held.TOO_FEW, bench.wallet.hold("P1", "P1:b", 1));
        assertTrue(bench.userCredits.addCreditsOnce("P1", 140, "paid-1"));
        assertEquals(new Balance(140, 0), bench.wallet.balance("P1"));
    }
}
