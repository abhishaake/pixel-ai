package com.av.pixel.payments;

import com.av.pixel.accounts.Codes;
import com.av.pixel.cache.RLock;
import com.av.pixel.config.SignInIndexes;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.payments.CreditGrantService.Grant;
import com.av.pixel.payments.CreditGrantService.Outcome;
import com.av.pixel.payments.CreditGrantService.Result;
import com.av.pixel.payments.CreditGrantService.Source;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.impl.TransactionServiceImpl;
import com.av.pixel.service.impl.UserCreditServiceImpl;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Needs a real MongoDB, because the promise "never twice" is kept by the database. Example:
 * TEST_MONGO_URI=mongodb://localhost:27027 mvn test
 */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class CreditGrantServiceMongoTest {

    private MongoClient client;
    private MongoTemplate mongo;
    private CreditGrantService serverOne;
    private CreditGrantService serverTwo;
    private UserCreditServiceImpl wallet;

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        MongoRepositoryFactory repositories = new MongoRepositoryFactory(mongo);
        TransactionRepository transactions = repositories.getRepository(TransactionRepository.class);
        TransactionServiceImpl history = new TransactionServiceImpl(transactions);
        UserCreditHelper helper = mock(UserCreditHelper.class);
        when(helper.getDefaultUserCredit()).thenReturn(5);
        wallet = new UserCreditServiceImpl(repositories.getRepository(UserCreditRepository.class), mongo, helper, history,
                mock(SesEmailService.class));
        // Two servers share only the database, not the lock in memory
        serverOne = new CreditGrantService(mongo, transactions, wallet, new RLock(), new Codes(mongo));
        serverTwo = new CreditGrantService(mongo, transactions, wallet, new RLock(), new Codes(mongo));
        new SignInIndexes(mongo).create();
        wallet.createNewUserCredit("P1");
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    @Test
    void paysOnceAndRemembersWho () {
        assertEquals(new Result(Outcome.GRANTED, 290, 285), serverOne.grant(grant("P1", "t1")));
        assertEquals(new Result(Outcome.ALREADY_GRANTED, 290, 285), serverTwo.grant(grant("P1", "t1")));
        assertEquals(new Result(Outcome.USED_BY_ANOTHER_ACCOUNT, null, 0), serverOne.grant(grant("P2", "t1")));
        Transactions record = mongo.findAll(Transactions.class).getFirst();
        assertEquals(List.of(5, 285, 290), List.of(record.getCreditsBefore(), record.getCreditsInvolved(), record.getCreditsAfter()));
        assertEquals(1, mongo.findAll(Transactions.class).size());
    }

    @Test
    void sameRequestFortyTimesAtOnceOnTwoServersPaysOnce () throws Exception {
        List<Callable<Result>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            CreditGrantService server = i % 2 == 0 ? serverOne : serverTwo;
            calls.add(() -> server.grant(grant("P1", "t1")));
        }
        assertEquals(1, run(calls).stream().filter(r -> r.outcome() == Outcome.GRANTED).count());
        assertEquals(290, balance());
        assertEquals(1, mongo.findAll(Transactions.class).size());
    }

    @Test
    void aNewUserGetsOneBalanceEvenWithManyRequestsAtOnce () throws Exception {
        for (int round = 0; round < 25; round++) {
            String user = "N" + round;
            List<Callable<Result>> calls = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                calls.add(() -> {
                    wallet.createNewUserCredit(user);
                    return null;
                });
            }
            run(calls);
        }
        assertEquals(1 + 25, mongo.findAll(UserCredit.class).size());
    }

    @Test
    void purchasesAndSpendingAtTheSameTimeLoseNothing () throws Exception {
        // Enough for all, because nobody can spend credits that are not there yet
        wallet.addCreditsOnce("P1", 30 * 7, "start");
        List<Callable<Result>> calls = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String id = "t" + i;
            calls.add(() -> serverOne.grant(grant("P1", id)));
            calls.add(() -> {
                wallet.debitUserCredit("P1", 7, OrderTypeEnum.IMAGE_GENERATION, "SERVER", "g" + id);
                return null;
            });
        }
        run(calls);
        assertEquals(5 + 30 * 285, balance());
    }

    @Test
    void finishesAPurchaseThatStoppedHalfWay () {
        // Stopped before the credits were added
        mongo.insert(claim("APPLE:t1"));
        assertEquals(new Result(Outcome.GRANTED, 290, 285), serverOne.grant(grant("P1", "t1")));
        // Stopped straight after the credits were added
        mongo.insert(claim("APPLE:t2"));
        wallet.addCreditsOnce("P1", 285, "APPLE:t2");
        assertFalse(serverOne.isGranted(Source.APPLE, "t2"));
        assertEquals(new Result(Outcome.ALREADY_GRANTED, 575, 285), serverOne.grant(grant("P1", "t2")));
        assertTrue(serverOne.isGranted(Source.APPLE, "t2"));
        assertEquals(575, balance());
    }

    /** After "used" the app closes the purchase, so nobody sends it again. */
    @Test
    void whatStoppedHalfWayIsPaidToItsOwnerWhoeverSendsIt () {
        mongo.insert(claim("APPLE:t1"));
        mongo.insert(claim("APPLE:t2"));
        Result used = new Result(Outcome.USED_BY_ANOTHER_ACCOUNT, null, 0);
        assertEquals(used, serverOne.grant(grant("P2", "t1")));
        assertEquals(used, serverTwo.again(Source.APPLE, "t2", "P2", "TEST").orElseThrow());
        assertEquals(used, serverTwo.grant(grant("P2", "t1")));
        assertEquals(5 + 2 * 285, balance());
        assertEquals(1, mongo.findAll(UserCredit.class).size(), "the other one gets nothing");
        assertTrue(serverOne.isGranted(Source.APPLE, "t1") && serverOne.isGranted(Source.APPLE, "t2"));
        assertEquals(List.of("P1", "P1"), mongo.findAll(Transactions.class).stream().map(Transactions::getUserCode).toList());
        assertEquals(new Result(Outcome.ALREADY_GRANTED, 575, 285), serverOne.grant(grant("P1", "t1")));
    }

    /** On another server somebody sends the same purchase between our claim and our credits. For its owner it is new all the same. */
    @Test
    void aPurchaseIsNewForItsOwnerWhoeverIsFaster () {
        Grant mine = grant("P1", "t1");
        UserCreditServiceImpl slow = spy(wallet);
        AtomicBoolean isFirst = new AtomicBoolean(true);
        doAnswer(call -> {
            if (isFirst.getAndSet(false)) {
                assertEquals(Outcome.USED_BY_ANOTHER_ACCOUNT, serverTwo.grant(grant("P2", "t1")).outcome());
            }
            return call.callRealMethod();
        }).when(slow).addCreditsOnce(any(), anyInt(), any());
        CreditGrantService server = new CreditGrantService(mongo, new MongoRepositoryFactory(mongo).getRepository(TransactionRepository.class), slow, new RLock(), new Codes(mongo));
        assertEquals(new Result(Outcome.GRANTED, 290, 285), server.grant(mine));
        assertEquals(new Result(Outcome.ALREADY_GRANTED, 290, 285), server.grant(mine));
        assertEquals(1, mongo.findAll(Transactions.class).size());
    }

    @Test
    void purchasesFromBeforeThisVersionAreNotPaidAgain () {
        mongo.save(new Transactions().setUserCode("P1").setOrderId("old").setStatus(OrderStatusEnum.SUCCESS));
        mongo.save(new Transactions().setUserCode("P1").setOrderId("old").setStatus(OrderStatusEnum.SUCCESS));
        assertEquals(new Result(Outcome.ALREADY_GRANTED, 5, 0), serverOne.grant(grant("P1", "old")));
        assertEquals(Outcome.USED_BY_ANOTHER_ACCOUNT, serverOne.grant(grant("P2", "old")).outcome());
        assertEquals(5, balance());
    }

    @Test
    void aFailedTryBeforeThisVersionCanStillBePaid () {
        mongo.save(new Transactions().setUserCode("P1").setOrderId("t1").setStatus(OrderStatusEnum.ERROR));
        assertEquals(Outcome.GRANTED, serverOne.grant(grant("P1", "t1")).outcome());
    }

    private int balance () {
        return mongo.findAll(UserCredit.class).getFirst().getAvailable();
    }

    private static CreditClaim claim (String id) {
        return new CreditClaim().setId(id).setUserCode("P1").setPackageId("pack").setCredits(285).setCreated(new Date());
    }

    private static Grant grant (String userCode, String transactionId) {
        return new Grant(Source.APPLE, transactionId, userCode, "pack", 285, "TEST");
    }

    private static List<Result> run (List<Callable<Result>> calls) throws Exception {
        try (ExecutorService threads = Executors.newFixedThreadPool(calls.size())) {
            List<Result> results = new ArrayList<>();
            for (Future<Result> future : threads.invokeAll(calls)) {
                Result result = future.get();
                if (result != null) {
                    results.add(result);
                }
            }
            return results;
        }
    }
}
