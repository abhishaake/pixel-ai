package com.av.pixel.notices;

import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.notices.NoticeBench.Parts;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.notices.NoticeBench.Request;
import com.av.pixel.offers.Offer;
import com.av.pixel.offers.OfferBench;
import com.av.pixel.offers.OfferPerson;
import com.av.pixel.offers.OfferSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static com.av.pixel.notices.NoticeBench.wants;
import static com.av.pixel.offers.OfferBench.BIG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** The one message on the day after an offer began. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OfferNoticesMongoTest {

    private static final String KOLKATA = "Asia/Kolkata", YORK = "America/New_York";

    private NoticeBench bench;
    private Parts server;

    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        server = bench.server;
        when(server.publisher.livePacks()).thenReturn(OfferBench.packs());
        bench.mongo.save(OfferBench.settings().setOn(true).setMessages(true));
        at(KOLKATA, "2027-01-10T18:17");
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void at (String zone, String time) {
        Instant moment = LocalDateTime.parse(time).atZone(ZoneId.of(zone)).toInstant();
        bench.clock.move(Duration.between(bench.clock.instant(), moment));
    }

    /** Somebody who said yes to ideas and offers, has an offer from now on, and saw it. @return its id */
    private String person (String code, String zone) {
        bench.user(code);
        phoneOf(code, code, zone, true, true);
        return offer(code);
    }

    private void phoneOf (String code, String name, String zone, boolean ideas, boolean offers) {
        server.devices.save(code, bench.session(code), wants(name).setZone(zone).setIdeas(ideas).setOffers(offers));
    }

    private String offer (String code) {
        server.offers.unfinished(code, BIG, 7200.0);
        server.offers.opened(code);
        Offer offer = server.offers.shown(List.of(code));
        server.offers.seen(code, offer.id(), true, false);
        return offer.id();
    }

    /** One look at all offers, and everything that comes of it. @return how many got something */
    private int look () {
        int before = bench.apple.got.size();
        choose(server);
        while (server.outbox.waiting() > 0 && server.turn()) {
            // It goes on at once
        }
        return bench.apple.got.size() - before;
    }

    private static void choose (Parts server) {
        server.offerNotices.begin();
        while (server.offerNotices.goOn()) {
            // Until the minute is over
        }
    }

    private void device (String name, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(phone(name))), change, Device.class);
    }

    private void change (Class<?> type, Update change) {
        bench.mongo.updateFirst(new Query(), change, type);
    }

    private Suggestion idea (String id) {
        Instant now = bench.clock.instant();
        return bench.mongo.insert(new Suggestion().setId(id).setTitle("New").setBody("Walk.").setLink("effect:a").setState(Suggestion.ON)
                .setFrom(Date.from(now.minus(Duration.ofDays(1)))).setTo(Date.from(now.plus(Duration.ofDays(30)))).setUpdated(Date.from(now)));
    }

    // ---- The message

    @Test
    void theMessageIsAsAppleAndTheAppWantIt () {
        String id = person("A1", KOLKATA);
        at(KOLKATA, "2027-01-11T10:00");
        assertEquals(1, look());
        Request request = bench.apple.got.getFirst();
        assertEquals("{\"aps\":{\"alert\":{\"title\":\"Your offer is still there\",\"body\":\"1,050 credits for less, until tomorrow, 6:17 pm.\"},\"sound\":\"default\","
                + "\"thread-id\":\"offers\"},\"kind\":\"offer\",\"idea\":\"" + id + "\",\"link\":\"page:credits\"}", request.text());
        assertFalse(request.text().contains("$") || request.text().contains("A1"));
        assertEquals("our.app alert 10", request.header("apns-topic") + " " + request.header("apns-push-type") + " " + request.header("apns-priority"));
        assertEquals(bench.clock.instant().plus(Duration.ofHours(10)).getEpochSecond(), Long.parseLong(request.header("apns-expiration")), "until 8 in the evening");
        OutboxRow row = bench.mongo.findById("offer:" + id + ":A1", OutboxRow.class);
        assertEquals(List.of("offer", id, "A1", "sent"), List.of(row.getKind(), row.getIdea(), row.getUserCode(), row.getState()));
        IdeaPerson person = bench.mongo.findById("A1", IdeaPerson.class);
        assertEquals(List.of("offer:" + id), person.getGiven());
        assertEquals(1, person.getUnopened());
        assertEquals(bench.clock.instant().plus(Ideas.WEEK), person.getNext().toInstant());
        assertEquals(0, look());
    }

    /** The day after an offer of 24 hours is also its last one. */
    @Test
    void appleDoesNotKeepItLongerThanTheOffer () {
        change(OfferSettings.class, Update.update("hours", 24));
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-11T17:00");
        assertEquals(1, look());
        assertTrue(bench.apple.got.getFirst().text().contains("1,050 credits for less, until today, 6:17 pm."));
        assertEquals(bench.clock.instant().plus(Duration.ofMinutes(77)).getEpochSecond(), Long.parseLong(bench.apple.got.getFirst().header("apns-expiration")));
    }

    @Test
    void theWordsForTheEnd () {
        String[][] cases = {{"2027-01-10T10:00", "2027-01-10T18:17", "today, 6:17 pm"}, {"2027-01-10T10:00", "2027-01-11T18:00", "tomorrow, 6 pm"},
                {"2027-01-10T23:59", "2027-01-11T00:00", "tomorrow, 12 am"}, {"2027-01-10T10:00", "2027-01-12T12:00", "Tuesday, 12 pm"},
                {"2027-01-10T10:00", "2027-01-16T00:05", "Saturday, 12:05 am"}, {"2026-12-29T10:00", "2027-01-05T09:30", "5 January, 9:30 am"},
                {"2026-12-31T10:00", "2027-01-01T01:01", "tomorrow, 1:01 am"}};
        for (String[] one : cases) {
            assertEquals(one[2], OfferNotices.when(zoned(one[0]), zoned(one[1])));
        }
    }

    private static ZonedDateTime zoned (String time) {
        return LocalDateTime.parse(time).atZone(ZoneId.of(KOLKATA));
    }

    // ---- When

    @Test
    void onlyOnTheNextDayBetweenTenAndEight () {
        int people = 0;
        // In New York the clocks go forward on 14 March 2027 and back on 7 November 2027
        for (String[] day : new String[][]{{KOLKATA, "2027-02-10", "2027-02-11"}, {YORK, "2027-03-13", "2027-03-14"}, {YORK, "2027-11-06", "2027-11-07"}}) {
            for (String[] hour : new String[][]{{"09:59", "0"}, {"10:00", "1"}, {"19:59", "1"}, {"20:00", "0"}, {"03:30", "0"}}) {
                String code = "P" + people++;
                at(day[0], day[1] + "T00:01");
                person(code, day[0]);
                at(day[0], day[1] + "T19:00");
                assertEquals(0, look(), "not on the same day");
                at(day[0], day[2] + "T" + hour[0]);
                assertEquals(Integer.parseInt(hour[1]), look(), day[2] + " " + hour[0]);
                bench.mongo.remove(new Query(), Device.class);
            }
        }
    }

    /** With an offer of 7 days it is still there two days later. The message is not. */
    @Test
    void notTwoDaysLater () {
        change(OfferSettings.class, Update.update("hours", 168));
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-12T11:00");
        assertEquals(0, look());
    }

    @Test
    void notInTheLastHour () {
        change(OfferSettings.class, Update.update("hours", 24));
        at(KOLKATA, "2027-01-10T12:00");
        person("A1", KOLKATA);
        person("B1", KOLKATA);
        at(KOLKATA, "2027-01-11T11:01");
        assertEquals(0, look());
        at(KOLKATA, "2027-01-11T11:00");
        assertEquals(2, look());
    }

    // ---- Who

    /** Each one alone is enough to stop it, when somebody is chosen and also right before it is sent. */
    @Test
    void whatStopsIt () {
        List<Runnable> before = List.of(
                () -> change(OfferSettings.class, Update.update("on", false)),
                () -> change(OfferSettings.class, Update.update("messages", false)),
                () -> bench.mongo.save(new Features.Switches().setIdeas(false)),
                () -> when(bench.content.isMakingOff()).thenReturn(true),
                () -> change(OfferPerson.class, new Update().unset("offer.seen")),
                () -> change(OfferPerson.class, Update.update("offer.end", "other")),
                () -> when(server.publisher.livePacks()).thenReturn(List.of()),
                () -> bench.mongo.save(new StoppedUser().setUserCode("A1").setReason("x").setAt(new Date())),
                () -> device("A1", Update.update("offers", null)),
                () -> device("A1", Update.update("zone", null)),
                () -> device("A1", Update.update("seenAt", Date.from(bench.clock.instant().minus(Duration.ofHours(11))))),
                () -> bench.mongo.getCollection("user_token").deleteMany(new org.bson.Document()));
        for (boolean isChosen : List.of(false, true)) {
            for (int i = 0; i < before.size(); i++) {
                tearDown();
                setUp();
                person("A1", KOLKATA);
                at(KOLKATA, "2027-01-11T11:00");
                if (isChosen) {
                    choose(server);
                    assertEquals(1, server.outbox.waiting());
                }
                before.get(i).run();
                assertEquals(0, look(), i + " " + isChosen);
                assertEquals(0, server.outbox.waiting(), i + " " + isChosen);
            }
        }
    }

    @Test
    void theLimitsOfTheIdeasCount () {
        List<Runnable> limits = List.of(
                () -> bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(Date.from(bench.clock.instant().plusSeconds(60)))),
                () -> bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setUnopened(3)),
                () -> device("A1", Update.update("planned", Date.from(bench.clock.instant().plus(Duration.ofDays(7))))));
        for (Runnable limit : limits) {
            tearDown();
            setUp();
            person("A1", KOLKATA);
            at(KOLKATA, "2027-01-11T11:00");
            limit.run();
            assertEquals(0, look());
        }
        bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setUnopened(2));
        device("A1", Update.update("planned", null));
        assertEquals(1, look());
    }

    /** Somebody who said yes when the words only spoke of ideas. */
    @Test
    void theOldYesIsForIdeasOnly () {
        bench.user("A1");
        phoneOf("A1", "A1", KOLKATA, true, false);
        offer("A1");
        idea("lantern");
        at(KOLKATA, "2027-01-11T11:00");
        assertEquals(0, look());
        server.lookForIdeas();
        assertEquals(1, server.outbox.waiting());
    }

    @Test
    void offersCountOnlyTogetherWithIdeas () {
        bench.user("A1");
        String session = bench.session("A1");
        assertFalse(server.devices.save("A1", session, wants("a")).offers());
        assertFalse(server.devices.save("A1", session, wants("a").setOffers(true)).offers());
        assertNull(bench.mongo.findAll(Device.class).getFirst().getOffers());
        assertFalse(server.devices.save("A1", session, wants("a").setIdeas(true)).offers());
        assertTrue(server.devices.save("A1", session, wants("a").setIdeas(true).setOffers(true)).offers());
        assertTrue(server.devices.read("A1", session).offers());
        assertFalse(server.devices.save("A1", session, wants("a").setIdeas(true)).offers(), "an older app on the same phone");
        assertNull(bench.mongo.findAll(Device.class).getFirst().getOffers());
    }

    /** The offer comes first, and then the week is over for ideas too. */
    @Test
    void theWorkerSendsTheOfferAndNoIdeaInTheSameWeek () {
        person("A1", KOLKATA);
        idea("lantern");
        at(KOLKATA, "2027-01-11T11:00");
        for (int i = 0; i < 200; i++) {
            server.turn();
            bench.clock.move(Duration.ofSeconds(1));
        }
        assertEquals(1, bench.apple.got.size());
        assertTrue(bench.apple.got.getFirst().text().contains("\"kind\":\"offer\""));
    }

    @Test
    void onlyThePhoneUsedLastOfThoseThatSaidYes () {
        person("A1", KOLKATA);
        phoneOf("A1", "other", KOLKATA, true, true);
        phoneOf("A1", "third", KOLKATA, true, false);
        device("A1", Update.update("seenAt", Date.from(bench.clock.instant().minus(Duration.ofHours(3)))));
        device("other", Update.update("seenAt", Date.from(bench.clock.instant().minus(Duration.ofHours(2)))));
        at(KOLKATA, "2027-01-11T11:00");
        assertEquals(1, look());
        assertEquals(phone("other"), bench.apple.got.getFirst().phone());
    }

    // ---- Stops, several servers, many people

    @Test
    void severalServersSendOne () throws Exception {
        for (int i = 0; i < 20; i++) {
            person("A" + i, KOLKATA);
        }
        at(KOLKATA, "2027-01-11T11:00");
        Parts other = new Parts(bench.mongo, new JobStore(bench.mongo), NoticeBench.push(bench.apple, bench.clock), bench.clock, bench.content);
        when(other.publisher.livePacks()).thenReturn(OfferBench.packs());
        atOnce(List.<Callable<Object>>of(() -> {
            choose(server);
            return true;
        }, () -> {
            choose(other);
            return true;
        }));
        assertEquals(20, server.outbox.waiting());
        look();
        assertEquals(20, bench.apple.got.size());
    }

    /** The week began and the server stopped before the message was written. Better none than two. */
    @Test
    void aStopInBetweenLosesIt () {
        String id = person("A1", KOLKATA);
        at(KOLKATA, "2027-01-11T11:00");
        bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setGiven(List.of("offer:" + id)));
        assertEquals(0, look());
    }

    @Test
    void itIsGivenUpAfterAnHour () {
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-11T11:00");
        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        choose(server);
        bench.run(server, Duration.ofMinutes(70));
        bench.apple.answers = request -> Reply.OK;
        bench.apple.got.clear();
        bench.run(server, Duration.ofMinutes(10));
        assertEquals(0, bench.apple.got.size());
        assertEquals(OutboxRow.GIVEN_UP, bench.mongo.findAll(OutboxRow.class).getFirst().getState());
    }

    @Test
    void atMost200InAMinuteAndNobodyIsLeftOut () {
        for (int i = 0; i < 210; i++) {
            person("A" + i, KOLKATA);
        }
        at(KOLKATA, "2027-01-11T11:00");
        choose(server);
        assertEquals(200, server.outbox.waiting());
        choose(server);
        assertEquals(210, server.outbox.waiting());
    }

    // ---- Tapped

    @Test
    void aTapForgetsTheUnopenedOnes () {
        String id = person("A1", KOLKATA);
        String unsent = person("B1", KOLKATA);
        at(KOLKATA, "2027-01-11T11:00");
        device("B1", Update.update("offers", null));
        look();
        bench.mongo.save(new IdeaPerson().setId("B1").setUserCode("B1").setNext(new Date(0)).setUnopened(2));
        assertFalse(server.offerNotices.opened("B1", id));
        assertFalse(server.offerNotices.opened("B1", unsent));
        assertEquals(2, bench.mongo.findById("B1", IdeaPerson.class).getUnopened());
        assertEquals(1, bench.mongo.findById("A1", IdeaPerson.class).getUnopened());
        assertFalse(server.ideas.opened("A1", id), "it is no idea");
        assertTrue(server.offerNotices.opened("A1", id));
        assertFalse(server.offerNotices.opened("A1", id));
        assertEquals(0, bench.mongo.findById("A1", IdeaPerson.class).getUnopened());
    }
}
