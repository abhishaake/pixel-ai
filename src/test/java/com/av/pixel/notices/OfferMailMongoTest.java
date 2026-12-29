package com.av.pixel.notices;

import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.notices.NoticeBench.Parts;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.notices.OfferMail.Person;
import com.av.pixel.notices.OfferMail.View;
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
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static com.av.pixel.notices.NoticeBench.wants;
import static com.av.pixel.offers.OfferBench.BIG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** Messages about a lower price that somebody sends from the admin page. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OfferMailMongoTest {

    private static final String KOLKATA = "Asia/Kolkata", YORK = "America/New_York";

    private NoticeBench bench;
    private Parts server;

    /** Messages by themselves are off, as they are from the beginning. */
    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        server = bench.server;
        when(server.publisher.livePacks()).thenReturn(OfferBench.packs());
        bench.mongo.save(OfferBench.settings().setOn(true));
        at("2027-01-10T18:17");
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void at (String time) {
        bench.clock.move(Duration.between(bench.clock.instant(), moment(time)));
    }

    private static Instant moment (String time) {
        return LocalDateTime.parse(time).atZone(ZoneId.of(KOLKATA)).toInstant();
    }

    /** Somebody who said yes to offers and closed the window two hours ago. The app was not opened again. */
    private void almost (String code, String zone) {
        bench.user(code);
        server.devices.save(code, bench.session(code), wants(code).setZone(zone).setIdeas(true).setOffers(true));
        server.offers.unfinished(code, BIG, 7200.0);
    }

    private Offer shown (String code) {
        return server.offers.shown(List.of(code));
    }

    private Person only () {
        List<Person> people = server.mail.view().people();
        assertEquals(1, people.size());
        return people.getFirst();
    }

    private String state () {
        return only().state();
    }

    /** Everything that waits and is due. @return how many Apple got */
    private int deliver () {
        int before = bench.apple.got.size();
        for (int i = 0; i < 300 && server.turn(); i++) {
            // It goes on at once
        }
        return bench.apple.got.size() - before;
    }

    private void device (String name, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(phone(name))), change, Device.class);
    }

    private void change (Class<?> type, Update change) {
        bench.mongo.updateFirst(new Query(), change, type);
    }

    // ---- The message

    @Test
    void whoAlmostBoughtGetsAnOfferWithTheMessage () {
        almost("A1", KOLKATA);
        assertEquals(new Person("A1", BIG, 1050, moment("2027-01-10T16:17").toEpochMilli(), null, "ready", null), only());
        assertNull(shown("A1"), "looking gives nothing");
        View after = server.mail.send(List.of("A1"));
        assertEquals(List.of(1, 0), List.of(after.sent(), after.later()));
        assertEquals("waiting", after.people().getFirst().state());
        assertEquals(1, deliver());
        String id = shown("A1").id();
        assertEquals("{\"aps\":{\"alert\":{\"title\":\"Price drop for you\",\"body\":\"1,050 credits for less, until Tuesday, 6:17 pm.\"},\"sound\":\"default\","
                + "\"thread-id\":\"offers\"},\"kind\":\"offer\",\"idea\":\"" + id + "\",\"link\":\"page:credits\"}", bench.apple.got.getFirst().text());
        assertEquals(new Person("A1", BIG, 1050, null, moment("2027-01-12T18:17").toEpochMilli(), "sent", null), only());
        assertTrue(server.offerNotices.opened("A1", id));
        assertEquals("opened", state());
        AdminLogEntry line = bench.mongo.findAll(AdminLogEntry.class).getLast();
        assertEquals("send offer messages: 1 now, 0 in the morning", line.getAction() + ": " + line.getDetail());
    }

    /** Also on the day on which they were here, and without having seen the card. */
    @Test
    void whoHasAnOfferKeepsItsEnd () {
        almost("A1", KOLKATA);
        server.offers.opened("A1");
        Offer before = shown("A1");
        at("2027-01-10T19:30");
        server.mail.send(List.of("A1"));
        assertEquals(1, deliver());
        assertEquals(List.of(before.id(), before.until()), List.of(shown("A1").id(), shown("A1").until()));
    }

    // ---- Only once

    @Test
    void notTwiceAndNotByItselfToo () {
        almost("A1", KOLKATA);
        server.mail.send(List.of("A1", "A1"));
        assertEquals(1, deliver());
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        server.offers.seen("A1", shown("A1").id(), true, false);
        change(OfferSettings.class, Update.update("messages", true));
        at("2027-01-11T11:00");
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        server.offerNotices.begin();
        assertFalse(server.offerNotices.goOn());
        assertEquals(0, deliver());
    }

    @Test
    void afterOneByItselfNoSecondOne () {
        change(OfferSettings.class, Update.update("messages", true));
        almost("A1", KOLKATA);
        server.offers.opened("A1");
        server.offers.seen("A1", shown("A1").id(), true, false);
        at("2027-01-11T11:00");
        server.offerNotices.begin();
        server.offerNotices.goOn();
        assertEquals(1, deliver());
        assertTrue(bench.apple.got.getFirst().text().contains("Your offer is still there"));
        assertEquals("sent", state());
        assertEquals(0, server.mail.send(List.of("A1")).sent());
    }

    @Test
    void whileTheSwitchIsOffNoneGoesOutByItself () {
        almost("A1", KOLKATA);
        server.offers.opened("A1");
        server.offers.seen("A1", shown("A1").id(), true, false);
        at("2027-01-11T11:00");
        server.offerNotices.begin();
        server.offerNotices.goOn();
        assertEquals(0, deliver());
        assertEquals("ready", state());
    }

    @Test
    void twoServersAtOnceSendOne () throws Exception {
        List<String> people = IntStream.range(0, 20).mapToObj(i -> "A" + i).toList();
        people.forEach(code -> almost(code, KOLKATA));
        Parts other = new Parts(bench.mongo, new JobStore(bench.mongo), NoticeBench.push(bench.apple, bench.clock), bench.clock, bench.content);
        when(other.publisher.livePacks()).thenReturn(OfferBench.packs());
        List<Integer> sent = new ArrayList<>();
        atOnce(List.<Callable<Object>>of(() -> server.mail.send(people).sent(), () -> other.mail.send(people).sent())).forEach(one -> sent.add((Integer) one));
        assertEquals(20, sent.stream().mapToInt(Integer::intValue).sum());
        assertEquals(20, deliver());
    }

    // ---- When

    @Test
    void atNightItWaitsUntilTenInTheMorning () {
        almost("A1", YORK);
        at("2027-01-11T09:45");
        // In New York it is 23:15 on the day before
        long ten = LocalDateTime.parse("2027-01-11T10:00").atZone(ZoneId.of(YORK)).toInstant().toEpochMilli();
        assertEquals(List.of("night", ten), List.of(state(), only().due()));
        View after = server.mail.send(List.of("A1"));
        assertEquals(List.of(0, 1, "waiting", ten), List.of(after.sent(), after.later(), after.people().getFirst().state(), after.people().getFirst().due()));
        assertEquals(0, deliver());
        bench.clock.move(Duration.between(bench.clock.instant(), Instant.ofEpochMilli(ten)));
        assertEquals(1, deliver());
        assertEquals(Instant.ofEpochMilli(ten).plus(Ideas.WEEK), bench.mongo.findById("A1", IdeaPerson.class).getNext().toInstant(), "a whole week after it");
    }

    /** Bought, switched off or taken back in the night. */
    @Test
    void whatHappensUntilTheMorningCounts () {
        List<Runnable> between = List.of(
                () -> new OfferBench(bench.mongo, bench.clock, server.publisher).paid("A1", BIG, Date.from(bench.clock.instant())),
                () -> change(OfferSettings.class, Update.update("on", false)),
                () -> bench.mongo.save(new StoppedUser().setUserCode("A1").setReason("x").setAt(new Date())),
                () -> device("A1", Update.update("offers", null)));
        for (Runnable one : between) {
            tearDown();
            setUp();
            almost("A1", KOLKATA);
            at("2027-01-10T23:00");
            assertEquals(1, server.mail.send(List.of("A1")).later());
            one.run();
            at("2027-01-11T10:00");
            assertEquals(0, deliver());
            assertEquals(0, server.outbox.waiting());
        }
    }

    @Test
    void anOfferThatEndsSoonIsNotTold () {
        almost("A1", KOLKATA);
        server.offers.opened("A1");
        at("2027-01-12T17:18");
        assertEquals("ends", state());
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        // The message can take a little, and must still be worth it then
        at("2027-01-12T17:16");
        assertEquals("ends", state());
        at("2027-01-12T17:07");
        assertEquals("ready", state());
    }

    @Test
    void aMessageThatDidNotGoOutIsShown () {
        almost("A1", KOLKATA);
        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        server.mail.send(List.of("A1"));
        bench.run(server, Duration.ofMinutes(70));
        assertEquals("failed", state());
    }

    // ---- Who

    @Test
    void theLimitsOfTheIdeasCount () {
        almost("A1", KOLKATA);
        bench.mongo.save(new IdeaPerson().setId("A1").setUserCode("A1").setNext(Date.from(bench.clock.instant().plusSeconds(60))));
        assertEquals("week", state());
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        assertNull(shown("A1"), "no offer without the message");
        bench.mongo.save(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setUnopened(3));
        assertEquals("tired", state());
        bench.mongo.save(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setUnopened(2));
        device("A1", Update.update("planned", Date.from(bench.clock.instant().plus(Duration.ofDays(3)))));
        assertEquals("week", state());
        device("A1", Update.update("planned", null));
        assertEquals(1, server.mail.send(List.of("A1")).sent());
    }

    @Test
    void whoDidNotSayYesIsOnlyCounted () {
        almost("A1", KOLKATA);
        device("A1", Update.update("offers", null));
        View view = server.mail.view();
        assertEquals(List.of(0, 1), List.of(view.people().size(), view.others()));
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        assertEquals(0, server.mail.send(List.of("nobody")).sent());
        assertNull(shown("A1"));
    }

    @Test
    void whoBoughtOrWasStoppedIsNotThere () {
        almost("A1", KOLKATA);
        almost("B1", KOLKATA);
        new OfferBench(bench.mongo, bench.clock, server.publisher).paid("A1", BIG, Date.from(bench.clock.instant()));
        bench.mongo.save(new StoppedUser().setUserCode("B1").setReason("x").setAt(new Date()));
        assertEquals(List.of(), server.mail.view().people());
        View after = server.mail.send(List.of("A1", "B1"));
        assertEquals(List.of(0, 0), List.of(after.sent(), after.later()));
        assertEquals(0, deliver());
    }

    /** The phone belongs to the account now, and the unfinished purchase was the guest's. */
    @Test
    void aGuestThatJoinedIsOnePerson () {
        almost("A1", KOLKATA);
        bench.user("G1");
        server.offers.unfinished("G1", BIG, 7200.0);
        new OfferBench(bench.mongo, bench.clock, server.publisher).join("G1", "A1");
        assertEquals("A1", only().code());
        assertEquals(0, server.mail.view().others());
        assertEquals(1, server.mail.send(List.of("A1", "G1")).sent());
        assertEquals(1, deliver());
    }

    @Test
    void ofOurSide () {
        almost("A1", KOLKATA);
        assertNull(server.mail.view().problem());
        when(bench.content.isMakingOff()).thenReturn(true);
        assertEquals("making", server.mail.view().problem());
        bench.mongo.save(new Features.Switches().setIdeas(false));
        assertEquals("ideas", server.mail.view().problem());
        change(OfferSettings.class, Update.update("on", false));
        assertEquals("off", server.mail.view().problem());
        assertEquals(0, server.mail.send(List.of("A1")).sent());
        assertEquals(0, server.outbox.waiting());
        assertTrue(bench.mongo.findAll(AdminLogEntry.class).isEmpty());
    }

    @Test
    void atMost50AtOnce () {
        IntStream.range(0, 51).forEach(i -> almost("A" + i, KOLKATA));
        View view = server.mail.view();
        assertEquals(50, view.people().size());
        assertTrue(view.more());
        assertThrows(Refusal.class, () -> server.mail.send(IntStream.range(0, 51).mapToObj(i -> "A" + i).toList()));
        assertThrows(Refusal.class, () -> server.mail.send(null));
        assertThrows(Refusal.class, () -> server.mail.send(List.of()));
        View after = server.mail.send(view.people().stream().map(Person::code).toList());
        assertEquals(50, after.sent());
        // Whoever is left comes first, also after the others have their offers
        assertEquals(List.of("ready", "waiting"), after.people().stream().map(Person::state).distinct().toList());
        assertEquals(50, deliver());
        assertNotNull(shown(view.people().getFirst().code()));
        assertEquals(List.of("ready", "sent"), server.mail.view().people().stream().map(Person::state).distinct().toList());
        assertEquals(1, server.mail.send(List.of(server.mail.view().people().getFirst().code())).sent());
    }

    // ---- Between the button and the phone

    @Test
    void atNightTheOfferBeginsWithTheMessage () {
        almost("A1", KOLKATA);
        at("2027-01-10T20:05");
        View after = server.mail.send(List.of("A1"));
        assertEquals(1, after.later());
        assertNull(shown("A1"));
        assertEquals(new Person("A1", BIG, 1050, moment("2027-01-10T16:17").toEpochMilli(), null, "waiting", moment("2027-01-11T10:00").toEpochMilli()), only());
        assertEquals(0, server.mail.send(List.of("A1")).later());
        at("2027-01-11T10:00");
        assertEquals(1, deliver());
        assertEquals(moment("2027-01-13T10:00").toEpochMilli(), shown("A1").until());
        assertEquals("sent", state());
    }

    /** Then there is one offer, not two. */
    @Test
    void whoOpensTheAppInTheNightKeepsThatOffer () {
        almost("A1", KOLKATA);
        at("2027-01-10T20:05");
        server.mail.send(List.of("A1"));
        at("2027-01-10T23:00");
        server.offers.opened("A1");
        Offer before = shown("A1");
        assertEquals("waiting", state());
        at("2027-01-11T10:00");
        assertEquals(1, deliver());
        assertEquals(List.of(before.id(), before.until()), List.of(shown("A1").id(), shown("A1").until()));
        assertEquals(0, server.mail.send(List.of("A1")).sent());
    }

    /** They flew in the night, or it was sent right before the evening. */
    @Test
    void whenItIsNightAfterAllItWaitsAgain () {
        almost("A1", KOLKATA);
        at("2027-01-10T19:59");
        assertEquals(1, server.mail.send(List.of("A1")).sent());
        at("2027-01-10T20:01");
        assertEquals(0, deliver());
        assertEquals(List.of("waiting", moment("2027-01-11T10:00").toEpochMilli()), List.of(state(), only().due()));
        device("A1", Update.update("zone", "Europe/London"));
        at("2027-01-11T10:00");
        assertEquals(0, deliver());
        at("2027-01-11T15:30");
        assertEquals(1, deliver());
        assertEquals(moment("2027-01-11T15:30").plus(Ideas.WEEK), bench.mongo.findById("A1", IdeaPerson.class).getNext().toInstant());
    }

    @Test
    void aShortStopOfOursLosesNothing () {
        almost("A1", KOLKATA);
        at("2027-01-10T23:00");
        server.mail.send(List.of("A1"));
        at("2027-01-11T10:00");
        when(bench.content.isMakingOff()).thenReturn(true);
        assertEquals(0, deliver());
        assertEquals(1, server.outbox.waiting());
        when(bench.content.isMakingOff()).thenReturn(false);
        bench.clock.move(Duration.ofMinutes(10));
        assertEquals(1, deliver());
    }

    @Test
    void aLongStopEndsItWithoutUsingUpAnOffer () {
        almost("A1", KOLKATA);
        when(bench.content.isMakingOff()).thenReturn(false);
        server.mail.send(List.of("A1"));
        when(bench.content.isMakingOff()).thenReturn(true);
        bench.run(server, Duration.ofMinutes(70));
        assertEquals(List.of(0, 0L), List.of(bench.apple.got.size(), (long) server.outbox.waiting()));
        assertNull(shown("A1"));
    }

    /** The account had a suggestion yesterday, and the guest becomes the same person before the morning. */
    @Test
    void whoJoinsInTheNightGetsNoSecondOneInAWeek () {
        almost("G1", KOLKATA);
        bench.user("A1");
        bench.mongo.save(new IdeaPerson().setId("A1").setUserCode("A1").setNext(Date.from(moment("2027-01-16T11:00"))));
        at("2027-01-10T23:00");
        assertEquals(1, server.mail.send(List.of("G1")).later());
        new OfferBench(bench.mongo, bench.clock, server.publisher).join("G1", "A1");
        device("G1", Update.update("userCode", "A1"));
        at("2027-01-11T10:00");
        assertEquals(0, deliver());
        assertEquals(0, server.outbox.waiting());
        assertNull(shown("A1"));
    }
}
