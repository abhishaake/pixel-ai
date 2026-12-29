package com.av.pixel.payments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.InAppOwnershipType;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.model.Type;
import com.apple.itunes.storekit.verification.VerificationException;
import com.apple.itunes.storekit.verification.VerificationStatus;
import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.MeView;
import com.av.pixel.cache.RLock;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.Packages;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.ApplePurchases.State;
import com.av.pixel.payments.ApplePurchases.Taken;
import com.av.pixel.repository.TransactionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Only Apple's signature is played. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ApplePurchasesMongoTest {

    private static final Taken LATER = new Taken(State.LATER, 0);

    MoneyBench bench;
    /** What is bought. A special offer in another test, where the same must be true */
    String pack = "small";
    ApplePurchases one;
    private ApplePurchases two;
    private final AppleTransactionVerifier verifier = mock(AppleTransactionVerifier.class);
    /** By what the app sends, which is the same as Apple's id here */
    private final Map<String, JWSTransactionDecodedPayload> signed = new HashMap<>();
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();

    @BeforeEach
    void setUp () throws Exception {
        bench = new MoneyBench();
        one = server();
        two = server();
        when(verifier.verify(any())).thenAnswer(call -> {
            JWSTransactionDecodedPayload transaction = signed.get(call.<String>getArgument(0));
            if (transaction == null) {
                throw new VerificationException(VerificationStatus.VERIFICATION_FAILURE);
            }
            return transaction;
        });
        bench.mongo.save(new PackHistory().setId(pack).setCredits(140));
        bench.user("P1", 10);
        lines.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel.payments")).addAppender(lines);
    }

    Offers offers () {
        return mock(Offers.class);
    }

    /** Our servers share only the database, not the lock in memory. */
    ApplePurchases server () {
        Codes codes = new Codes(bench.mongo);
        return new ApplePurchases(codes, verifier, new Packs(bench.mongo), new SandboxDays(bench.mongo, bench.clock),
                new CreditGrantService(bench.mongo, bench.repositories.getRepository(TransactionRepository.class), bench.userCredits, new RLock(), codes),
                bench.mail, offers());
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel.payments")).detachAppender(lines);
        bench.close();
    }

    JWSTransactionDecodedPayload bought (String id) {
        JWSTransactionDecodedPayload transaction = new JWSTransactionDecodedPayload().transactionId(id).productId(pack).type(Type.CONSUMABLE)
                .environment(Environment.PRODUCTION);
        signed.put(id, transaction);
        return transaction;
    }

    private JWSTransactionDecodedPayload test (String id) {
        return bought(id).environment(Environment.SANDBOX);
    }

    private int credits (String userCode) {
        return bench.wallet.balance(userCode).credits();
    }

    /** What sign-in does when a guest joins an account that is already there */
    private void join (String guest, String account) {
        user(account, new Update().addToSet("joined", guest));
        user(guest, new Update().set("joinedTo", account));
    }

    private void user (String code, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), change, User.class);
    }

    private long critical () {
        return lines.list.stream().filter(line -> line.getFormattedMessage().startsWith("[CRITICAL]")).count();
    }

    @Test
    void addedThenBeforeThenUsed () {
        bought("t1");
        assertEquals(new Taken(State.ADDED, 140), one.take("P1", "t1"));
        assertEquals(new Taken(State.BEFORE, 140), two.take("P1", "t1"));
        bench.user("P2", 0);
        assertEquals(new Taken(State.USED, 0), one.take("P2", "t1"));
        assertEquals(List.of(150, 0), List.of(credits("P1"), credits("P2")));
        assertEquals(1, bench.rows().size());
        assertEquals(List.of(10, 140, 150), List.of(bench.rows().getFirst().getCreditsBefore(), bench.rows().getFirst().getCreditsInvolved(),
                bench.rows().getFirst().getCreditsAfter()));
        // Without the user, because that mail carries the name and the address into a mailbox we cannot clean
        verify(bench.mail, times(1)).sendPaymentMail(anyString(), anyString());
        verify(bench.mail, never()).sendPaymentMail(anyString(), anyString(), anyString());
    }

    @Test
    void samePurchaseManyTimesAtOnceOnTwoServers () throws Exception {
        bought("t1");
        List<Callable<Taken>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            ApplePurchases server = i % 2 == 0 ? one : two;
            calls.add(() -> server.take("P1", "t1"));
        }
        List<Taken> answers = atOnce(calls);
        assertEquals(1, answers.stream().filter(new Taken(State.ADDED, 140)::equals).count());
        assertEquals(39, answers.stream().filter(new Taken(State.BEFORE, 140)::equals).count());
        assertEquals(150, credits("P1"));
        assertEquals(1, bench.rows().size());
    }

    @Test
    void twoAccountsWithTheSamePurchaseAtOnce () throws Exception {
        bench.user("P2", 10);
        for (int i = 0; i < 20; i++) {
            String id = "t" + i;
            bought(id);
            List<Callable<Taken>> calls = List.of(() -> one.take("P1", id), () -> two.take("P2", id));
            List<State> states = atOnce(calls).stream().map(Taken::state).sorted().toList();
            assertEquals(List.of(State.ADDED, State.USED), states);
        }
        assertEquals(20 + 20 * 140, credits("P1") + credits("P2"));
    }

    @Test
    void aStopHalfWayIsFinishedOnce () {
        bought("t1");
        bench.mongo.insert(claim("t1", "P1"));
        assertEquals(new Taken(State.ADDED, 140), one.take("P1", "t1"));
        bought("t2");
        bench.mongo.insert(claim("t2", "P1"));
        bench.userCredits.addCreditsOnce("P1", 140, "APPLE:t2");
        assertEquals(new Taken(State.BEFORE, 140), one.take("P1", "t2"));
        assertEquals(10 + 280, credits("P1"));
        assertEquals(2, bench.rows().size());
    }

    private CreditClaim claim (String id, String user) {
        return new CreditClaim().setId("APPLE:" + id).setUserCode(user).setPackageId(pack).setCredits(140).setCreated(new Date());
    }

    @Test
    void whatWasPaidOutBeforeCountsWithoutItsPack () {
        // Paid out by the old app, and the pack is gone since then
        bought("old").setProductId("gone");
        bench.mongo.save(new Transactions().setUserCode("P1").setOrderId("old").setCreditsInvolved(75).setStatus(OrderStatusEnum.SUCCESS));
        assertEquals(new Taken(State.BEFORE, 75), one.take("P1", "old"));
        assertEquals(10, credits("P1"));
    }

    @Test
    void packsOfTheOldAppsArriveHereToo () {
        bench.mongo.save(new Packages().setPackageId("old-pack").setCredits(90));
        bought("t1").setProductId("old-pack");
        assertEquals(new Taken(State.ADDED, 90), one.take("P1", "t1"));
    }

    @Test
    void severalAtOnceButNotAnyNumber () {
        bought("t1").setQuantity(3);
        bought("t2").setQuantity(1000);
        bought("t3").setQuantity(0);
        assertEquals(List.of(420, 1400, 140), List.of(one.take("P1", "t1").credits(), one.take("P1", "t2").credits(), one.take("P1", "t3").credits()));
    }

    @Test
    void whatGivesNothing () throws Exception {
        assertEquals(LATER, one.take("P1", "rubbish"));
        assertEquals(LATER, one.take("P1", null));
        doThrow(new IllegalStateException("no network")).when(verifier).verify("broken");
        assertEquals(LATER, one.take("P1", "broken"));
        assertEquals(0, critical());

        bought("t1").setRevocationDate(1L);
        assertEquals(new Taken(State.REFUNDED, 0), one.take("P1", "t1"));
        bought("t2").setProductId("nobody-knows");
        bought("t3").setType(Type.NON_CONSUMABLE);
        bought("t4").setInAppOwnershipType(InAppOwnershipType.FAMILY_SHARED);
        for (String id : List.of("t2", "t3", "t4")) {
            assertEquals(new Taken(State.UNKNOWN, 0), one.take("P1", id));
        }
        assertEquals(3, critical(), "somebody may have paid for them");
        assertEquals(10, credits("P1"));
        assertEquals(0, bench.mongo.count(new Query(), CreditClaim.class));
    }

    @Test
    void anotherRequestThatIsBusyWithItMeansLater () {
        bought("t1");
        RLock busy = mock(RLock.class);
        Codes codes = new Codes(bench.mongo);
        ApplePurchases server = new ApplePurchases(codes, verifier, new Packs(bench.mongo), new SandboxDays(bench.mongo),
                new CreditGrantService(bench.mongo, bench.repositories.getRepository(TransactionRepository.class), bench.userCredits, busy, codes), bench.mail, offers());
        assertEquals(LATER, server.take("P1", "t1"));
    }

    @Test
    void aMailThatCannotBeSentChangesNothing () {
        bought("t1");
        doThrow(new IllegalStateException()).when(bench.mail).sendPaymentMail(anyString(), anyString());
        assertEquals(State.ADDED, one.take("P1", "t1").state());
    }

    // ---- Guests who signed in

    @Test
    void aPurchaseOfAGuestWorksAfterSignIn () {
        bench.user("G1", 0);
        bought("t1").setAppAccountToken(UUID.fromString(MeView.storeId("G1")));
        bought("t2").setAppAccountToken(UUID.fromString(MeView.storeId("G1")));
        assertEquals(State.ADDED, one.take("G1", "t1").state());
        join("G1", "P1");
        assertEquals(new Taken(State.BEFORE, 140), one.take("P1", "t1"), "the guest is the same person");
        assertEquals(new Taken(State.ADDED, 140), one.take("P1", "t2"));
        assertEquals(150, credits("P1"));
        assertTrue(lines.list.stream().noneMatch(line -> line.getFormattedMessage().contains("another user")));

        bench.user("P2", 0);
        assertEquals(State.USED, one.take("P2", "t1").state());
    }

    /** The first try added the credits to the guest and stopped. Added to the account they would count twice. */
    @Test
    void halfWayBeforeTheJoinIsNotPaidTwice () {
        bench.user("G1", 0);
        bought("t1");
        bench.mongo.insert(claim("t1", "G1"));
        bench.userCredits.addCreditsOnce("G1", 140, "APPLE:t1");
        join("G1", "P1");
        assertEquals(new Taken(State.BEFORE, 140), one.take("P1", "t1"));
        assertEquals(150, credits("G1") + credits("P1"));
        assertEquals(10, bench.rows().getFirst().getCreditsAfter(), "the balance of the account");
    }

    @Test
    void nothingIsPaidToSomebodyWhoLeft () {
        bought("t1");
        bench.user("G1", 0);
        join("G1", "P1");
        user("P1", Update.update("leaving", new Date()));
        for (String code : List.of("G1", "P1", "nobody")) {
            assertThrows(AuthenticationException.class, () -> one.take(code, "t1"));
        }
        assertEquals(0, bench.mongo.count(new Query(), CreditClaim.class));
    }

    @Test
    void anotherBuyerIsOnlyWrittenDown () {
        bought("t1").setAppAccountToken(UUID.randomUUID());
        assertEquals(State.ADDED, one.take("P1", "t1").state());
        assertEquals(1, lines.list.stream().filter(line -> line.getFormattedMessage().contains("another user")).count());
        assertTrue(lines.list.stream().noneMatch(line -> line.getFormattedMessage().contains(signed.get("t1").getAppAccountToken().toString())));
    }

    // ---- Test purchases

    @Test
    void threeTestPurchasesForEachPersonWithRealCredits () {
        bench.user("G1", 0);
        assertEquals(new Taken(State.ADDED, 140), one.take("G1", put(test("a"))));
        join("G1", "P1");
        assertEquals(State.ADDED, one.take("P1", put(test("b"))).state());
        bench.clock.move(Duration.ofDays(1));
        assertEquals(State.ADDED, one.take("P1", put(test("c"))).state());
        assertEquals(LATER, one.take("P1", put(test("d"))));
        bench.clock.move(Duration.ofDays(30));
        assertEquals(LATER, one.take("P1", "d"), "for ever, not for each day");
        assertEquals(State.BEFORE, one.take("P1", "a").state(), "what counts already is not stopped by a limit");
        assertEquals(State.ADDED, one.take("P1", put(bought("real"))).state());
    }

    private static String put (JWSTransactionDecodedPayload transaction) {
        return transaction.getTransactionId();
    }

    @Test
    void ofManyTestPurchasesAtOnceThreeCount () throws Exception {
        for (int round = 0; round < 10; round++) {
            String user = bench.user("R" + round, 0);
            List<Callable<Taken>> calls = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                // Each of six comes twice
                String id = test("r" + round + "-" + i / 2).getTransactionId();
                ApplePurchases server = i % 2 == 0 ? one : two;
                calls.add(() -> server.take(user, id));
            }
            atOnce(calls);
            assertEquals(3 * 140, credits(user));
            bench.clock.move(Duration.ofDays(1));
        }
    }

    @Test
    void twentyTestPurchasesInADayForEverybody () throws Exception {
        List<Callable<Taken>> calls = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String user = bench.user("R" + i, 0);
            String id = test("r" + i).getTransactionId();
            ApplePurchases server = i % 2 == 0 ? one : two;
            calls.add(() -> server.take(user, id));
        }
        List<Taken> answers = atOnce(calls);
        assertEquals(20, answers.stream().filter(new Taken(State.ADDED, 140)::equals).count());
        assertEquals(10, answers.stream().filter(LATER::equals).count());
        assertEquals(1, critical(), "said once");
        assertEquals(State.ADDED, one.take("P1", put(bought("real"))).state());

        int refused = answers.indexOf(LATER);
        bench.clock.move(Duration.ofDays(1));
        assertEquals(State.ADDED, one.take("R" + refused, "r" + refused).state());
    }

    /** The server stops between the place on the list and the credits. The day after, the place still counts and is not taken twice. */
    @Test
    void aReservedTestPurchaseIsNotCountedTwice () {
        SandboxDays days = new SandboxDays(bench.mongo, bench.clock);
        assertTrue(days.reserve("APPLE:a", List.of("P1")));
        bench.clock.move(Duration.ofDays(1));
        assertEquals(State.ADDED, one.take("P1", put(test("a"))).state());
        Collection<SandboxDay> all = bench.mongo.findAll(SandboxDay.class);
        assertEquals(1, all.stream().mapToInt(day -> day.getClaims().size()).sum());
    }
}
