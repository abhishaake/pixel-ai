package com.av.pixel.friends;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.av.pixel.accounts.AccountIndexes;
import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Join;
import com.av.pixel.accounts.LeftIdentity;
import com.av.pixel.apple.AppStoreService;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.credits.Gifts;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.Features.Switches;
import com.av.pixel.notices.NoticeIndexes;
import com.av.pixel.payments.AppleTransactionVerifier;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.DeviceCheck.Bit;
import com.av.pixel.service.impl.UserTokenServiceImpl;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Bring a friend. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class FriendsMongoTest {

    private static final String OLD = "OLD";
    private static final String NEW = "NEW";

    private final DeviceCheck phones = mock(DeviceCheck.class);
    private final AppStoreService appStore = mock(AppStoreService.class);
    private final AppleTransactionVerifier verifier = mock(AppleTransactionVerifier.class);
    /** What Apple says about each purchase. Without a line it does not answer */
    private final Map<String, JWSTransactionDecodedPayload> purchases = new ConcurrentHashMap<>();
    /** Phones on which a friend's code was used */
    private final Set<String> marked = ConcurrentHashMap.newKeySet();
    private MoneyBench bench;
    private Friends friends;

    @BeforeEach
    void setUp () throws Exception {
        bench = new MoneyBench();
        new AccountIndexes(bench.mongo).create();
        new NoticeIndexes(bench.mongo).create();
        when(phones.isOn()).thenReturn(true);
        when(phones.ask(anyString())).thenReturn(Bit.NEW);
        when(phones.askFriend(anyString())).thenAnswer(call -> marked.contains(phone(call.getArgument(0))) ? Bit.USED : Bit.NEW);
        when(phones.markFriend(anyString())).thenAnswer(call -> marked.add(phone(call.getArgument(0))) || true);
        when(appStore.fetchSignedTransaction(anyString())).thenAnswer(call -> Optional.of(call.<String>getArgument(0)).filter(purchases::containsKey));
        when(verifier.verify(anyString())).thenAnswer(call -> purchases.get(call.<String>getArgument(0)));
        friends = server();
        bench.mongo.insert(new Switches().setFriend(true));
        user(OLD, Duration.ofDays(200));
        user(NEW, Duration.ofDays(1));
    }

    /** Tokens of one phone begin with the same word. */
    private static String phone (String token) {
        return token.split("\\.")[0];
    }

    private Friends server () {
        return new Friends(bench.mongo, new Features(bench.mongo), new Codes(bench.mongo), phones, appStore, verifier,
                new Gifts(bench.mongo, bench.users, bench.userCredits, bench.history, bench.wallet, new Codes(bench.mongo)), bench.clock);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void user (String code, Duration age) {
        bench.user(code, 0);
        change(code, Update.update("created", Date.from(bench.clock.instant().minus(age))));
    }

    private void change (String code, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), change, User.class);
    }

    private Refusal refused (String answer, String user, String code) {
        Refusal refusal = assertThrows(Refusal.class, () -> friends.enter(user, code, "device"));
        assertEquals(answer, refusal.getStatus().value() + " " + refusal.getData().get("code"));
        return refusal;
    }

    private String code (String user) {
        return friends.read(user).code();
    }

    private int credits (String user) {
        return bench.credit(user).getAvailable();
    }

    private Friend friend (String user) {
        return bench.mongo.findById(user, Friend.class);
    }

    /** The purchase as our own records and Apple have it. */
    private void buys (String user, String transaction) {
        bench.mongo.insert(new CreditClaim().setId("APPLE:" + transaction).setUserCode(user).setCredits(140).setCreated(Date.from(bench.clock.instant()))
                .setCreditedAt(Date.from(bench.clock.instant())));
        purchases.put(transaction, new JWSTransactionDecodedPayload().environment(Environment.PRODUCTION).transactionId(transaction));
    }

    private void pass (Duration time) {
        bench.clock.move(time);
        friends.look();
    }

    /** Somebody new comes with this code, and buys something a moment later. */
    private void comes (String user, String code) {
        user(user, Duration.ZERO);
        friends.enter(user, code, "phone of " + user);
        bench.clock.move(Duration.ofSeconds(1));
        buys(user, "t-" + user);
    }

    // ---- The code

    @Test
    void everybodyHasOneCode () throws Exception {
        List<Callable<String>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Friends one = server();
            calls.add(() -> one.read(OLD).code());
        }
        assertEquals(1, Set.copyOf(atOnce(calls)).size());
        String code = code(OLD);
        assertTrue(Pattern.matches("[BCDFGHJKMNPQRSTVWXYZ]{8}", code), code);
        assertFalse(code.equals(code(NEW)));
        assertEquals(new Friends.View(true, code, 45, 0, 10, false), friends.read(OLD));
        assertEquals(new Friends.View(true, code(NEW), 45, 0, 10, true), friends.read(NEW));
        // As a guest and later as an account it is the same person, but only one code is shown
        user("G1", Duration.ZERO);
        change("G1", Update.update("guest", true));
        assertFalse(friends.read("G1").mayEnter());
    }

    @Test
    void offUntilSomebodySwitchesItOn () {
        String code = code(OLD);
        bench.mongo.remove(new Query(), Switches.class);
        assertEquals(new Friends.View(false, null, null, null, null, null), friends.read(OLD));
        refused("404 off", NEW, code);
        assertEquals(0, bench.mongo.count(new Query(), Friend.class));
    }

    // ---- Who may enter one

    @Test
    void theUsualWay () {
        Friends.View after = friends.enter(NEW, " " + code(OLD).toLowerCase() + " ", "device");
        assertEquals(new Friends.View(true, code(NEW), 45, 0, 10, false), after);
        assertEquals(new Friend().setId(NEW).setUserCode(NEW).setInviter(OLD).setAt(Date.from(bench.clock.instant())).setState("waiting"), friend(NEW));
        verify(phones, never()).mark(anyString());

        assertEquals(after, friends.enter(NEW, code(OLD), "device"), "the answer got lost, so the app asks again");
        user("OTHER", Duration.ofDays(9));
        assertTrue(refused("409 used", NEW, code("OTHER")).getMessage().contains("You have used a code already."));
        refused("409 used", NEW, "NOTHING");
    }

    @Test
    void whoIsNotNew () {
        String code = code(OLD);
        change(NEW, Update.update("created", Date.from(bench.clock.instant().minus(Duration.ofDays(7)))));
        assertTrue(friends.read(NEW).mayEnter());
        change(NEW, Update.update("created", Date.from(bench.clock.instant().minus(Duration.ofDays(7)).minusSeconds(1))));
        assertEquals("A code works in the first 7 days of a new account.", refused("409 late", NEW, code).getMessage());
        assertFalse(friends.read(NEW).mayEnter());

        user("BOUGHT", Duration.ZERO);
        bench.mongo.insert(new Transactions().setUserCode("BOUGHT").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.SUCCESS));
        refused("409 late", "BOUGHT", code);

        // Somebody who deleted an account and came back
        user("BACK", Duration.ZERO);
        change("BACK", Update.update("appleSubject", "apple-1"));
        assertTrue(friends.read("BACK").mayEnter());
        bench.mongo.insert(new LeftIdentity().setId(UserTokenHelper.hash(Provider.APPLE + ":apple-1")).setAt(new Date()));
        assertFalse(friends.read("BACK").mayEnter());
        refused("409 late", "BACK", code);
        user("BACK2", Duration.ZERO);
        change("BACK2", Update.update("noGift", true));
        refused("409 late", "BACK2", code);
    }

    @Test
    void otherRefusals () {
        String code = code(OLD);
        user("G1", Duration.ZERO);
        change("G1", Update.update("guest", true));
        assertEquals("Please sign in first.", refused("409 signin", "G1", code).getMessage());
        assertEquals("We don’t know this code.", refused("409 code", NEW, "NOTHING").getMessage());
        refused("409 code", NEW, null);
        refused("409 code", NEW, "{\"$ne\":1}");
        assertEquals("This is your own code.", refused("409 own", NEW, code(NEW)).getMessage());
        // The code that this person had as a guest is the own one too
        String guest = bench.mongo.insert(new FriendCode().setId("GGGGGGGG").setUserCode("G1")).getId();
        change("G1", Update.update("joinedTo", NEW));
        change(NEW, Update.update("joined", List.of("G1")));
        refused("409 own", NEW, guest);
        change(OLD, Update.update("leaving", new Date()));
        refused("409 code", NEW, code);
        assertEquals(0, bench.mongo.count(new Query(), Friend.class));
    }

    @Test
    void thePhone () {
        String code = code(OLD);
        when(phones.ask(anyString())).thenReturn(Bit.USED);
        assertEquals("This phone had Pixel AI before.", refused("409 phone", NEW, code).getMessage());
        when(phones.ask(anyString())).thenReturn(Bit.UNKNOWN);
        refused("503 later", NEW, code);
        when(phones.ask(anyString())).thenReturn(Bit.NEW);
        for (String device : new String[]{null, " "}) {
            assertEquals("later", assertThrows(Refusal.class, () -> friends.enter(NEW, code, device)).getData().get("code"));
        }
        when(phones.isOn()).thenReturn(false);
        refused("503 later", NEW, code);
        // The mark is our own, from this person's free picture
        when(phones.ask(anyString())).thenReturn(Bit.USED);
        change(NEW, Update.update("freeDevice", true));
        assertFalse(friends.enter(NEW, code, null).mayEnter());
    }

    @Test
    void manyAtTheSameMomentEnterOnce () throws Exception {
        user("OTHER", Duration.ofDays(9));
        List<String> all = List.of(code(OLD), code("OTHER"));
        List<Callable<String>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Friends one = server();
            String code = all.get(i % 2);
            calls.add(() -> {
                try {
                    one.enter(NEW, code, "device");
                    return code;
                } catch (Refusal e) {
                    assertEquals("used", e.getData().get("code"));
                    return "";
                }
            });
        }
        Set<String> entered = new HashSet<>(atOnce(calls));
        entered.remove("");
        assertEquals(1, entered.size());
        assertEquals(1, bench.mongo.count(new Query(), Friend.class));
    }

    // ---- The credits

    @Test
    void bothGetThemAWeekAfterThePurchase () {
        friends.enter(NEW, code(OLD), "device");
        pass(Duration.ofDays(3));
        assertEquals("waiting", friend(NEW).getState());
        // Gifts, ads and what is still being paid out are no purchases
        bench.mongo.insert(new CreditClaim().setId("ADMOB:a").setUserCode(NEW).setCreditedAt(Date.from(bench.clock.instant())));
        bench.mongo.insert(new CreditClaim().setId("GOOGLE:a").setUserCode(NEW).setCreditedAt(Date.from(bench.clock.instant())));
        bench.mongo.insert(new CreditClaim().setId("APPLE:open").setUserCode(NEW));
        pass(Duration.ofMinutes(1));
        assertEquals("waiting", friend(NEW).getState());

        buys(NEW, "t1");
        long bought = bench.clock.millis();
        pass(Duration.ofMinutes(1));
        buys(NEW, "t2");
        assertEquals(List.of("bought", "APPLE:t1", bought + Duration.ofDays(7).toMillis()),
                List.of(friend(NEW).getState(), friend(NEW).getClaim(), friend(NEW).getPayAt().getTime()));
        assertEquals(1, friends.read(OLD).invited());
        pass(Duration.ofDays(7).minusMinutes(2));
        assertEquals(List.of(0, 0), List.of(credits(OLD), credits(NEW)));
        pass(Duration.ofMinutes(1));
        assertEquals(List.of(45, 45), List.of(credits(OLD), credits(NEW)));
        assertEquals("paid", friend(NEW).getState());
        pass(Duration.ofDays(30));
        assertEquals(List.of(45, 45), List.of(credits(OLD), credits(NEW)));
        assertEquals(1, friends.read(OLD).invited());
        assertTrue(bench.rows().stream().filter(row -> row.getOrderType() == OrderTypeEnum.GIFT).count() == 2);
        assertTrue(bench.mongo.findAll(CreditClaim.class).stream().filter(claim -> claim.getId().startsWith("gift:"))
                .noneMatch(claim -> claim.getId().contains(NEW)), "no user code of somebody else");
    }

    /** What was bought before the code was entered is no first purchase after it. */
    @Test
    void anEarlierPurchaseDoesNotCount () {
        buys(NEW, "before");
        bench.clock.move(Duration.ofSeconds(1));
        friends.enter(NEW, code(OLD), "device");
        pass(Duration.ofMinutes(1));
        assertEquals("waiting", friend(NEW).getState());
    }

    @Test
    void testsAndRefundsGiveNothing () {
        String code = code(OLD);
        comes("SANDBOX", code);
        comes("REFUND", code);
        purchases.get("t-SANDBOX").setEnvironment(Environment.SANDBOX);
        pass(Duration.ofMinutes(1));
        purchases.get("t-REFUND").setRevocationDate(1L);
        pass(Duration.ofDays(8));
        assertEquals(List.of("refused test", "refused refund"), List.of(friend("SANDBOX").getState() + " " + friend("SANDBOX").getWhy(),
                friend("REFUND").getState() + " " + friend("REFUND").getWhy()));
        purchases.get("t-REFUND").setRevocationDate(null);
        pass(Duration.ofDays(8));
        assertEquals(List.of(0, 0, 0), List.of(credits(OLD), credits("SANDBOX"), credits("REFUND")));
        assertEquals(0, friends.read(OLD).invited());
    }

    @Test
    void withoutAnAnswerOfAppleItIsTomorrow () {
        comes("A", code(OLD));
        JWSTransactionDecodedPayload answer = purchases.remove("t-A");
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        assertEquals("bought", friend("A").getState());
        long tomorrow = friend("A").getPayAt().getTime();
        assertEquals(bench.clock.millis() + Duration.ofDays(1).toMillis(), tomorrow);
        // An answer about another purchase is none
        purchases.put("t-A", new JWSTransactionDecodedPayload().environment(Environment.PRODUCTION).transactionId("other"));
        pass(Duration.ofDays(1));
        assertEquals(List.of("bought", 0, 0), List.of(friend("A").getState(), credits("A"), credits(OLD)));
        purchases.put("t-A", answer);
        pass(Duration.ofHours(23));
        assertEquals("bought", friend("A").getState());
        pass(Duration.ofHours(1));
        assertEquals(List.of("paid", 45, 45), List.of(friend("A").getState(), credits("A"), credits(OLD)));
    }

    @Test
    void theTenthAndTheEleventh () throws Exception {
        String code = code(OLD);
        for (int i = 1; i <= 9; i++) {
            comes("F" + i, code);
        }
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        assertEquals(9 * 45, credits(OLD));
        comes("F10", code);
        comes("F11", code);
        pass(Duration.ofMinutes(1));
        bench.clock.move(Duration.ofDays(7));
        lookAtOnce();
        assertEquals(10 * 45, credits(OLD), "ten and no more");
        assertEquals(List.of(45, 45), List.of(credits("F10"), credits("F11")), "the friend gets them anyway");
        assertEquals(List.of(10, 10), List.of(friends.read(OLD).invited(), friends.read(OLD).most()));
    }

    @Test
    void twoServersInTheSameMinute () throws Exception {
        String code = code(OLD);
        for (int i = 1; i <= 6; i++) {
            comes("F" + i, code);
        }
        lookAtOnce();
        bench.clock.move(Duration.ofDays(7));
        lookAtOnce();
        lookAtOnce();
        assertEquals(6 * 45, credits(OLD));
        for (int i = 1; i <= 6; i++) {
            assertEquals(45, credits("F" + i));
        }
    }

    private void lookAtOnce () throws Exception {
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Friends one = server();
            calls.add(() -> {
                one.look();
                return true;
            });
        }
        atOnce(calls);
    }

    /** The server stopped after the credits and before it wrote that down. */
    @Test
    void aRepeatPaysNothingTwice () {
        comes("A", code(OLD));
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is("A")), Update.update("state", "bought").set("payAt", Date.from(bench.clock.instant())), Friend.class);
        pass(Duration.ofMinutes(1));
        assertEquals(List.of("paid", 45, 45), List.of(friend("A").getState(), credits("A"), credits(OLD)));
        assertEquals(1, bench.mongo.findAll(FriendCode.class).stream().filter(row -> row.getUserCode().equals(OLD)).findFirst().orElseThrow().getPaid().size());
    }

    @Test
    void whoLeavesGetsNothing () {
        String code = code(OLD);
        comes("A", code);
        comes("B", code);
        pass(Duration.ofMinutes(1));
        change("A", Update.update("leaving", new Date()));
        pass(Duration.ofDays(7));
        assertEquals(List.of("refused gone", "paid"), List.of(friend("A").getState() + " " + friend("A").getWhy(), friend("B").getState()));
        assertEquals(List.of(0, 45, 45), List.of(credits("A"), credits("B"), credits(OLD)));
    }

    /** The one who brought him deleted the account, and with it his code in this row. */
    @Test
    void theFriendGetsThemAlsoWhenTheOtherOneLeft () {
        String code = code(OLD);
        comes("A", code);
        change(OLD, Update.update("leaving", new Date()));
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is("A")), new Update().unset("inviter"), Friend.class);
        refused("409 used", "A", code);
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        assertEquals(List.of("paid", 45, 0), List.of(friend("A").getState(), credits("A"), credits(OLD)));
    }

    /** What we promised holds, also when it is switched off for new ones. */
    @Test
    void whoCameBeforeItWasSwitchedOffStillGetsIt () {
        comes("A", code(OLD));
        bench.mongo.save(new Switches());
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        assertEquals(List.of(45, 45), List.of(credits("A"), credits(OLD)));
    }

    /** Somebody buys as a guest on another phone and then signs in there. */
    @Test
    void aPurchaseOfAJoinedGuestCounts () {
        friends.enter(NEW, code(OLD), "device");
        user("G1", Duration.ZERO);
        change("G1", Update.update("guest", true).set("joinedTo", NEW));
        change(NEW, Update.update("joined", List.of("G1")));
        bench.clock.move(Duration.ofSeconds(1));
        buys("G1", "t1");
        pass(Duration.ofMinutes(1));
        assertEquals("bought", friend(NEW).getState());
    }

    /** My tablet is a guest and invites my own account. Then I sign in there too. */
    @Test
    void nobodyBringsHimself () {
        user("TABLET", Duration.ofDays(1));
        change("TABLET", Update.update("guest", true));
        assertEquals(new Friends.View(true, null, 45, 0, 10, false), friends.read("TABLET"), "a guest has no code");
        assertEquals(0, bench.mongo.count(new Query(), FriendCode.class));

        // And if there is one anyway
        bench.mongo.insert(new FriendCode().setId("GGGGGGGG").setUserCode("TABLET"));
        friends.enter(NEW, "GGGGGGGG", "device");
        assertEquals(Join.Result.JOINED, new Join(bench.mongo, bench.userCredits, new UserTokenServiceImpl(null, null, bench.mongo)).join("TABLET", NEW));
        bench.clock.move(Duration.ofSeconds(1));
        buys(NEW, "t1");
        pass(Duration.ofMinutes(1));
        pass(Duration.ofDays(7));
        assertEquals("refused own", friend(NEW).getState() + " " + friend(NEW).getWhy());
        assertEquals(0, credits(NEW));
        assertEquals(0, friends.read(NEW).invited());
    }

    /** Two accounts, or one after the other on the same phone. The free picture was never taken on it. */
    @Test
    void onePhoneBringsOnlyOneFriend () {
        friends.enter(NEW, code(OLD), "phone.1");
        user("NEXT", Duration.ZERO);
        assertEquals("phone", assertThrows(Refusal.class, () -> friends.enter("NEXT", code(NEW), "phone.2")).getData().get("code"));
        // Also when this one took the free picture first
        change("NEXT", Update.update("freeDevice", true));
        assertEquals("phone", assertThrows(Refusal.class, () -> friends.enter("NEXT", code(NEW), "phone.3")).getData().get("code"));
        assertFalse(friends.enter("NEXT", code(NEW), "other.1").mayEnter());
    }

    /** Apple's answer got lost, or the server stopped. The next try must not be refused because of our own mark. */
    @Test
    void thePhoneIsMarkedBeforeTheCodeCounts () {
        String code = code(OLD);
        for (boolean isMarked : List.of(false, true)) {
            doAnswer(call -> {
                if (isMarked) {
                    marked.add("device");
                }
                return false;
            }).when(phones).markFriend(anyString());
            refused("503 later", NEW, code);
            assertTrue(friends.read(NEW).mayEnter());
        }
        assertEquals("marking", friend(NEW).getState(), "it does not count yet");
        doReturn(true).when(phones).markFriend(anyString());
        assertFalse(friends.enter(NEW, code, "device").mayEnter());
        assertEquals("waiting", friend(NEW).getState());
    }
}
