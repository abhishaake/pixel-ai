package com.av.pixel.notices;

import com.av.pixel.accounts.Join;
import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.notices.NoticeBench.Parts;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.notices.NoticeBench.Request;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.service.impl.UserTokenServiceImpl;
import org.bson.types.ObjectId;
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

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static com.av.pixel.notices.NoticeBench.wants;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** Who gets an idea, and when. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class IdeasMongoTest {

    private static final String KOLKATA = "Asia/Kolkata";

    private NoticeBench bench;
    private Parts server;

    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        server = bench.server;
        at(KOLKATA, "2027-01-10T08:00");
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void at (String zone, String time) {
        Instant moment = LocalDateTime.parse(time).atZone(ZoneId.of(zone)).toInstant();
        bench.clock.move(Duration.between(bench.clock.instant(), moment));
    }

    /** An idea that runs from yesterday on, for a month. */
    private Suggestion idea (String id) {
        Instant now = bench.clock.instant();
        return bench.mongo.insert(new Suggestion().setId(id).setTitle("New: Lantern Walk").setBody("Walk through a sky of lights.").setLink("effect:lantern-walk")
                .setState(Suggestion.ON).setFrom(Date.from(now.minus(Duration.ofDays(1)))).setTo(Date.from(now.plus(Duration.ofDays(30)))).setUpdated(Date.from(now)));
    }

    /** Somebody who wants ideas. The phone was last used two days ago. @return the session */
    private String person (String code, String zone) {
        String session = bench.session(bench.user(code));
        save(code, session, zone);
        lastUsed(code, Duration.ofDays(2));
        return session;
    }

    private void save (String code, String session, String zone) {
        server.devices.save(code, session, wants(code).setIdeas(true).setZone(zone));
    }

    private void lastUsed (String name, Duration ago) {
        change(name, Update.update("seenAt", Date.from(bench.clock.instant().minus(ago))));
    }

    private void change (String name, Update change) {
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(phone(name))), change, Device.class);
    }

    /** One look at all people, and everything that comes of it. @return how many got something */
    private int look () {
        int before = bench.apple.got.size();
        server.lookForIdeas();
        while (server.outbox.waiting() > 0 && server.turn()) {
            // It goes on at once
        }
        return bench.apple.got.size() - before;
    }

    private IdeaPerson row (String code) {
        return bench.mongo.findById(code, IdeaPerson.class);
    }

    private Suggestion find (String id) {
        return bench.mongo.findById(id, Suggestion.class);
    }

    private String state (String id) {
        OutboxRow row = bench.mongo.findById(id, OutboxRow.class);
        return row == null ? null : row.getState();
    }

    // ---- The message

    @Test
    void theMessageIsAsAppleAndTheAppWantIt () {
        idea("diwali-2027");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T10:00");
        assertEquals(1, look());
        Request request = bench.apple.got.getFirst();
        assertEquals("{\"aps\":{\"alert\":{\"title\":\"New: Lantern Walk\",\"body\":\"Walk through a sky of lights.\"},\"sound\":\"default\",\"thread-id\":\"ideas\"},"
                + "\"kind\":\"idea\",\"idea\":\"diwali-2027\",\"link\":\"effect:lantern-walk\"}", request.text());
        assertEquals("our.app alert 10", request.header("apns-topic") + " " + request.header("apns-push-type") + " " + request.header("apns-priority"));
        assertTrue(request.header("apns-collapse-id").matches("[0-9a-f]{32}"));
        assertEquals(OutboxRow.SENT, state("idea:diwali-2027:A1"));
        assertEquals(1, row("A1").getUnopened());
        assertEquals(List.of("diwali-2027"), row("A1").getGiven());
        assertEquals(1, find("diwali-2027").getSent());
        assertEquals(bench.clock.instant().plus(Ideas.WEEK).toEpochMilli(), server.devices.read("A1", bench.session("A1")).nextIdea());
    }

    /** The worker itself looks once a minute. */
    @Test
    void theWorkerLooksForPeopleOnceAMinute () {
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T10:00");
        server.turn();
        assertTrue(server.turn());
        assertEquals(1, bench.apple.got.size());
        person("B1", KOLKATA);
        for (int i = 0; i < 59; i++) {
            bench.clock.move(Duration.ofSeconds(1));
            server.turn();
        }
        assertEquals(1, bench.apple.got.size());
        bench.clock.move(Duration.ofSeconds(1));
        server.turn();
        server.turn();
        assertEquals(2, bench.apple.got.size());
    }

    // ---- When

    @Test
    void onlyInTheDaytimeOfThePhone () {
        String york = "America/New_York";
        idea("one");
        int people = 0;
        // In New York the clocks go forward on 14 March 2027 and back on 7 November 2027
        for (String[] day : new String[][]{{KOLKATA, "2027-01-12"}, {york, "2027-01-20"}, {york, "2027-03-14"}, {york, "2027-11-07"}}) {
            for (String[] hour : new String[][]{{"09:59", "0"}, {"10:00", "1"}, {"19:59", "1"}, {"20:00", "0"}, {"03:30", "0"}}) {
                String code = "P" + people++;
                at(day[0], day[1] + "T" + hour[0]);
                bench.mongo.updateFirst(new Query(), Update.update("from", Date.from(bench.clock.instant())).set("state", Suggestion.ON)
                        .set("to", Date.from(bench.clock.instant().plusSeconds(1))), Suggestion.class);
                String session = person(code, day[0]);
                assertEquals(Integer.parseInt(hour[1]), look(), day[0] + " " + day[1] + " " + hour[0]);
                server.devices.delete(session);
            }
        }
    }

    @Test
    void withoutAZoneThereIsNone () {
        idea("one");
        person("A1", "Mars/Base");
        at(KOLKATA, "2027-01-10T12:00");
        assertEquals(0, look());
    }

    @Test
    void notOnADayOnWhichSomebodyWasHere () {
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T19:30");
        lastUsed("A1", Duration.ofMinutes(19 * 60 + 30));
        assertEquals(0, look(), "at midnight");
        lastUsed("A1", Duration.ofMinutes(19 * 60 + 31));
        // Another phone of the same person was used in the morning. It wants no ideas
        server.devices.save("A1", bench.session("A1"), wants("tablet"));
        lastUsed("tablet", Duration.ofHours(12));
        assertEquals(0, look());
        lastUsed("tablet", Duration.ofHours(20));
        assertEquals(1, look());
        assertEquals(phone("A1"), bench.apple.got.getFirst().phone());
    }

    /** At 10 o'clock on the day the clocks go forward only 9 hours have passed since midnight. */
    @Test
    void theDayTheClocksChange () {
        idea("one");
        person("A1", "America/New_York");
        at("America/New_York", "2027-03-14T10:00");
        bench.mongo.updateFirst(new Query(), Update.update("to", Date.from(bench.clock.instant().plusSeconds(60))), Suggestion.class);
        lastUsed("A1", Duration.ofHours(9));
        assertEquals(0, look(), "at midnight");
        lastUsed("A1", Duration.ofHours(9).plusSeconds(1));
        assertEquals(1, look(), "a second before midnight");
    }

    @Test
    void onlyThePhoneUsedLast () {
        idea("one");
        person("A1", KOLKATA);
        server.devices.save("A1", bench.session("A1"), wants("tablet").setIdeas(true));
        lastUsed("tablet", Duration.ofDays(1));
        at(KOLKATA, "2027-01-10T11:00");
        assertEquals(1, look());
        assertEquals(phone("tablet"), bench.apple.got.getFirst().phone());

        // The one used last is where it is night
        person("B1", KOLKATA);
        server.devices.save("B1", bench.session("B1"), wants("far").setIdeas(true).setZone("America/New_York"));
        lastUsed("far", Duration.ofDays(1));
        assertEquals(0, look());
    }

    @Test
    void oneInAWeekAndEachOnlyOnce () {
        String session = person("A1", KOLKATA);
        idea("second");
        bench.mongo.save(idea("first").setFrom(new Date(bench.clock.millis() - Duration.ofDays(3).toMillis())));
        at(KOLKATA, "2027-01-10T12:00");
        assertEquals(1, look());
        assertEquals("first", bench.apple.got.getLast().body().path("idea").asText(), "the one that began earlier");
        bench.clock.move(Duration.ofDays(7).minusSeconds(1));
        assertEquals(0, look());
        bench.clock.move(Duration.ofSeconds(1));
        assertEquals(1, look());
        assertEquals("second", bench.apple.got.getLast().body().path("idea").asText());
        bench.clock.move(Duration.ofDays(8));
        assertEquals(0, look(), "there are no others");
        assertEquals(2, row("A1").getGiven().size());
        assertNull(server.devices.read("A1", session).nextIdea());
    }

    @Test
    void aReminderOfThePhoneItselfCountsToo () {
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T12:00");
        for (int days : List.of(-7, 0, 7)) {
            change("A1", Update.update("planned", Date.from(bench.clock.instant().plus(Duration.ofDays(days)))));
            assertEquals(0, look(), days + " days");
        }
        change("A1", Update.update("planned", Date.from(bench.clock.instant().minus(Duration.ofDays(7)).minusSeconds(1))));
        assertEquals(1, look());
        person("B1", KOLKATA);
        change("B1", Update.update("planned", Date.from(bench.clock.instant().plus(Duration.ofDays(7)).plusSeconds(1))));
        assertEquals(1, look());
    }

    // ---- Whether somebody still wants them

    @Test
    void afterThreeUnopenedThereAreNoneUntilTheyStartAgain () {
        String session = person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T12:00");
        for (int i = 1; i <= 5; i++) {
            idea("i" + i);
        }
        for (int i = 0; i < 3; i++) {
            assertEquals(1, look());
            bench.clock.move(Duration.ofDays(7));
        }
        assertEquals(3, row("A1").getUnopened());
        assertEquals(0, look());
        assertEquals(0, server.ideas.wouldGet());

        // The app sends the same again at each start. That is no new yes
        save("A1", session, KOLKATA);
        assertEquals(3, row("A1").getUnopened());
        server.devices.save("A1", session, wants("A1"));
        assertEquals(3, row("A1").getUnopened());
        save("A1", session, KOLKATA);
        assertEquals(0, row("A1").getUnopened());
        assertEquals(1, server.ideas.wouldGet());
        lastUsed("A1", Duration.ofDays(1));
        assertEquals(1, look());
        assertEquals(1, row("A1").getUnopened());

        assertFalse(server.ideas.opened("A1", "i5"), "it was not sent to this person");
        assertFalse(server.ideas.opened("B1", "i1"));
        assertFalse(server.ideas.opened("A1", "nothing"));
        assertEquals(1, row("A1").getUnopened());
        assertTrue(server.ideas.opened("A1", "i1"));
        assertFalse(server.ideas.opened("A1", "i1"), "counted once");
        assertEquals(0, row("A1").getUnopened());
        assertEquals(List.of(1, 0), List.of(find("i1").getOpened(), find("i5").getOpened()));
    }

    /** Apple gives the phone a new address. That is no new yes either. */
    @Test
    void aNewAddressOfThePhoneIsNoNewYes () {
        String session = person("A1", KOLKATA);
        bench.mongo.insert(new IdeaPerson().setId("A1").setUserCode("A1").setNext(new Date(0)).setUnopened(3));
        server.devices.save("A1", session, wants("new address").setIdeas(true));
        assertEquals(3, row("A1").getUnopened());
    }

    @Test
    void onlyThoseWhoSaidYesAndAreSignedIn () {
        idea("one");
        bench.signedIn(bench.user("A1"), "only-work");
        lastUsed("only-work", Duration.ofDays(2));
        String gone = person("B1", KOLKATA);
        new UserTokenServiceImpl(bench.money.repositories.getRepository(UserTokenRepository.class), bench.money.users, bench.mongo).expireToken(gone);
        person("C1", KOLKATA);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("C1")), Update.update("leaving", new Date()), User.class);
        at(KOLKATA, "2027-01-10T12:00");
        assertEquals(0, look());
        assertTrue(bench.mongo.findAll(OutboxRow.class).isEmpty());
        bench.mongo.insert(new Features.Switches().setIdeas(false));
        person("D1", KOLKATA);
        person("E1", KOLKATA);
        bench.mongo.insert(new StoppedUser().setUserCode("E1").setReason("may make nothing new"));
        assertEquals(0, look(), "switched off for all");
        bench.mongo.save(new Features.Switches());
        assertEquals(1, look());
    }

    /** What the guest got counts for the account, or somebody would hear twice in a week. */
    @Test
    void whoSignsInKeepsTheWeek () {
        person("G1", KOLKATA);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("G1")), Update.update("guest", true), User.class);
        idea("one");
        at(KOLKATA, "2027-01-10T12:00");
        assertEquals(1, look());
        String session = person("A1", KOLKATA);
        bench.money.userCredits.createNewUserCredit("A1");
        UserTokenServiceImpl tokens = new UserTokenServiceImpl(bench.money.repositories.getRepository(UserTokenRepository.class), bench.money.users, bench.mongo);
        assertEquals(Join.Result.JOINED, new Join(bench.mongo, bench.money.userCredits, tokens).join("G1", "A1"));
        idea("two");
        assertEquals(0, look());
        assertEquals(row("G1").getNext().getTime(), server.devices.read("A1", session).nextIdea());
        lastUsed("A1", Duration.ofDays(1));
        assertTrue(server.ideas.opened("A1", "one"));
        bench.clock.move(Ideas.WEEK);
        assertEquals(1, look());
        assertEquals("two", bench.apple.got.getLast().body().path("idea").asText());
    }

    // ---- Whether it still runs

    @Test
    void onlyWhileItRuns () {
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T12:00");
        for (String state : List.of(Suggestion.DRAFT, Suggestion.TESTED, Suggestion.DONE)) {
            bench.mongo.save(idea(state).setState(state));
        }
        bench.mongo.save(idea("early").setFrom(new Date(bench.clock.millis() + 1)));
        bench.mongo.save(idea("late").setTo(new Date(bench.clock.millis())));
        assertEquals(0, look());
        assertEquals(Suggestion.DONE, find("late").getState());
        assertEquals(Suggestion.ON, find("early").getState());
        bench.clock.move(Duration.ofMillis(1));
        assertEquals(1, look());
    }

    @Test
    void lookedAtAgainBeforeItIsSent () {
        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T19:55");
        look();
        assertEquals(OutboxRow.WAITING, state("idea:one:A1"));
        bench.apple.answers = request -> Reply.OK;
        int before = bench.apple.got.size();
        bench.clock.move(Duration.ofMinutes(5));
        bench.run();
        assertEquals(OutboxRow.GIVEN_UP, state("idea:one:A1"), "not at night");
        assertEquals(before, bench.apple.got.size());
        assertEquals(0, row("A1").getUnopened());

        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        at(KOLKATA, "2027-01-20T12:00");
        idea("two");
        idea("three");
        person("B1", KOLKATA);
        look();
        bench.run(server, Duration.ofMinutes(65));
        assertEquals(OutboxRow.GIVEN_UP, state("idea:one:B1"), "after an hour");

        person("C1", KOLKATA);
        look();
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is("one")), Update.update("state", Suggestion.TESTED), Suggestion.class);
        bench.apple.answers = request -> Reply.OK;
        before = bench.apple.got.size();
        bench.clock.move(Duration.ofMinutes(1));
        while (server.outbox.waiting() > 0) {
            server.turn();
        }
        assertEquals(OutboxRow.NOT_NEEDED, state("idea:one:C1"), "it was stopped");
        assertEquals(before, bench.apple.got.size());
        assertEquals(0, find("one").getSent());
    }

    /** Apple keeps a message for a phone that is off, but an idea must not come out of it at night. */
    @Test
    void appleKeepsItOnlyUntilTheEvening () {
        String york = "America/New_York";
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T19:58");
        assertEquals(1, look());
        // The day the clocks go forward
        person("B1", york);
        at(york, "2027-03-14T10:00");
        bench.mongo.updateFirst(new Query(), Update.update("state", Suggestion.ON).set("to", Date.from(bench.clock.instant().plusSeconds(60))), Suggestion.class);
        assertEquals(1, look());
        assertEquals(List.of(Instant.parse("2027-01-10T14:30:00Z"), Instant.parse("2027-03-15T00:00:00Z")),
                bench.apple.got.stream().map(request -> Instant.ofEpochSecond(Long.parseLong(request.header("apns-expiration")))).toList());
    }

    /** Apple did not take it at first, and before the next try somebody opened the app. */
    @Test
    void notWhenSomebodyCameInTheMeantime () {
        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        idea("one");
        String session = person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T12:00");
        look();
        assertEquals(OutboxRow.WAITING, state("idea:one:A1"));
        bench.apple.answers = request -> Reply.OK;
        int before = bench.apple.got.size();
        bench.clock.move(Duration.ofMinutes(20));
        save("A1", session, KOLKATA);
        bench.run();
        assertEquals(before, bench.apple.got.size());
        assertEquals(OutboxRow.NOT_NEEDED, state("idea:one:A1"));
        assertEquals(0, row("A1").getUnopened());
    }

    /** Apple took it, and then the server stopped. In the meantime another phone was used last. */
    @Test
    void noSecondPhoneAfterAStop () {
        idea("one");
        String session = person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T12:00");
        server.lookForIdeas();
        OutboxRow row = server.outbox.claim();
        server.outbox.taken(row, com.av.pixel.helper.UserTokenHelper.hash(phone("A1")));
        server.devices.save("A1", bench.session("A1"), wants("tablet").setIdeas(true));
        bench.clock.move(Duration.ofMinutes(1));
        bench.run();
        assertEquals(0, bench.apple.got.size());
        assertEquals(OutboxRow.SENT, state("idea:one:A1"));
        assertEquals(List.of(1, 1), List.of(row("A1").getUnopened(), find("one").getSent()));
        assertTrue(server.devices.read("A1", session).ideas());
    }

    // ---- Many

    @Test
    void twoServersNeverSendTwo () throws Exception {
        idea("one");
        idea("two");
        for (int i = 0; i < 30; i++) {
            person("P" + i, KOLKATA);
        }
        at(KOLKATA, "2027-01-10T12:00");
        List<Callable<Object>> looks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Parts one = i == 0 ? server : bench.server();
            looks.add(() -> {
                one.lookForIdeas();
                while (one.outbox.waiting() > 0) {
                    one.turn();
                }
                return true;
            });
        }
        atOnce(looks);
        assertEquals(30, bench.apple.got.size());
        assertEquals(30, bench.apple.got.stream().map(Request::phone).distinct().count());
        assertEquals(30, find("one").getSent() + find("two").getSent());
    }

    @Test
    void manyPeopleAreSpreadOverSomeMinutes () {
        idea("one");
        String session = bench.session(bench.user("A1"));
        save("A1", session, KOLKATA);
        Device like = bench.mongo.findById(phone("A1"), Device.class);
        for (int i = 0; i < Ideas.AT_ONCE + 50; i++) {
            String code = bench.user("P" + i);
            String own = bench.session(code);
            server.devices.save(code, own, wants(code).setIdeas(true));
        }
        bench.mongo.updateMulti(new Query(), Update.update("seenAt", Date.from(bench.clock.instant().minus(Duration.ofDays(2)))), Device.class);
        assertEquals(KOLKATA, like.getZone());
        at(KOLKATA, "2027-01-10T12:00");
        server.lookForIdeas();
        assertEquals(Ideas.AT_ONCE, server.outbox.waiting());
        // Somebody's own item does not wait for all these
        bench.signedIn(bench.user("X1"), "X1");
        Job job = bench.item("X1", "item", Outcome.DONE);
        bench.clock.move(Duration.ofSeconds(4));
        server.turn();
        assertEquals(OutboxRow.SENT, bench.state(job));
        assertEquals(phone("X1"), bench.apple.got.getFirst().phone());
        server.lookForIdeas();
        assertEquals(Ideas.AT_ONCE + 51, bench.mongo.count(Query.query(Criteria.where("kind").is(OutboxRow.IDEA)), OutboxRow.class));
    }

    // ---- What is switched off

    private void leads (String link, String problem) {
        when(bench.content.linkProblem(link)).thenReturn(problem);
    }

    /** The next one that still leads somewhere takes its place. */
    @Test
    void noneForWhatWasSwitchedOff () {
        idea("a-off");
        bench.mongo.save(idea("b-model").setLink("model:painter"));
        bench.mongo.save(idea("c-fine").setLink("page:write"));
        leads("effect:lantern-walk", "This effect is not live");
        leads("model:painter", "This model is not live");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T10:00");
        assertEquals(1, look());
        assertEquals("page:write", bench.apple.got.getFirst().body().get("link").asText());
        assertEquals(List.of("c-fine"), row("A1").getGiven());

        // On again, so it goes on by itself
        leads("model:painter", null);
        at(KOLKATA, "2027-01-18T10:00");
        lastUsed("A1", Duration.ofDays(2));
        assertEquals(1, look());
        assertEquals("model:painter", bench.apple.got.getLast().body().get("link").asText());
        assertEquals(Suggestion.ON, find("a-off").getState());
    }

    @Test
    void noneWhileNothingIsMade () {
        idea("one");
        person("A1", KOLKATA);
        at(KOLKATA, "2027-01-10T10:00");
        when(bench.content.isMakingOff()).thenReturn(true);
        assertEquals(0, look());
        assertNull(row("A1"), "the week of this person does not begin");
        when(bench.content.isMakingOff()).thenReturn(false);
        assertEquals(1, look());
    }

    /** Between the choice of a person and the message somebody switches it off. */
    @Test
    void whatWaitsIsNotSentWhenItIsSwitchedOff () {
        idea("one");
        person("A1", KOLKATA);
        person("B1", KOLKATA);
        at(KOLKATA, "2027-01-10T10:00");
        server.lookForIdeas();
        assertEquals(2, server.outbox.waiting());
        leads("effect:lantern-walk", "This effect is not live");
        assertTrue(server.turn());
        leads("effect:lantern-walk", null);
        when(bench.content.isMakingOff()).thenReturn(true);
        assertTrue(server.turn());
        assertEquals(0, server.outbox.waiting());
        assertEquals(List.of(OutboxRow.NOT_NEEDED, OutboxRow.NOT_NEEDED), List.of(state("idea:one:A1"), state("idea:one:B1")));
        assertTrue(bench.apple.got.isEmpty());
        assertEquals(0, find("one").getSent());
    }

    /** Many phones at once, last used two days ago. Their addresses begin with this letter. @param isSignedIn whether their sessions are alive */
    private List<String> many (String letter, int count, boolean isSignedIn) {
        Date seen = Date.from(bench.clock.instant().minus(Duration.ofDays(2)));
        List<Object> users = new ArrayList<>(), sessions = new ArrayList<>(), phones = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String code = letter + i;
            UserToken session = new UserToken().setTokenHash("hash-" + code).setUserCode(code).setValidity(bench.clock.instant().plus(Duration.ofDays(9)).toEpochMilli())
                    .setExpired(!isSignedIn);
            session.setId(new ObjectId());
            users.add(new User().setCode(code));
            sessions.add(session);
            phones.add(new Device().setId(letter + "%063d".formatted(i)).setUserCode(code).setSession(session.getId()).setZone(KOLKATA).setIdeas(true).setAt(seen).setSeenAt(seen));
            codes.add(code);
        }
        List.of(users, sessions, phones).forEach(bench.mongo::insertAll);
        return codes;
    }

    private long ideasWritten () {
        return bench.mongo.count(Query.query(Criteria.where("kind").is(OutboxRow.IDEA)), OutboxRow.class);
    }

    private void nextMinute () {
        bench.clock.move(Duration.ofMinutes(1));
        while (server.turn()) {
            // It goes on at once
        }
    }

    /** An idea runs for a month. After a week nearly everybody had it, and they must not be looked at one by one each minute. */
    @Test
    void whoCannotGetOneCostsNearlyNothing () {
        idea("one");
        idea("two");
        at(KOLKATA, "2027-01-10T12:00");
        List<Object> had = new ArrayList<>();
        for (String code : many("a", 800, true)) {
            had.add(new IdeaPerson().setId(code).setUserCode(code).setNext(Date.from(bench.clock.instant().minusSeconds(60))).setGiven(List.of("two", "one")).setUnopened(1));
        }
        // The same, but one of the two came to the guest that they were
        List<String> joined = many("b", 100, true);
        for (String code : joined) {
            bench.mongo.updateFirst(Query.query(Criteria.where("code").is(code)), Update.update("joined", List.of("guest-" + code)), User.class);
            had.add(new IdeaPerson().setId(code).setUserCode(code).setNext(new Date(0)).setGiven(List.of("one")));
            had.add(new IdeaPerson().setId("guest-" + code).setUserCode("guest-" + code).setNext(new Date(0)).setGiven(List.of("two")));
        }
        bench.mongo.insertAll(had);
        many("c", 800, false);
        bench.mongo.executeCommand("{profile: 2}");
        nextMinute();
        bench.mongo.executeCommand("{profile: 0}");
        long questions = bench.mongo.getCollection("system.profile").countDocuments();
        assertEquals(0, ideasWritten());
        assertTrue(questions > 5 && questions < 60, "questions to the database: " + questions);
    }

    @Test
    void finishedItemsNeverWaitForIdeas () {
        idea("one");
        many("a", 300, true);
        at(KOLKATA, "2027-01-10T12:00");
        for (int i = 0; i < 3; i++) {
            bench.signedIn(bench.user("X" + i), "X" + i);
            bench.item("X" + i, "item", Outcome.DONE);
        }
        bench.clock.move(Duration.ofSeconds(4));
        for (int i = 1; i <= 3; i++) {
            assertTrue(server.turn());
            assertEquals(i, bench.apple.got.stream().filter(request -> request.body().path("kind").asText().equals("ready")).count(), "one with each turn");
            assertEquals(0, ideasWritten());
        }
        // Only then people are chosen, some with each turn, so a new item would not wait long
        for (long before = 0; before < 200; before = ideasWritten()) {
            assertTrue(server.turn());
            assertTrue(ideasWritten() > before && ideasWritten() - before <= 25, before + " and then " + ideasWritten());
        }
        nextMinute();
        assertEquals(300, ideasWritten());
    }

    /** There is an end to what is looked at in a minute, and the next minute goes on from there. */
    @Test
    void whoIsLastHasATurnToo () {
        idea("one");
        at(KOLKATA, "2027-01-10T12:00");
        many("a", 20_000, false);
        List<Object> tablets = new ArrayList<>();
        // Each of them was here today with another phone. That is only seen when somebody looks closely
        for (String code : many("b", 1_100, true)) {
            tablets.add(new Device().setId("tablet" + code).setUserCode(code).setWork(true).setSeenAt(Date.from(bench.clock.instant())));
        }
        bench.mongo.insertAll(tablets);
        many("c", 1, true);
        nextMinute();
        nextMinute();
        assertEquals(0, ideasWritten());
        nextMinute();
        assertEquals(1, ideasWritten());
        assertEquals("c%063d".formatted(0), bench.apple.got.getFirst().phone());
    }
}
