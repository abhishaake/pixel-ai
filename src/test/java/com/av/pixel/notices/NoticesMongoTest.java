package com.av.pixel.notices;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Identities;
import com.av.pixel.accounts.Join;
import com.av.pixel.accounts.Leaving;
import com.av.pixel.apple.AppleSignIn;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.UserFiles;
import com.av.pixel.library.OldItems;
import com.av.pixel.notices.Devices.View;
import com.av.pixel.notices.NoticeBench.Parts;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.notices.NoticeBench.Request;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.service.impl.UserTokenServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static com.av.pixel.notices.NoticeBench.wants;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Messages about finished items. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class NoticesMongoTest {

    private NoticeBench bench;
    private Parts server;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        server = bench.server;
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(logs);
        bench.user("A1");
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(logs);
        bench.close();
    }

    private List<String> log () {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private long critical () {
        return log().stream().filter(line -> line.contains("[CRITICAL]")).count();
    }

    private void change (Job job, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(job.getId())), change, Job.class);
    }

    private void user (String code, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), change, User.class);
    }

    private boolean isKnown (String phone) {
        return bench.mongo.findById(phone(phone), Device.class) != null;
    }

    // ---- The message itself

    @Test
    void theMessageIsAsAppleAndTheAppWantIt () {
        bench.signedIn("A1", "phone");
        Job job = bench.item("A1", "0b0c6f0e-6a3e-4f5e-9f55-0b4d3c2a1f00", Outcome.DONE);
        assertTrue(server.turn(), "it is written down");
        assertNull(bench.mongo.findById(job.getId(), Job.class).getTell());
        assertEquals(0, bench.apple.got.size(), "an open app has 3 seconds to say that the item was seen");
        bench.run();

        assertEquals(1, bench.apple.got.size());
        Request request = bench.apple.got.getFirst();
        assertEquals(phone("phone"), request.phone());
        assertEquals("{\"aps\":{\"alert\":{\"title\":\"Birthday Wish is ready\",\"body\":\"Tap to watch it.\"},\"sound\":\"default\",\"badge\":1,\"thread-id\":\"items\"},"
                + "\"kind\":\"ready\",\"job\":\"0b0c6f0e-6a3e-4f5e-9f55-0b4d3c2a1f00\"}", request.text());
        assertEquals("our.app alert 10", request.header("apns-topic") + " " + request.header("apns-push-type") + " " + request.header("apns-priority"));
        assertEquals(bench.clock.instant().plus(Duration.ofHours(24)).getEpochSecond(), Long.parseLong(request.header("apns-expiration")), 5);
        assertTrue(request.header("apns-collapse-id").matches("[0-9a-f]{32}"));
        assertTrue(request.header("apns-id").matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"));
        assertTrue(request.header("authorization").startsWith("bearer "));
        assertEquals(OutboxRow.SENT, bench.state(job));
        assertNotNull(bench.row(job).getSentAt());
    }

    @Test
    void eachKindOfEndHasItsWords () {
        bench.signedIn("A1", "phone");
        change(bench.item("A1", "a", Outcome.DONE), Update.update("kind", "image").set("title", "T".repeat(60)));
        change(bench.item("A1", "b", Outcome.FAILED), Update.update("seen", null));
        change(bench.item("A1", "c", Outcome.REFUSED), Update.update("free", true).set("credits", 0));
        bench.run();
        assertEquals(Set.of("ready|" + "T".repeat(39) + "… is ready|Tap to see it.", "failed|That one didn’t work|Your 260 credits are back.",
                "failed|That one didn’t work|No credits were used."), words());

        bench.mongo.insert(new Messages.Saved().setTexts(Map.of("readyTitle", "Look: {effect}", "readyVideo", " ")));
        bench.apple.got.clear();
        change(bench.item("A1", "d", Outcome.DONE), Update.update("title", "The {credits} dance"));
        bench.run();
        assertEquals(Set.of("ready|Look: The {credits} dance|Tap to watch it."), words());
    }

    private Set<String> words () {
        Set<String> words = new HashSet<>();
        bench.apple.got.forEach(request -> words.add(request.body().path("kind").asText() + "|" + request.body().at("/aps/alert/title").asText()
                + "|" + request.body().at("/aps/alert/body").asText()));
        return words;
    }

    // ---- Once

    @Test
    void twoServersSendOneMessage () throws Exception {
        List<Job> items = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            bench.signedIn(bench.user("U" + i), "phone" + i);
            items.add(bench.item("U" + i, "item", Outcome.DONE));
        }
        Parts other = bench.server();
        bench.clock.move(Duration.ofSeconds(4));
        Callable<Object> work = () -> {
            while (server.turn()) {
                // It goes on at once
            }
            return true;
        };
        Callable<Object> same = () -> {
            while (other.turn()) {
                // It goes on at once
            }
            return true;
        };
        atOnce(List.of(work, same));
        bench.run();
        assertEquals(50, bench.apple.got.size());
        assertEquals(50, bench.apple.got.stream().map(Request::phone).distinct().count());
        items.forEach(item -> assertEquals(OutboxRow.SENT, bench.state(item)));
    }

    @Test
    void aPhoneThatAlreadyGotItIsNotAskedAgain () {
        bench.signedIn("A1", "good");
        bench.clock.move(Duration.ofSeconds(1));
        bench.signedIn("A1", "bad");
        bench.apple.answers = request -> request.phone().equals(phone("bad")) ? Reply.no(503, "ServiceUnavailable") : Reply.OK;
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run(server, Duration.ofSeconds(60));
        assertEquals(1, count("good"));
        assertTrue(count("bad") > 2);
        bench.apple.answers = request -> Reply.OK;
        bench.run();
        assertEquals(OutboxRow.SENT, bench.state(job));
        assertEquals(1, count("good"));
        assertEquals(1, bench.apple.got.stream().filter(request -> request.phone().equals(phone("bad"))).map(request -> request.header("apns-id")).distinct().count());
    }

    private long count (String phone) {
        return bench.apple.got.stream().filter(request -> request.phone().equals(phone(phone))).count();
    }

    // ---- When nobody has to hear it

    @Test
    void anItemThatWasSeenSaysNothing () {
        bench.signedIn("A1", "phone");
        Job seen = bench.item("A1", "seen", Outcome.DONE), deleted = bench.item("A1", "deleted", Outcome.DONE), gone = bench.item("A1", "gone", Outcome.DONE);
        while (server.turn()) {
            // All three are written down
        }
        change(seen, Update.update("seen", new Date()));
        change(deleted, Update.update("deleted", new Date()));
        bench.mongo.remove(Query.query(Criteria.where("_id").is(gone.getId())), Job.class);
        bench.run();
        for (Job job : List.of(seen, deleted, gone)) {
            assertEquals(OutboxRow.NOT_NEEDED, bench.state(job));
        }
        bench.mongo.insert(new Features.Switches().setReady(false));
        Job off = bench.item("A1", "off", Outcome.DONE);
        bench.run();
        assertEquals(OutboxRow.NOT_NEEDED, bench.state(off));
        assertEquals(0, bench.apple.got.size());
    }

    @Test
    void itIsGivenUpAfterAnHour () {
        bench.signedIn("A1", "phone");
        bench.apple.answers = request -> Reply.no(500, "InternalServerError");
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run(server, Duration.ofMinutes(59));
        assertEquals(OutboxRow.WAITING, bench.state(job));
        int before = bench.apple.got.size();
        assertTrue(before > 10 && before < 30, "the pauses grow: " + before);
        bench.run(server, Duration.ofMinutes(10));
        assertEquals(OutboxRow.GIVEN_UP, bench.state(job));

        // One from before this server was switched off for a long time
        bench.apple.answers = request -> Reply.OK;
        bench.apple.got.clear();
        Job old = bench.item("A1", "old", Outcome.DONE);
        bench.clock.move(Duration.ofMinutes(61));
        bench.run();
        assertEquals(OutboxRow.GIVEN_UP, bench.state(old));
        assertEquals(0, bench.apple.got.size());
    }

    // ---- Whose phone it is

    @Test
    void afterSigningOutNothingArrives () {
        UserTokenServiceImpl tokens = new UserTokenServiceImpl(bench.money.repositories.getRepository(UserTokenRepository.class), bench.money.users, bench.mongo);
        String out = bench.signedIn("A1", "phone");
        tokens.expireToken(out);
        nothingFor("A1", "a");

        bench.signedIn("A1", "phone");
        bench.mongo.updateMulti(new Query(), Update.update("validity", bench.clock.millis() - 1), UserToken.class);
        nothingFor("A1", "b");

        // The same phone in the hands of somebody else
        bench.signedIn("A1", "phone");
        bench.signedIn(bench.user("B1"), "phone");
        assertEquals("B1", bench.mongo.findById(phone("phone"), Device.class).getUserCode());
        nothingFor("A1", "c");
        Job others = bench.item("B1", "d", Outcome.DONE);
        bench.run();
        assertEquals(OutboxRow.SENT, bench.state(others));
    }

    private void nothingFor (String userCode, String name) {
        Job job = bench.item(userCode, name, Outcome.DONE);
        bench.run();
        assertTrue(Set.of(OutboxRow.NOBODY, OutboxRow.NOT_NEEDED).contains(bench.state(job)), bench.state(job));
        assertEquals(0, bench.apple.got.size());
    }

    @Test
    void theAccountGetsWhatTheGuestMade () {
        UserTokenServiceImpl tokens = new UserTokenServiceImpl(bench.money.repositories.getRepository(UserTokenRepository.class), bench.money.users, bench.mongo);
        bench.user("G1");
        user("G1", Update.update("guest", true));
        bench.money.userCredits.createNewUserCredit("A1");
        bench.signedIn("G1", "phone");
        bench.signedIn("A1", "tablet");
        Job job = bench.item("G1", "a", Outcome.DONE);
        assertEquals(Join.Result.JOINED, new Join(bench.mongo, bench.money.userCredits, tokens).join("G1", "A1"));
        bench.run();
        assertEquals(List.of(phone("tablet")), bench.apple.got.stream().map(Request::phone).toList(), "the session of the guest is over");
        assertEquals(OutboxRow.SENT, bench.state(job));
    }

    @Test
    void whoLeavesHearsNothingMore () {
        UserTokenServiceImpl tokens = new UserTokenServiceImpl(bench.money.repositories.getRepository(UserTokenRepository.class), bench.money.users, bench.mongo);
        Codes codes = new Codes(bench.mongo);
        Join join = new Join(bench.mongo, bench.money.userCredits, tokens);
        Leaving leaving = new Leaving(bench.mongo, codes, new Identities(bench.mongo, bench.money.users), join, tokens, mock(UserFiles.class), mock(OldItems.class),
                mock(AppleSignIn.class));
        bench.signedIn("A1", "phone");
        Job job = bench.item("A1", "a", Outcome.DONE);
        server.turn();
        leaving.start("A1", null);
        bench.run();
        assertEquals(OutboxRow.NOT_NEEDED, bench.state(job));
        assertEquals(0, bench.apple.got.size());
        leaving.sweep();
        assertFalse(isKnown("phone"));
        assertNull(bench.row(job));
    }

    @Test
    void yesInTheLastSecond () {
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run();
        assertEquals(OutboxRow.NOBODY, bench.state(job));
        bench.clock.move(Duration.ofSeconds(5));
        String session = bench.session("A1");
        server.devices.save("A1", session, wants("phone").setWork(false));
        bench.run();
        assertEquals(OutboxRow.NOBODY, bench.state(job));
        server.devices.save("A1", session, wants("phone"));
        bench.run();
        assertEquals(OutboxRow.SENT, bench.state(job));
        assertEquals(1, bench.apple.got.size());

        Job late = bench.item("A1", "b", Outcome.DONE);
        server.devices.delete(session);
        bench.run();
        bench.clock.move(Duration.ofMinutes(10));
        server.devices.save("A1", session, wants("phone"));
        bench.run();
        assertEquals(OutboxRow.NOBODY, bench.state(late), "that was too long ago");
        assertEquals(1, bench.apple.got.size());
    }

    /** The phone is saved while the server has just seen that there is none. */
    @Test
    void yesWhileTheServerIsLooking () {
        Job job = bench.item("A1", "a", Outcome.DONE);
        server.turn();
        bench.clock.move(Duration.ofSeconds(4));
        OutboxRow row = server.outbox.claim();
        assertEquals(List.of(), server.devices.forWork(List.of("A1")));
        bench.signedIn("A1", "phone");
        server.outbox.nobody(row);
        assertEquals(OutboxRow.WAITING, bench.state(job));
        bench.run();
        assertEquals(OutboxRow.SENT, bench.state(job));
    }

    // ---- What Apple can say

    @Test
    void aPhoneThatIsGoneIsForgotten () {
        for (Reply gone : List.of(Reply.no(400, "BadDeviceToken"), Reply.no(400, "DeviceTokenNotForTopic"), gone("Unregistered", 0), gone("ExpiredToken", 0),
                Reply.no(410, "Unregistered"))) {
            bench.signedIn("A1", "phone");
            bench.clock.move(Duration.ofMinutes(1));
            Reply reply = gone.body().contains("timestamp") ? gone(gone.body().contains("Expired") ? "ExpiredToken" : "Unregistered", bench.clock.millis()) : gone;
            bench.apple.answers = request -> reply;
            Job job = bench.item("A1", "a" + bench.clock.millis(), Outcome.DONE);
            bench.run();
            assertFalse(isKnown("phone"), gone.toString());
            assertEquals(OutboxRow.NOBODY, bench.state(job));
        }
        assertEquals(5, bench.apple.got.size());
        assertEquals(0, critical());
    }

    private static Reply gone (String reason, long since) {
        return new Reply(410, "{\"reason\":\"" + reason + "\",\"timestamp\":" + since + "}");
    }

    @Test
    void aPhoneThatCameBackSinceThenStays () {
        long since = bench.clock.millis();
        bench.clock.move(Duration.ofMinutes(1));
        bench.signedIn("A1", "phone");
        bench.apple.answers = request -> bench.apple.got.size() < 3 ? gone("Unregistered", since) : Reply.OK;
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run();
        assertTrue(isKnown("phone"));
        assertEquals(OutboxRow.SENT, bench.state(job));
        assertEquals(3, bench.apple.got.size());
    }

    @Test
    void whenOurKeyIsWrongNoPhoneIsForgotten () {
        bench.signedIn("A1", "phone");
        bench.clock.move(Duration.ofSeconds(1));
        bench.signedIn("A1", "tablet");
        bench.apple.answers = request -> Reply.no(403, "InvalidProviderToken");
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run(server, Duration.ofMinutes(59));
        assertTrue(isKnown("phone") && isKnown("tablet"));
        assertEquals(OutboxRow.WAITING, bench.state(job));
        assertEquals(1, critical());
        assertTrue(log().contains("[CRITICAL] Apple does not accept our key for messages: InvalidProviderToken"));
        List<String> tokens = bench.apple.got.stream().map(request -> request.header("authorization")).distinct().toList();
        assertTrue(tokens.size() >= 2 && tokens.size() <= 3, "a new one at most every 20 minutes: " + tokens.size());
        assertEquals(1, bench.apple.got.stream().map(Request::phone).distinct().count(), "the others would hear the same");
        assertTrue(bench.apple.got.size() < 20);
    }

    @Test
    void whatAppleCannotDoNowIsTriedAgain () {
        bench.signedIn("A1", "phone");
        for (Reply reply : new Reply[]{Reply.no(429, "TooManyRequests"), Reply.no(500, "InternalServerError"), Reply.no(503, "Shutdown"), new Reply(502, "<html>"), null}) {
            bench.apple.got.clear();
            bench.apple.answers = request -> bench.apple.got.size() < 3 ? reply : Reply.OK;
            Job job = bench.item("A1", "a" + bench.clock.millis(), Outcome.DONE);
            bench.run();
            assertEquals(OutboxRow.SENT, bench.state(job), String.valueOf(reply));
            assertEquals(3, bench.apple.got.size());
            assertTrue(isKnown("phone"));
        }
        assertEquals(0, critical());
    }

    @Test
    void whatAppleNeverTakesIsNotTriedAgain () {
        bench.signedIn("A1", "phone");
        bench.apple.answers = request -> Reply.no(413, "PayloadTooLarge");
        Job job = bench.item("A1", "a", Outcome.DONE);
        bench.run();
        assertEquals(OutboxRow.FAILED, bench.state(job));
        assertEquals(1, bench.apple.got.size());
        assertEquals(1, critical());
        assertTrue(log().contains("[CRITICAL] Apple refuses a message: PayloadTooLarge"));
        assertTrue(isKnown("phone"));

        // Its answer is never repeated as it is
        bench.apple.answers = request -> Reply.no(400, "no " + request.phone());
        bench.item("A1", "b", Outcome.DONE);
        bench.run();
        assertTrue(log().contains("[CRITICAL] Apple refuses a message: Http400"));
    }

    // ---- Nothing private

    @Test
    void aMessageHoldsNothingPrivate () {
        user("A1", Update.update("email", "secret-anna@example.com").set("firstName", "Secretanna"));
        bench.signedIn("A1", "phone");
        Job job = bench.item("A1", "0b0c6f0e-6a3e-4f5e-9f55-0b4d3c2a1f00", Outcome.DONE);
        change(job, Update.update("photos", Map.of("photo", "secret-photo")).set("request", "secret-request").set("resultKey", "user/re/secret.mp4")
                .set("posterKey", "user/re/secret.jpg").set("clips", Map.of("a", "secret-clip")).set("effect", "secret-effect")
                .set("normal", List.of(Map.of("prompt", "secret-prompt"))));
        bench.apple.answers = request -> switch (bench.apple.got.size()) {
            case 1 -> Reply.no(403, "ExpiredProviderToken");
            case 2 -> null;
            case 3 -> Reply.no(500, request.phone());
            default -> Reply.OK;
        };
        bench.run();
        assertEquals(OutboxRow.SENT, bench.state(job));
        for (Request request : bench.apple.got) {
            assertTrue(request.header("apns-collapse-id").getBytes().length <= 64);
            Map<String, String> headers = new java.util.TreeMap<>(request.headers());
            // Signed, so any letters can be in it. Its content is looked at in ApplePushTest
            headers.remove("authorization");
            for (String all : List.of(request.text(), headers.toString())) {
                assertFalse(all.toLowerCase().contains("secret"), all);
                assertFalse(all.contains("A1"), all);
            }
        }
        String token = phone("phone");
        assertFalse(log().isEmpty());
        assertTrue(log().stream().noneMatch(line -> line.contains(token)), log().toString());
        assertTrue(logs.list.stream().allMatch(line -> line.getThrowableProxy() == null));
        assertFalse(bench.mongo.findById(token, Device.class).toString().contains(token));
        assertFalse(wants("phone").toString().contains(token));
    }

    // ---- PUT, GET and DELETE of a phone

    @Test
    void thePhoneOfThisSession () {
        String session = bench.session("A1");
        assertEquals(new View(true, false, false, false, null, "A1"), server.devices.read("A1", session));
        long planned = bench.clock.millis() + 1000;
        assertEquals(new View(true, true, true, false, null, "A1"), server.devices.save("A1", session, wants("phone").setIdeas(true).setPlanned(planned)));
        assertEquals(new View(true, true, true, false, null, "A1"), server.devices.read("A1", session));
        Device phone = bench.mongo.findById(phone("phone"), Device.class);
        assertEquals("Asia/Kolkata en 8.0.0 " + planned, phone.getZone() + " " + phone.getLang() + " " + phone.getVersion() + " " + phone.getPlanned().getTime());

        Instant next = bench.clock.instant().plus(Duration.ofDays(3));
        bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(Date.from(next)));
        assertEquals(new View(true, true, false, false, next.toEpochMilli(), "A1"), server.devices.save("A1", session, wants("phone").setZone("Mars/Base").setVersion("<b>")));
        phone = bench.mongo.findById(phone("phone"), Device.class);
        assertTrue(phone.getZone() == null && phone.getVersion() == null && phone.getPlanned() == null && phone.getIdeas() == null);
        bench.clock.move(Duration.ofDays(3));
        assertNull(server.devices.read("A1", session).nextIdea());
        assertEquals(bench.clock.instant(), bench.mongo.findById(phone("phone"), Device.class).getSeenAt().toInstant());

        String other = bench.signedIn("A1", "tablet");
        server.devices.delete(session);
        server.devices.delete(session);
        assertFalse(isKnown("phone"));
        assertTrue(isKnown("tablet"));
        assertFalse(server.devices.read("A1", session).work());
        assertTrue(server.devices.read("A1", other).work());
        assertThrows(AuthenticationException.class, () -> server.devices.save("A1", "no-session", wants("phone")));
    }

    @Test
    void aWrongAddressIsRefused () {
        String session = bench.session("A1");
        for (String wrong : new String[]{null, "", "a".repeat(63), "a".repeat(201), "A".repeat(64), "g".repeat(64), "../../" + "a".repeat(64), "a".repeat(64) + "\n"}) {
            Refusal refusal = assertThrows(Refusal.class, () -> server.devices.save("A1", session, wants("phone").setToken(wrong)));
            assertEquals("400 token", refusal.getStatus().value() + " " + refusal.getData().get("code"));
        }
        server.devices.save("A1", session, wants("phone").setToken("a".repeat(200)));
        assertEquals(1, bench.mongo.findAll(Device.class).size());
    }

    @Test
    void aNewAddressTakesThePlaceOfTheOldAndTenAreTheMost () throws Exception {
        String session = bench.signedIn("A1", "old");
        bench.clock.move(Duration.ofSeconds(1));
        server.devices.save("A1", session, wants("new"));
        assertFalse(isKnown("old"));
        for (int i = 0; i < 12; i++) {
            bench.clock.move(Duration.ofSeconds(1));
            bench.signedIn("A1", "phone" + i);
        }
        assertEquals(Devices.MOST, bench.mongo.findAll(Device.class).size());
        assertTrue(isKnown("phone11") && !isKnown("new"));

        List<Callable<View>> same = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String user = bench.user("S" + i), token = bench.session(user);
            same.add(() -> server.devices.save(user, token, wants("shared")));
        }
        assertEquals(8, atOnce(same).size());
        assertTrue(isKnown("shared"), "one phone, whoever was last");
    }

    // ---- The thread

    @Test
    void theThreadSendsAndStops () throws Exception {
        bench.signedIn("A1", "phone");
        Parts parts = bench.server();
        parts.worker.start();
        parts.worker.start();
        try {
            assertEquals(1, Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().equals("notice-worker")).count());
            Job job = bench.item("A1", "a", Outcome.DONE);
            for (int i = 0; i < 200 && !OutboxRow.SENT.equals(bench.state(job)); i++) {
                bench.clock.move(Duration.ofSeconds(1));
                parts.notices.wake();
                Thread.sleep(50);
            }
            assertEquals(OutboxRow.SENT, bench.state(job));
        } finally {
            parts.worker.stop();
        }
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(thread -> thread.getName().equals("notice-worker")));
        Parts without = new Parts(bench.mongo, null, NoticeBench.withoutKey(), bench.clock);
        without.worker.start();
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(thread -> thread.getName().equals("notice-worker")));
        assertNotEquals(0, bench.apple.got.size());
    }
}
