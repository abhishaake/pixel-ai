package com.av.pixel.health;

import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.controller.v2.HealthController;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserCredit.Hold;
import com.av.pixel.engines.FalAccount;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.health.Health.Report;
import com.av.pixel.help.HelpRequest;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.Messages;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.notices.NoticeDesk;
import com.av.pixel.notices.Outbox;
import com.av.pixel.numbers.FalBill;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.numbers.Numbers.Back;
import com.av.pixel.numbers.Numbers.Came;
import com.av.pixel.numbers.Numbers.People;
import com.av.pixel.numbers.Numbers.Told;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class HealthMongoTest {

    private MongoClient client;
    private MongoTemplate mongo;
    private Notes notes;
    private Health health;
    private FalBill bill;
    private final FalAccount account = mock(FalAccount.class);
    private final Numbers numbers = mock(Numbers.class);
    private int number;
    private volatile Instant now = Instant.parse("2027-01-10T12:00:00Z");
    private final ContentState state = new ContentState().setId("test");
    private final ContentPublisher publisher = mock(ContentPublisher.class);
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant () {
            return now;
        }
    };

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        notes = new Notes(mongo, new AdminLog(mongo));
        when(publisher.state()).thenReturn(state);
        when(publisher.turn(anyString(), anyBoolean())).thenAnswer(call -> "consent".equals(call.getArgument(0)) ? state.setOffConsent(!call.<Boolean>getArgument(1))
                : state.setOffAds(!call.<Boolean>getArgument(1)));
        when(numbers.of(30)).thenReturn(report(new Came(8, 3), 25));
        NoticeDesk desk = new NoticeDesk(mongo, new Features(mongo), new Messages(mongo), new Outbox(mongo), NoticeBench.withoutKey(), new AdminLog(mongo));
        bill = new FalBill(mongo, account, clock);
        health = new Health(mongo, publisher, notes, desk, numbers, bill, new BigDecimal("20"), clock);
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    private static Numbers.Report report (Came day1, int open) {
        return new Numbers.Report("2026-12-12", "2027-01-10", "Who", new Back(day1, new Came(5, 0), new Came(0, 0)), new Told(9, 8, 4, 70, 12),
                new People(open, 20, 6, 5, 4, 3, 2), List.of());
    }

    private Date before (Duration time) {
        return Date.from(now.minus(time));
    }

    private Job job (String user, String effect, Duration age) {
        return new Job().setId(user + ":" + ++number).setUserCode(user).setPhoneId("x" + number).setEffect(effect).setCreated(before(age));
    }

    private void ended (String user, String effect, Outcome outcome, int hoursAgo, int seconds, String code) {
        Job job = job(user, effect, Duration.ofHours(hoursAgo).plusSeconds(seconds)).setStage(Stage.ENDED).setOutcome(outcome).setEnded(before(Duration.ofHours(hoursAgo)))
                .setReason(outcome == Outcome.DONE ? null : "result");
        if (code != null) {
            job.getAttempts().add(new Attempt().setCode("first"));
            job.getAttempts().add(new Attempt().setCode(code));
        }
        mongo.insert(job);
    }

    private void active (String user, Stage stage, int minutes, boolean isSent) {
        Job job = job(user, "one", Duration.ofMinutes(minutes)).setStage(stage).setActive(true);
        if (isSent) {
            job.getAttempts().add(new Attempt());
        }
        mongo.insert(job);
    }

    @Test
    void theWholeReport () {
        mongo.insert(new Effect().setId("one").setTitle("First"));
        mongo.insert(new AiModel().setId("painter").setName("Painter"));
        ended("P1", "one", Outcome.DONE, 1, 30, null);
        ended("P2", "one", Outcome.DONE, 2, 50, null);
        ended("P3", "one", Outcome.DONE, 30, 90, null);
        ended("P4", "one", Outcome.FAILED, 3, 60, "time-limit");
        ended("P5", "gone", Outcome.REFUSED, 48, 60, null);
        ended("P6", null, Outcome.REFUSED, 3, 60, "content_policy_violation");
        ended("P7", "one", Outcome.UNPAID, 3, 60, null);
        ended("P8", "one", Outcome.DONE, 24 * 8, 60, null);
        ended(EffectTests.USER, "test:one", Outcome.FAILED, 1, 60, "of-a-test");
        mongo.updateFirst(org.springframework.data.mongodb.core.query.Query.query(org.springframework.data.mongodb.core.query.Criteria.where("userCode").is("P6")),
                org.springframework.data.mongodb.core.query.Update.update("model", "painter"), Job.class);
        active("A1", Stage.HOLDING, 1, false);
        active("A2", Stage.WAITING, 2, true);
        active("A3", Stage.READY, 31, true);
        active(EffectTests.USER, Stage.WAITING, 60, true);

        mongo.getCollection("ai_spend").insertMany(List.of(new Document("_id", "2027-01-10").append("spent", 4_210_000L).append("users", new Document("P1", 1L)),
                new Document("_id", "2027-01-04").append("spent", 1_000_000L), new Document("_id", "2027-01-03").append("spent", 9_000_000L)));
        for (String user : List.of("A1", "A2", EffectTests.USER, "P1")) {
            UserCredit credit = new UserCredit().setUserCode(user).setAvailable(5)
                    .setHolds(user.equals("P1") ? List.of() : List.of(new Hold(user + ":1", 40, new Date()), new Hold(user + ":2", 5, new Date())));
            credit.setDeleted(false);
            mongo.insert(credit);
        }
        mongo.insert(new HelpRequest().setState(HelpRequest.State.open).setAt(new Date()));
        mongo.insert(new HelpRequest().setState(HelpRequest.State.done).setAt(new Date()));
        state.setOffEffects(List.of("two"));

        Report report = health.read();
        assertEquals("2 1 1", report.running() + " " + report.waiting() + " " + report.late());
        assertEquals(new Health.Total(2, 1, 1, 50), report.day());
        assertEquals(new Health.Total(3, 1, 2, 50), report.week());
        assertEquals(List.of(new Health.Reason("content_policy_violation", 1, 1), new Health.Reason("result", 0, 1), new Health.Reason("time-limit", 1, 1)), report.reasons());
        assertEquals(List.of("one First 50", "gone gone null", "model:painter Own idea, Painter null"),
                report.effects().stream().map(effect -> effect.id() + " " + effect.title() + " " + effect.usual()).toList());
        assertEquals(new Health.Sum(2, 1, 0), report.effects().getFirst().day());
        assertEquals(new Health.Sum(3, 1, 0), report.effects().getFirst().week());
        assertEquals(20, report.cost().limitUsd());
        assertEquals(7, report.cost().days().size());
        assertEquals(new Health.DayCost("2027-01-10", 4.21), report.cost().days().getFirst());
        assertEquals(new Health.DayCost("2027-01-04", 1), report.cost().days().getLast());
        assertEquals(new Health.Held(90, 2), report.held());
        assertEquals(1, report.messages());
        assertEquals(List.of("two"), report.offEffects());
        assertEquals("making free ads consent weekly friend", String.join(" ", report.switches().stream().map(Health.Switch::id).toList()));
        assertTrue(report.switches().subList(0, 4).stream().allMatch(Health.Switch::on));
        assertTrue(report.switches().subList(4, 6).stream().noneMatch(Health.Switch::on), "off until somebody switches them on");
    }

    @Test
    void anEmptyServerAndTheThirtySeconds () {
        Report empty = health.read();
        assertEquals("0 0 0", empty.running() + " " + empty.waiting() + " " + empty.late());
        assertNull(empty.week().share());
        assertTrue(empty.effects().isEmpty() && empty.reasons().isEmpty() && empty.notes().isEmpty());

        ended("P1", "one", Outcome.DONE, 0, 30, null);
        mongo.insert(new HelpRequest().setState(HelpRequest.State.open).setAt(new Date()));
        now = now.plusSeconds(29);
        assertEquals("0 1", health.read().week().made() + " " + health.read().messages(), "messages are always fresh");
        now = now.plusSeconds(1);
        assertEquals(1, health.read().week().made());
    }

    @Test
    void theAnswersToThePage () throws Exception {
        MockMvc server = MockMvcBuilders.standaloneSetup(new HealthController(health, notes, bill)).setControllerAdvice(new ExceptionResolver()).build();
        ObjectMapper json = new ObjectMapper();
        JsonNode report = json.readTree(server.perform(get("/api/v2/admin/health")).andReturn().getResponse().getContentAsString()).get("data");
        List<String> names = new ArrayList<>();
        report.fieldNames().forEachRemaining(names::add);
        assertEquals("[at, cost, credit, day, effects, extra, held, late, messages, notes, offEffects, offModels, reasons, running, switches, waiting, week]",
                names.stream().sorted().toList().toString());
        assertTrue(report.at("/week").has("share") && report.at("/week/share").isNull());
        assertTrue(report.at("/switches/2/on").asBoolean());
        JsonNode switches = json.readTree(server.perform(post("/api/v2/admin/switches/ads?on=false")).andReturn().getResponse().getContentAsString()).get("data");
        assertEquals("ads false", switches.at("/2/id").asText() + " " + switches.at("/2/on").asBoolean(true));
        assertEquals(400, server.perform(post("/api/v2/admin/switches/ads")).andReturn().getResponse().getStatus());
        assertEquals(404, server.perform(post("/api/v2/admin/notes/x/done")).andReturn().getResponse().getStatus());
    }

    @Test
    void whoComesBackAndHearsFromUs () {
        assertEquals(List.of(
                new Health.Extra("Coming back", List.of(List.of("After 1 day", "38%", "3 of 8"), List.of("After 7 days", "0%", "0 of 5"), List.of("After 30 days", "not yet", ""))),
                new Health.Extra("People in 30 days", List.of(List.of("Opened the app", "25"), List.of("Made something", "20"), List.of("Made a second one", "6"),
                        List.of("Saved", "5"), List.of("Shared", "4"), List.of("Looked at the credits", "3"), List.of("Bought", "2"))),
                new Health.Extra("Messages to phones", List.of(List.of("Phones that allow messages", "9"), List.of("Want to hear when an item is ready", "8"),
                        List.of("Want ideas", "4"), List.of("Sent in 30 days", "70"), List.of("Opened in 30 days", "12")))), health.read().extra());
        when(numbers.of(30)).thenReturn(report(new Came(8, 3), 26));
        now = now.plus(Health.KEEP_PEOPLE).minusSeconds(1);
        assertEquals("25", health.read().extra().get(1).rows().getFirst().get(1));
        verify(numbers, times(1)).of(30);
        now = now.plusSeconds(1);
        assertEquals("26", health.read().extra().get(1).rows().getFirst().get(1));
    }

    /** They stand in another table than the other three, and nobody must notice that. */
    @Test
    void weeklyAndFriendAreSwitchedHereToo () {
        Features features = new Features(mongo);
        assertEquals("true true true true true false", on(health.turn("weekly", true)));
        assertTrue(features.now().isWeekly());
        assertEquals("true true true true true true", on(health.turn("friend", true)));
        assertEquals("true true true true false true", on(health.turn("weekly", false)));
        assertFalse(features.now().isWeekly());
        assertTrue(features.now().isFriend() && features.now().isReady() && features.now().isIdeas(), "the others stay");
        verify(publisher, never()).turn(anyString(), anyBoolean());
        assertEquals("true true false true false true", on(health.turn("ads", false)));
        assertEquals("true true false true false true", on(health.read().switches()));
        assertEquals(List.of("ready true, ideas true, weekly true, friend false", "ready true, ideas true, weekly true, friend true", "ready true, ideas true, weekly false, friend true"),
                mongo.findAll(AdminLogEntry.class).stream().filter(line -> line.getAction().equals("switch features")).map(AdminLogEntry::getDetail).toList());
    }

    /** Health is read every 30 seconds, so it never asks fal.ai itself. */
    @Test
    void theCreditIsOnlyWhatIsKnownAlready () {
        assertNull(health.read().credit());
        verifyNoInteractions(account);
        when(account.read(any(), any())).thenReturn(new FalAccount.Bill(FalAccount.State.ok, 8.5, List.of(), false));
        bill.of(7, false);
        assertEquals(new FalBill.Credit(8.5, Date.from(now), 10, true), health.read().credit());
        verify(account, times(1)).read(any(), any());
    }

    /** Apple may refuse the app without the sheet, so whoever switches it off is warned. The others need no warning. */
    @Test
    void theOkSheetIsSwitchedOffWithAWarning () {
        Health.Switch sheet = health.read().switches().get(3);
        assertEquals("consent true", sheet.id() + " " + sheet.on());
        assertTrue(sheet.warning().contains("rule 5.1.2") && sheet.warning().contains("18"), sheet.warning());
        assertEquals("true true true false false false", on(health.turn("consent", false)));
        assertEquals("true true true false false false", on(health.read().switches()));
        assertEquals(1, health.read().switches().stream().filter(one -> one.warning() != null).count());
        assertEquals("true true true true false false", on(health.turn("consent", true)));
    }

    private static String on (List<Health.Switch> switches) {
        return String.join(" ", switches.stream().map(one -> String.valueOf(one.on())).toList());
    }
}
