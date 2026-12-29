package com.av.pixel.accounts;

import com.av.pixel.accounts.SignIn.Answer;
import com.av.pixel.accounts.SignInBench.Guest;
import com.av.pixel.accounts.SignInBench.Server;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserToken;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job;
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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import static com.av.pixel.accounts.SignInBench.stops;
import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class SignInMongoTest {

    private SignInBench bench;
    private Server server;

    @BeforeEach
    void setUp () {
        bench = new SignInBench();
        server = bench.server;
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    // ---- No account yet

    @Test
    void aGuestBecomesTheAccount () {
        Guest guest = bench.guest(50);
        Answer answer = server.signIn(bench.person("anna", Provider.APPLE, "anna@example.com"), guest.token());
        assertFalse(answer.joined());
        assertEquals(50, answer.me().credits());
        assertFalse(answer.me().guest());
        User user = bench.user(guest.code());
        assertNull(user.getGuest());
        assertEquals(List.of("Anna", "anna@example.com", "APPLE", "id-anna"), List.of(user.getFirstName(), user.getEmail(), user.getProvider(), user.getAppleSubject()));
        assertEquals(guest.code(), server.tokens.getUserFromToken(answer.token()).getCode());
        assertNotEquals(guest.token(), answer.token());
        assertEquals(1, bench.mongo.findAll(User.class).size());
    }

    @Test
    void newAccountsGetNoFirstCredits () {
        Answer answer = server.signIn(bench.person("anna", Provider.GOOGLE, "anna@example.com"), null);
        assertEquals(0, answer.me().credits());
        assertFalse(answer.me().guest());
        // Also a guest whose balance was never made
        String code = server.guests.create().getCode();
        Answer other = server.signIn(bench.person("ben", Provider.GOOGLE, null), server.tokens.registerToken(code).getAccessToken());
        assertEquals(0, other.me().credits());
        assertEquals(0, bench.credits(code));
    }

    @Test
    void theEmailIsNotNeeded () {
        Answer first = server.signIn(bench.person("anna", Provider.APPLE, null), null), second = server.signIn("anna", null);
        assertEquals(server.tokens.getUserFromToken(first.token()).getCode(), server.tokens.getUserFromToken(second.token()).getCode());
        assertNull(bench.mongo.findAll(User.class).getFirst().getEmail());
    }

    @Test
    void theNameIsWhatThePersonSaysAndNotEndless () {
        bench.person("anna", Provider.APPLE, null);
        Guest one = bench.guest(0);
        server.signIn.signIn(bench.request("anna").setFirstName(" " + "x".repeat(500)).setLastName(" Smith "), one.token());
        assertEquals("x".repeat(60), bench.user(one.code()).getFirstName());
        assertEquals("Smith", bench.user(one.code()).getLastName());
        bench.person("ben", Provider.APPLE, null);
        Guest two = bench.guest(0);
        server.signIn.signIn(bench.request("ben").setFirstName(" "), two.token());
        assertEquals("Creator", bench.user(two.code()).getFirstName());
    }

    // ---- An account is there

    @Test
    void aGuestJoinsTheAccount () {
        bench.account("A1", bench.person("anna", Provider.APPLE, "anna@example.com"), 5);
        Guest guest = bench.guest(50);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(guest.code())),
                Update.update("consentVersion", 1).set("consentAt", new Date(1000)), User.class);
        Answer answer = server.signIn("anna", guest.token());
        assertTrue(answer.joined());
        assertEquals(55, answer.me().credits());
        assertEquals(1, answer.me().consent());
        assertEquals(new Date(1000), bench.user("A1").getConsentAt());
        assertEquals("A1", server.tokens.getUserFromToken(answer.token()).getCode());
        isJoined(guest.code(), "A1", 50);
        assertFalse(bench.isSignedIn(guest.token()));

        // The same request again: its guest is over, so it is only a sign-in
        Answer again = server.signIn("anna", guest.token());
        assertFalse(again.joined());
        assertEquals(55, again.me().credits());
        assertTrue(bench.isSignedIn(answer.token()), "nobody else is signed out");
    }

    @Test
    void theFamilyIsTheSameForAllItsCodes () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        assertEquals(List.of("A1"), server.codes.of("A1"));
        assertEquals(List.of("nobody"), server.codes.of("nobody"));
        Guest one = bench.guest(1), two = bench.guest(2);
        server.signIn("anna", one.token());
        server.signIn("anna", two.token());
        List<String> family = List.of("A1", one.code(), two.code());
        for (String code : family) {
            assertEquals(family, server.codes.of(code));
        }
        assertEquals(List.of(true, false, false, false), List.of(server.codes.isOpen("A1"), server.codes.isOpen(one.code()),
                server.codes.isOpen(two.code()), server.codes.isOpen("nobody")));
        server.leaving.start("A1", null);
        assertEquals(family, server.codes.of(two.code()));
        assertFalse(server.codes.isOpen("A1"));
    }

    @Test
    void theAccountsOwnPermissionIsNotReplaced () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("A1")), Update.update("consentVersion", 1), User.class);
        Guest guest = bench.guest(0);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(guest.code())), Update.update("consentVersion", 2), User.class);
        assertEquals(1, server.signIn("anna", guest.token()).me().consent());
    }

    private void says (String code, Integer version, Integer agreedAt, Integer stoppedAt) {
        Update what = new Update().unset("consentVersion").unset("consentAt").unset("consentStopped");
        if (version != null) {
            what = Update.update("consentVersion", version).set("consentAt", new Date(agreedAt)).unset("consentStopped");
        } else if (stoppedAt != null) {
            what = Update.update("consentStopped", new Date(stoppedAt)).unset("consentVersion").unset("consentAt");
        }
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), what, User.class);
    }

    /** Agreeing and saying stop, by the guest and by the account: what was said last counts. */
    @Test
    void theLastWordAboutPhotosCounts () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        // Account: version, agreed at, stopped at. Guest: the same. After joining: the consent and whether it is stopped
        Object[][] cases = {
                {null, null, null, null, null, 2000, "0 true"}, {1, 1000, null, null, null, 2000, "0 true"}, {1, 3000, null, null, null, 2000, "1 null"},
                {null, null, 1000, 1, 2000, null, "1 null"}, {null, null, 3000, 1, 2000, null, "0 true"}, {null, null, 3000, null, null, null, "0 true"},
                {null, null, 3000, null, null, 2000, "0 true"}, {null, null, null, null, null, null, "0 null"}};
        for (Object[] one : cases) {
            Guest guest = bench.guest(0);
            says("A1", (Integer) one[0], (Integer) one[1], (Integer) one[2]);
            says(guest.code(), (Integer) one[3], (Integer) one[4], (Integer) one[5]);
            Answer answer = server.signIn("anna", guest.token());
            assertTrue(answer.joined());
            assertEquals(one[6], answer.me().consent() + " " + answer.me().stopped(), List.of(cases).indexOf(one) + "");
            User account = bench.user("A1");
            assertEquals(account.getConsentVersion() == null, account.getConsentAt() == null);
            assertTrue(account.getConsentVersion() == null || account.getConsentStopped() == null);
        }
    }

    @Test
    void whatIsNoOpenGuestIsIgnored () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        bench.account("B1", bench.person("ben", Provider.APPLE, null), 7);
        String ben = server.signIn("ben", null).token();
        for (String token : new String[]{null, "", "wrong", ben}) {
            Answer answer = server.signIn("anna", token);
            assertFalse(answer.joined());
            assertEquals(5, answer.me().credits());
        }
        Guest guest = bench.guest(50);
        server.tokens.expireToken(guest.token());
        assertFalse(server.signIn("anna", guest.token()).joined());
        assertEquals(50, bench.credits(guest.code()));
        assertTrue(bench.isSignedIn(ben));
        assertEquals(List.of("A1"), server.codes.of("A1"));
    }

    @Test
    void somethingThatIsStillMadeComesFirst () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        Guest guest = bench.guest(50);
        bench.mongo.insert(new Job().setId(guest.code() + ":a").setUserCode(guest.code()).setActive(true).setStage(Job.Stage.WAITING));
        Refusal refusal = assertThrows(Refusal.class, () -> server.signIn("anna", guest.token()));
        assertEquals(List.of(409, "running"), List.of(refusal.getStatus().value(), refusal.getData().get("code")));
        isUntouched(guest);

        bench.mongo.updateFirst(new Query(), new Update().unset("active"), Job.class);
        bench.money.wallet.hold(guest.code(), "v1:a", 10);
        assertThrows(Refusal.class, () -> server.signIn("anna", guest.token()));
        assertTrue(server.codes.isOpen(guest.code()));

        bench.money.wallet.take(guest.code(), "v1:a");
        assertEquals(45, server.signIn("anna", guest.token()).me().credits());
    }

    private void isUntouched (Guest guest) {
        assertTrue(server.codes.isOpen(guest.code()));
        assertTrue(bench.isSignedIn(guest.token()));
        assertEquals(50, bench.credits(guest.code()));
        User user = bench.user(guest.code());
        assertNull(user.getSweepAt());
        assertNull(user.getJoinMark());
        assertNull(bench.user("A1").getJoined());
    }

    private void isJoined (String guest, String account, int moved) {
        User user = bench.user(guest);
        assertEquals(account, user.getJoinedTo());
        assertNotNull(user.getJoinedAt());
        assertNull(user.getSweepAt());
        assertNull(user.getJoinMark());
        UserCredit credit = bench.money.credit(guest);
        assertEquals(List.of(0, account, moved), List.of(credit.getAvailable(), credit.getMovedTo(), credit.getMovedCredits()));
        assertTrue(server.codes.of(account).contains(guest));
        assertTrue(bench.mongo.findAll(UserToken.class).stream().noneMatch(token -> token.getUserCode().equals(guest) && !token.isExpired()));
    }

    // ---- Credits that arrive late

    @Test
    void laterCreditsOfTheGuestGoToTheAccountOnce () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        Guest guest = bench.guest(0);
        // This purchase was half finished when the guest signed in
        assertTrue(server.credits.addCreditsOnce(guest.code(), 100, "APPLE:1"));
        server.signIn("anna", guest.token());
        assertFalse(server.credits.addCreditsOnce(guest.code(), 100, "APPLE:1"));
        assertEquals(105, bench.credits("A1"));
        // And this one came in afterwards
        assertTrue(server.credits.addCreditsOnce(guest.code(), 30, "APPLE:2"));
        assertFalse(server.credits.addCreditsOnce(guest.code(), 30, "APPLE:2"));
        assertFalse(server.credits.addCreditsOnce("A1", 30, "APPLE:2"));
        assertEquals(135, bench.credits("A1"));
        assertEquals(0, bench.credits(guest.code()));
    }

    @Test
    void creditsThatArriveInTheSameMomentAreNotLost () throws Exception {
        for (int round = 0; round < 25; round++) {
            String person = bench.person("p" + round, Provider.APPLE, null);
            String account = bench.account("A" + round, person, 5);
            Guest guest = bench.guest(50);
            List<Callable<Object>> calls = new ArrayList<>(List.of(() -> server.signIn(person, guest.token())));
            for (int i = 0; i < 4; i++) {
                String grant = "APPLE:" + i;
                calls.add(() -> server.credits.addCreditsOnce(guest.code(), 10, grant));
                calls.add(() -> server.credits.addCreditsOnce(guest.code(), 10, grant));
            }
            atOnce(calls);
            assertEquals(95, bench.credits(account), "round " + round);
            assertEquals(0, bench.credits(guest.code()));
        }
    }

    // ---- At the same moment

    @Test
    void twoGuestsJoinOneAccount () throws Exception {
        for (int round = 0; round < 25; round++) {
            String person = bench.person("p" + round, Provider.APPLE, null);
            String account = bench.account("A" + round, person, 5);
            Guest one = bench.guest(20), two = bench.guest(300);
            List<Answer> answers = atOnce(List.of(() -> server.signIn(person, one.token()), () -> server.signIn(person, two.token())));
            assertTrue(answers.stream().allMatch(Answer::joined));
            assertEquals(325, bench.credits(account));
            isJoined(one.code(), account, 20);
            isJoined(two.code(), account, 300);
            assertEquals(Set.of(account, one.code(), two.code()), Set.copyOf(server.codes.of(account)));
        }
    }

    @Test
    void oneGuestJoinsOnlyOneOfTwoAccounts () throws Exception {
        for (int round = 0; round < 25; round++) {
            String anna = bench.person("a" + round, Provider.APPLE, null), ben = bench.person("b" + round, Provider.GOOGLE, null);
            String one = bench.account("A" + round, anna, 5), two = bench.account("B" + round, ben, 7);
            Guest guest = bench.guest(50);
            List<Answer> answers = atOnce(List.of(() -> server.signIn(anna, guest.token()), () -> server.signIn(ben, guest.token())));
            assertTrue(answers.stream().filter(Answer::joined).count() <= 1);
            assertEquals(62, bench.credits(one) + bench.credits(two));
            boolean isFirst = bench.credits(one) == 55;
            isJoined(guest.code(), isFirst ? one : two, 50);
            assertEquals(List.of(isFirst ? two : one), server.codes.of(isFirst ? two : one));
        }
    }

    @Test
    void aDoubleTapJoinsOnce () throws Exception {
        for (int round = 0; round < 25; round++) {
            String person = bench.person("p" + round, Provider.APPLE, null);
            String account = bench.account("A" + round, person, 5);
            Guest guest = bench.guest(50);
            Callable<Answer> tap = () -> server.signIn(person, guest.token());
            List<Answer> answers = atOnce(List.of(tap, tap, tap));
            assertEquals(55, bench.credits(account));
            isJoined(guest.code(), account, 50);
            assertTrue(answers.stream().allMatch(answer -> bench.isSignedIn(answer.token())));
        }
    }

    @Test
    void twoPhonesMakeOneAccountTogether () throws Exception {
        for (int round = 0; round < 25; round++) {
            String person = bench.person("p" + round, Provider.APPLE, "p" + round + "@example.com");
            Guest one = bench.guest(20), two = bench.guest(300);
            List<Answer> answers = atOnce(List.of(() -> server.signIn(person, one.token()), () -> server.signIn(person, one.token()),
                    () -> server.signIn(person, two.token()), () -> server.signIn(person, null)));
            Set<String> accounts = answers.stream().map(answer -> server.tokens.getUserFromToken(answer.token()).getCode()).collect(Collectors.toSet());
            assertEquals(1, accounts.size());
            String account = accounts.iterator().next();
            assertEquals(320, bench.credits(account), "all credits are in the one account");
            assertTrue(server.codes.of(account).containsAll(List.of(one.code(), two.code())));
        }
    }

    /** The same request a second time, between any two steps of the first */
    @Test
    void aSecondRequestCanComeAtAnyMoment () {
        int step = 0;
        for (boolean isBetween = true; isBetween; ) {
            String email = "p" + ++step + "@example.com", person = bench.person("p" + step, Provider.APPLE, email), code = "A" + step;
            bench.money.users.save(new User().setCode(code).setEmail(email));
            bench.mongo.insert(new UserCredit().setUserCode(code).setAvailable(5).setUtilised(0));
            Guest guest = bench.guest(50);
            List<Answer> answers = new ArrayList<>();
            Server slow = bench.new Server(step, () -> answers.add(server.signIn(person, guest.token())));
            answers.add(slow.signIn(person, guest.token()));
            for (Answer answer : answers) {
                assertTrue(bench.isSignedIn(answer.token()), "signed out by the other, before step " + step);
            }
            assertEquals(55, bench.credits(code), "before step " + step);
            isJoined(guest.code(), code, 50);
            isBetween = slow.isStopped;
        }
        assertTrue(step > 20, "only " + step + " steps");
    }

    /** The account is deleted between any two steps of a join */
    @Test
    void theAccountCanGoAwayAtAnyMoment () {
        int step = 0;
        for (boolean isBetween = true; isBetween; ) {
            String person = bench.person("p" + ++step, Provider.APPLE, null), code = bench.account("A" + step, person, 5);
            Guest guest = bench.guest(50);
            Server slow = bench.new Server(step, () -> server.leaving.start(code, null));
            Answer answer = slow.signIn(person, guest.token());
            isBetween = slow.isStopped;
            if (isBetween) {
                assertFalse(server.codes.isOpen(code));
            }
            UserDTO session = server.tokens.getUserFromToken(answer.token());
            // The guest went with the account, or it is free and has everything
            boolean wentToo = server.codes.of(code).contains(guest.code());
            if (!wentToo) {
                assertEquals(guest.code(), session.getCode(), "before step " + step);
                assertEquals(50, answer.me().credits());
            } else if (isBetween) {
                bench.money.clock.move(Duration.ofMinutes(11));
                server.leaving.sweep();
                assertFalse(bench.isSignedIn(guest.token()));
                assertFalse(session != null && List.of(code, guest.code()).contains(session.getCode()) && server.codes.isOpen(session.getCode()));
            }
        }
        assertTrue(step > 20, "only " + step + " steps");
    }

    // ---- The server stops

    @Test
    void aJoinThatStoppedAnywhereIsFinishedByTheNextTry () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 0);
        int all = 0;
        int step = 0;
        for (boolean isStopped = true; isStopped; ) {
            Guest guest = bench.guest(50);
            isStopped = stopsBefore(++step, guest);
            // Another crash in the middle of the repair
            stopsBefore(3 + step % 20, guest);
            Answer answer = server.signIn("anna", guest.token());
            all += 50;
            assertEquals(all, answer.me().credits(), "stopped before step " + step);
            bench.money.clock.move(Duration.ofMinutes(11));
            server.leaving.sweep();
            assertEquals(all, bench.allCredits(), "stopped before step " + step);
            isJoined(guest.code(), "A1", 50);
        }
        assertTrue(step > 15, "only " + step + " steps");
    }

    @Test
    void aJoinThatStoppedAnywhereIsFinishedByTheSweep () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 0);
        int all = 0;
        int step = 0;
        int untouched = 0;
        for (boolean isStopped = true; isStopped; ) {
            Guest guest = bench.guest(50);
            isStopped = stopsBefore(++step, guest);
            bench.money.clock.move(Duration.ofMinutes(9));
            server.leaving.sweep();
            boolean isBegun = bench.user(guest.code()).getJoinedTo() != null;
            boolean isWaiting = isBegun && bench.user(guest.code()).getJoinedAt() == null;
            if (isWaiting) {
                assertNotNull(bench.user(guest.code()).getSweepAt(), "it is left to the request for ten minutes");
            }
            bench.money.clock.move(Duration.ofMinutes(2));
            server.leaving.sweep();
            all += 50;
            assertEquals(all, bench.allCredits(), "stopped before step " + step);
            if (isBegun) {
                isJoined(guest.code(), "A1", 50);
            } else {
                untouched++;
                assertTrue(server.codes.isOpen(guest.code()));
                assertEquals(50, bench.credits(guest.code()));
            }
        }
        assertTrue(step > 15 && untouched > 0 && untouched < step - 8, untouched + " of " + step);
    }

    private boolean stopsBefore (int step, Guest guest) {
        return stops(() -> bench.new Server(step).signIn("anna", guest.token()));
    }

    @Test
    void becomingAnAccountCanStopAnywhere () {
        int step = 0;
        for (boolean isStopped = true; isStopped; ) {
            String person = bench.person("p" + ++step, Provider.APPLE, "p" + step + "@example.com");
            Guest guest = bench.guest(50);
            Server weak = bench.new Server(step);
            isStopped = stops(() -> weak.signIn(person, guest.token()));
            Answer answer = server.signIn(person, guest.token());
            assertEquals(50, answer.me().credits());
            assertEquals(guest.code(), server.tokens.getUserFromToken(answer.token()).getCode());
            assertEquals(1, bench.mongo.count(Query.query(Criteria.where("appleSubject").is("id-" + person)), User.class));
        }
        assertTrue(step > 8, "only " + step + " steps");
    }

    /** The account the guest wanted to join was deleted in between. Then the guest is free again and becomes a new one. */
    @Test
    void theAccountGoesAwayInTheMiddle () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        Guest guest = bench.guest(50);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(guest.code())),
                Update.update("joinedTo", "A1").set("sweepAt", new Date(0)), User.class);
        server.leaving.start("A1", null);
        Answer answer = server.signIn("anna", guest.token());
        assertFalse(answer.joined());
        assertEquals(50, answer.me().credits());
        assertEquals(guest.code(), server.tokens.getUserFromToken(answer.token()).getCode());
        assertTrue(server.codes.isOpen(guest.code()));
    }

    // ---- Email and strangers

    /** Old servers believed any email, so a stranger can sit in the account of somebody else. */
    @Test
    void theFirstConfirmedOwnerSignsStrangersOut () {
        bench.money.users.save(new User().setCode("A1").setEmail("Anna@Example.com"));
        String stranger = server.tokens.registerToken("A1").getAccessToken();
        bench.mongo.insert(new UserToken().setUserCode("A1").setAccessToken("old").setValidity(Long.MAX_VALUE));
        String other = server.tokens.registerToken(bench.money.user("B1", 1)).getAccessToken();

        String anna = server.signIn(bench.person("anna", Provider.APPLE, "anna@example.com"), null).token();
        assertEquals("A1", server.tokens.getUserFromToken(anna).getCode());
        assertEquals(List.of(false, false, true), List.of(bench.isSignedIn(stranger), bench.isSignedIn("old"), bench.isSignedIn(other)));
        // Only the first time
        String second = server.signIn("anna", null).token();
        assertTrue(bench.isSignedIn(anna) && bench.isSignedIn(second));
    }

    /** For the database these two are the same, like small and capital letters. */
    @Test
    void aLetterThatOnlyLooksTheSameIsAnotherEmail () {
        bench.money.users.save(new User().setCode("A1").setEmail("anna@example.com"));
        String stranger = server.signIn(bench.person("x", Provider.APPLE, "\uff41nna@example.com"), null).token();
        assertNotEquals("A1", server.tokens.getUserFromToken(stranger).getCode());
        assertNull(bench.user("A1").getAppleSubject());
    }

    @Test
    void strangersAreSignedOutWhereverTheServerStops () {
        int step = 0;
        for (boolean isStopped = true; isStopped; ) {
            String email = "p" + ++step + "@example.com";
            String person = bench.person("p" + step, Provider.APPLE, email);
            bench.money.users.save(new User().setCode("A" + step).setEmail(email));
            String stranger = server.tokens.registerToken("A" + step).getAccessToken();
            Server weak = bench.new Server(step);
            isStopped = stops(() -> weak.signIn(person, null));
            server.signIn(person, null);
            assertFalse(bench.isSignedIn(stranger), "stopped before step " + step);
        }
    }

    @Test
    void aDoubleTapDoesNotSignItselfOut () throws Exception {
        for (int round = 0; round < 25; round++) {
            String email = "p" + round + "@example.com";
            String person = bench.person("p" + round, Provider.APPLE, email);
            bench.money.users.save(new User().setCode("A" + round).setEmail(email));
            Callable<Answer> tap = () -> server.signIn(person, null);
            assertTrue(atOnce(List.of(tap, tap, tap)).stream().allMatch(answer -> bench.isSignedIn(answer.token())), "round " + round);
        }
    }

    /** An address can be given to somebody else. Only the id of Apple or Google says who somebody is. */
    @Test
    void theSameEmailWithAnotherIdIsAnotherPerson () {
        bench.account("A1", bench.person("anna", Provider.GOOGLE, "team@example.com"), 5);
        String ben = server.signIn(bench.person("ben", Provider.GOOGLE, "team@example.com"), null).token();
        assertNotEquals("A1", server.tokens.getUserFromToken(ben).getCode());
        assertEquals("id-anna", bench.user("A1").getGoogleSubject());
        // With the other provider the confirmed email is enough
        String anna = server.signIn(bench.person("anna2", Provider.APPLE, "team@example.com"), null).token();
        assertEquals("A1", server.tokens.getUserFromToken(anna).getCode());
        assertEquals("APPLE", bench.user("A1").getProvider());
    }

    @Test
    void theProofComesFirst () {
        Refusal form = assertThrows(Refusal.class, () -> server.signIn.signIn(bench.request(bench.person("anna", Provider.APPLE, null)).setProvider(null), null));
        assertEquals("form", form.getData().get("code"));
        assertTrue(bench.mongo.findAll(User.class).isEmpty());
    }

    @Test
    void theAnswerHasTheJobOfTheAccount () {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        bench.otherParts.registerSingleton("meJob", (MeJob) code -> code.equals("A1") ? Map.of("id", "a") : null);
        assertEquals(Map.of("id", "a"), server.signIn("anna", bench.guest(1).token()).me().job());
    }

    @Test
    void whoDeletedTheAccountStartsNewWithoutAGift () {
        bench.account("A1", bench.person("anna", Provider.APPLE, "anna@example.com"), 500);
        server.leaving.start("A1", null);
        Answer answer = server.signIn("anna", null);
        assertEquals(0, answer.me().credits());
        assertNotEquals("A1", server.tokens.getUserFromToken(answer.token()).getCode());
        assertEquals(500, bench.credits("A1"));
        assertNull(StoppedUsers.find(bench.mongo, List.of(server.tokens.getUserFromToken(answer.token()).getCode())));
    }

    /** Nobody gets free of a stop by deleting the account. */
    @Test
    void whoWasStoppedStaysStoppedAfterDeletingTheAccount () {
        bench.account("A1", bench.person("anna", Provider.APPLE, "anna@example.com"), 500);
        bench.mongo.insert(new StoppedUser().setUserCode("A1").setReason("spam").setAt(new Date()));
        String again = "A1";
        for (int i = 0; i < 2; i++) {
            server.leaving.start(again, null);
            again = server.tokens.getUserFromToken(server.signIn("anna", i == 0 ? null : bench.guest(1).token()).token()).getCode();
            assertEquals("spam", StoppedUsers.find(bench.mongo, List.of(again)).getReason());
        }
        // An admin allows it. Then it stays allowed
        bench.mongo.remove(Query.query(Criteria.where("_id").is(again)), StoppedUser.class);
        server.leaving.start(again, null);
        again = server.tokens.getUserFromToken(server.signIn("anna", null).token()).getCode();
        assertNull(StoppedUsers.find(bench.mongo, List.of(again)));
    }
}
