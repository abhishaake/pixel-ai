package com.av.pixel.numbers;

import com.av.pixel.accounts.AccountIndexes;
import com.av.pixel.auth.Interceptor;
import com.av.pixel.controller.v2.EventController;
import com.av.pixel.controller.v2.FriendController;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.friends.Friends;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.notices.Device;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.notices.NoticeIndexes;
import com.av.pixel.numbers.Numbers.Came;
import com.av.pixel.numbers.Numbers.Day;
import com.av.pixel.numbers.Numbers.People;
import com.av.pixel.numbers.Numbers.Report;
import com.av.pixel.numbers.Numbers.Told;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.service.impl.UserTokenServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Our own counts, against rows made by hand. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class NumbersMongoTest {

    private MoneyBench bench;
    private NoticeBench.Parts parts;
    private Events events;
    private Numbers numbers;

    /** It is 12:30 on 10 January 2027. */
    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        new NoticeIndexes(bench.mongo).create();
        parts = new NoticeBench.Parts(bench.mongo, new JobStore(bench.mongo), NoticeBench.withoutKey(), bench.clock);
        events = new Events(bench.mongo, parts.ideas, parts.offerNotices, bench.clock);
        numbers = new Numbers(bench.mongo, parts.devices, parts.outbox, bench.clock);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private static Date at (String time) {
        return Date.from(Instant.parse(time + ":00Z"));
    }

    private void event (String user, String name, String day) {
        bench.mongo.insert(new Event().setId(user + ":" + name + ":" + day).setUserCode(user).setName(name).setDay(day));
    }

    private void item (String user, String name, Outcome outcome, String ended) {
        bench.mongo.insert(new Job().setId(user + ":" + name).setUserCode(user).setStage(Stage.ENDED).setOutcome(outcome).setEnded(at(ended)));
    }

    private void claim (String id, String user, String creditedAt) {
        bench.mongo.insert(new CreditClaim().setId(id).setUserCode(user).setCreditedAt(creditedAt == null ? null : at(creditedAt)));
    }

    private void visit (String user, String first, Boolean day1, Boolean day7, Boolean day30) {
        bench.mongo.insert(new Visit().setId(user).setUserCode(user).setFirst(first).setDay1(day1).setDay7(day7).setDay30(day30));
    }

    // ---- What the admin page shows

    @Test
    void peopleAreCountedOnce () {
        event("A", "open", "2027-01-10");
        event("A", "open", "2027-01-09");
        event("B", "open", "2027-01-04");
        event("B", "open", "2027-01-03");
        event("A", "saved", "2027-01-10");
        event("A", "shared", "2027-01-09");
        event("B", "credits", "2027-01-09");
        event("A", "tapped", "2027-01-09");
        event("B", "tapped", "2027-01-09");
        event("B", "tapped", "2027-01-03");
        item("A", "1", Outcome.DONE, "2027-01-10T00:00");
        item("A", "2", Outcome.DONE, "2027-01-04T00:00");
        item("B", "1", Outcome.DONE, "2027-01-09T23:59");
        item("B", "2", Outcome.DONE, "2027-01-03T23:59");
        item("C", "1", Outcome.FAILED, "2027-01-10T10:00");
        claim("APPLE:1", "A", "2027-01-10T01:00");
        claim("APPLE:2", "A", "2027-01-09T01:00");
        claim("GOOGLE:3", "D", "2027-01-08T01:00");
        claim("ADMOB:4", "E", "2027-01-10T01:00");
        claim("gift:5", "E", "2027-01-10T01:00");
        claim("APPLE:6", "E", null);
        claim("APPLE:7", "E", "2027-01-03T23:59");
        // What the guest did before was done by the same person
        bench.mongo.insert(new User().setCode("G").setGuest(true).setJoinedTo("B"));
        event("G", "open", "2027-01-09");
        event("G", "credits", "2027-01-08");
        item("G", "1", Outcome.DONE, "2027-01-08T10:00");

        Report report = numbers.of(7);
        assertEquals(List.of("2027-01-04", "2027-01-10", "People who made something, bought, or signed in. Days in UTC."),
                List.of(report.from(), report.to(), report.who()));
        assertEquals(new People(2, 2, 2, 1, 1, 1, 2), report.people());
        assertEquals(List.of(new Day("2027-01-10", 1, 1, 1, 0, 0, 1), new Day("2027-01-09", 2, 1, 0, 1, 1, 1), new Day("2027-01-08", 0, 1, 0, 0, 1, 1),
                new Day("2027-01-07", 0, 0, 0, 0, 0, 0), new Day("2027-01-06", 0, 0, 0, 0, 0, 0), new Day("2027-01-05", 0, 0, 0, 0, 0, 0),
                new Day("2027-01-04", 1, 1, 0, 0, 0, 0)), report.days());
        assertEquals(2, report.messages().opened());
        assertEquals(3, numbers.of(30).people().bought());
        assertEquals(List.of(30, 90), List.of(numbers.of(30).days().size(), numbers.of(90).days().size()));
        for (int days : List.of(0, 1, 31, -7)) {
            assertEquals("form", assertThrows(Refusal.class, () -> numbers.of(days)).getData().get("code"));
        }
    }

    /** Whoever was here first only yesterday could not come back yet. */
    @Test
    void whoCameBack () {
        visit("today", "2027-01-10", null, null, null);
        visit("yesterday", "2027-01-09", true, null, null);
        visit("before", "2027-01-08", true, null, null);
        visit("same", "2027-01-08", null, null, null);
        visit("day13", "2026-12-28", null, true, null);
        visit("day14", "2026-12-27", true, true, null);
        visit("day14b", "2026-12-27", null, null, null);
        visit("day36", "2026-12-05", null, true, true);
        visit("day37", "2026-12-04", null, null, true);
        visit("day90", "2026-10-13", true, true, true);
        visit("day91", "2026-10-12", true, true, true);
        bench.mongo.insert(new User().setCode("guest").setJoinedTo("day37"));
        visit("guest", "2026-12-04", true, true, true);

        assertEquals(new Numbers.Back(new Came(2, 1), new Came(0, 0), new Came(0, 0)), numbers.of(7).back());
        assertEquals(new Numbers.Back(new Came(5, 2), new Came(2, 1), new Came(0, 0)), numbers.of(30).back());
        assertEquals(new Numbers.Back(new Came(8, 3), new Came(5, 3), new Came(2, 2)), numbers.of(90).back());
    }

    @Test
    void howManyHearFromUs () {
        phone("A", "a1", true, true);
        phone("A", "a2", true, false);
        phone("B", "b1", false, true);
        phone("C", "gone", true, true);
        bench.mongo.updateFirst(Query.query(Criteria.where("userCode").is("C")), Update.update("expired", true), UserToken.class);
        Document sent = new Document("state", "sent").append("kind", "ready").append("due", at("2027-01-10T10:00")).append("sentAt", at("2027-01-10T10:01"));
        bench.mongo.getCollection("outbox").insertMany(List.of(new Document(sent).append("_id", "1"), new Document(sent).append("_id", "2").append("kind", "idea"),
                new Document(sent).append("_id", "3").append("kind", "test"), new Document(sent).append("_id", "4").append("state", "given-up"),
                new Document(sent).append("_id", "5").append("due", at("2027-01-03T23:58")).append("sentAt", at("2027-01-04T00:01")),
                new Document(sent).append("_id", "6").append("due", at("2027-01-03T10:00")).append("sentAt", at("2027-01-03T10:01"))));
        assertEquals(new Told(3, 2, 2, 3, 0), numbers.of(7).messages());
    }

    private void phone (String user, String name, boolean work, boolean ideas) {
        UserToken session = bench.mongo.insert(new UserToken().setTokenHash(name).setUserCode(user).setValidity(bench.clock.millis() + 1000));
        bench.mongo.insert(new Device().setId(NoticeBench.phone(name)).setUserCode(user).setSession(session.getId()).setWork(work).setIdeas(ideas ? true : null)
                .setSeenAt(at("2027-01-09T10:00")));
    }

    /** The tables hold everything that was ever made. Only the days that are asked for may be read. */
    @Test
    void doesNotReadWholeTables () {
        new JobStore(bench.mongo).prepare();
        new AccountIndexes(bench.mongo).create();
        for (int i = 0; i < 50; i++) {
            item("OLD" + i, "1", Outcome.DONE, "2026-01-10T00:00");
            bench.mongo.insert(new User().setCode("OLD" + i));
        }
        item("A", "1", Outcome.DONE, "2027-01-10T00:00");
        bench.mongo.insert(new User().setCode("G").setGuest(true).setJoinedTo("A"));
        bench.mongo.executeCommand("{profile: 2}");
        assertEquals(1, numbers.of(7).people().made());
        bench.mongo.executeCommand("{profile: 0}");
        for (String table : List.of("gen_jobs", bench.mongo.getCollectionName(User.class))) {
            Document read = bench.mongo.getCollection("system.profile").find(new Document("command.find", table)).first();
            assertEquals(1, read.getInteger("docsExamined"), table + " " + read.getString("planSummary"));
        }
    }

    /** More than are read at once. */
    @Test
    void manyPhones () {
        List<Object> phones = new ArrayList<>();
        UserToken alive = bench.mongo.insert(new UserToken().setTokenHash("a").setUserCode("A").setValidity(bench.clock.millis() + 1000));
        UserToken over = bench.mongo.insert(new UserToken().setTokenHash("b").setUserCode("A").setValidity(bench.clock.millis() - 1000));
        for (int i = 0; i < 2_100; i++) {
            phones.add(new Device().setId("phone" + i).setUserCode("A").setSession(i % 100 == 0 ? over.getId() : alive.getId()).setWork(i % 2 == 1)
                    .setSeenAt(at("2027-01-09T10:00")));
        }
        bench.mongo.insertAll(phones);
        assertEquals(new Told(2_079, 1_050, 0, 0, 0), numbers.of(7).messages());
    }

    @Test
    void nobodyIsNamed () throws Exception {
        for (String name : List.of("open", "saved", "tapped")) {
            event("PIXELPERSON", name, "2027-01-10");
        }
        item("PIXELPERSON", "1", Outcome.DONE, "2027-01-10T00:00");
        claim("APPLE:1", "PIXELPERSON", "2027-01-10T01:00");
        visit("PIXELPERSON", "2027-01-08", true, null, null);
        phone("PIXELPERSON", "a", true, true);
        String json = new ObjectMapper().writeValueAsString(numbers.of(30));
        assertFalse(json.contains("PIXELPERSON"), json);
        assertTrue(json.contains("\"back\":{\"day1\":{\"of\":1,\"came\":1}"), json);
    }

    @Test
    void withoutAnythingThereAreZeros () {
        Report report = numbers.of(30);
        assertEquals(new People(0, 0, 0, 0, 0, 0, 0), report.people());
        assertEquals(new Told(0, 0, 0, 0, 0), report.messages());
        assertEquals(new Day("2026-12-12", 0, 0, 0, 0, 0, 0), report.days().getLast());
    }

    // ---- What the app sends

    private List<String> counted () {
        return bench.mongo.findAll(Event.class).stream().map(Event::getId).sorted().toList();
    }

    @Test
    void oneForEachPersonNameAndDay () throws Exception {
        List<Callable<Object>> calls = Collections.nCopies(8, () -> {
            new Events(bench.mongo, parts.ideas, parts.offerNotices, bench.clock).add("A", List.of("open", "saved", "open"));
            return true;
        });
        atOnce(calls);
        assertEquals(List.of("A:open:2027-01-10", "A:saved:2027-01-10"), counted());
        assertEquals(1, bench.mongo.count(new Query(), Visit.class));
        assertEquals(1, numbers.of(7).people().open());
        bench.clock.move(Duration.ofHours(12));
        events.add("A", List.of("open"));
        assertEquals(3, counted().size());
        assertEquals(1, numbers.of(7).people().open());
    }

    @Test
    void onlyKnownNames () {
        List<String> names = new ArrayList<>(Collections.nCopies(9, "new thing"));
        names.add("shared");
        names.add("saved");
        events.add("A", names);
        assertEquals(List.of("A:shared:2027-01-10"), counted(), "at most 10 in one request");
        events.add("A", null);
        events.add("A", List.of());
        events.add("A", new ArrayList<>(Collections.singletonList(null)));
        events.add("A", List.of("tapped", "Open", "$where"));
        assertEquals(1, counted().size());
        assertEquals(0, bench.mongo.count(new Query(), Visit.class), "only open is a visit");
    }

    @Test
    void visitsRememberWhoCameBack () {
        int[][] days = {{0, 0, 0, 0}, {1, 1, 0, 0}, {2, 0, 0, 0}, {6, 0, 0, 0}, {7, 0, 1, 0}, {13, 0, 1, 0}, {14, 0, 0, 0}, {29, 0, 0, 0}, {30, 0, 0, 1}, {36, 0, 0, 1},
                {37, 0, 0, 0}};
        for (int[] day : days) {
            String user = "U" + day[0];
            events.add(user, List.of("open"));
            bench.clock.move(Duration.ofDays(day[0]));
            events.add(user, List.of("open"));
            Visit visit = bench.mongo.findById(user, Visit.class);
            assertEquals(Date.from(bench.clock.instant()), visit.getAt());
            assertEquals(List.of(day[1] == 1, day[2] == 1, day[3] == 1),
                    List.of(visit.getDay1() != null, visit.getDay7() != null, visit.getDay30() != null), day[0] + " days later");
        }
    }

    @Test
    void aTapOnAMessage () {
        events.opened("A", "ready", null);
        events.opened("A", "failed", "x");
        assertEquals(List.of("A:tapped:2027-01-10"), counted());
        for (String[] unknown : new String[][]{{"idea", "diwali"}, {"idea", null}, {"other", "x"}, {null, null}}) {
            events.opened("B", unknown[0], unknown[1]);
        }
        assertEquals(1, counted().size());
        bench.mongo.getCollection("suggestions").insertOne(new Document("_id", "diwali").append("state", "on"));
        bench.mongo.getCollection("outbox").insertOne(new Document("_id", "idea:diwali:B").append("userCode", "B").append("kind", "idea").append("done", List.of("x")));
        events.opened("B", "idea", "diwali");
        events.opened("B", "idea", "diwali");
        assertEquals(List.of("A:tapped:2027-01-10", "B:tapped:2027-01-10"), counted());
        assertEquals(1, bench.mongo.getCollection("suggestions").find().first().getInteger("opened"));
    }

    // ---- The addresses

    @Test
    void theAddressesOfTheApp () throws Exception {
        UserTokenServiceImpl tokens = new UserTokenServiceImpl(bench.repositories.getRepository(UserTokenRepository.class), bench.users, bench.mongo);
        Friends friends = mock(Friends.class);
        when(friends.read(any())).thenReturn(new Friends.View(false, null, null, null, null, null));
        MockMvc web = MockMvcBuilders.standaloneSetup(signedIn(new EventController(events), tokens), signedIn(new FriendController(friends), tokens))
                .setControllerAdvice(new ExceptionResolver()).build();
        String token = UserTokenHelper.generateToken();
        bench.user("P1", 0);
        bench.mongo.insert(new UserToken().setTokenHash(UserTokenHelper.hash(token)).setUserCode("P1").setValidity(System.currentTimeMillis() + 100_000));

        JsonNode none = answer(web, post("/api/v2/events").content("{\"names\":[\"open\",\"saved\",\"later\"]}").header("token", token));
        assertTrue(none.get("success").asBoolean());
        assertNull(none.get("data"));
        assertEquals(List.of("P1:open:2027-01-10", "P1:saved:2027-01-10"), counted());
        for (String body : List.of("{\"kind\":\"idea\",\"id\":\"diwali-2027\"}", "{\"kind\":\"ready\"}", "{\"kind\":\"new\",\"more\":[1]}", "{}")) {
            assertTrue(answer(web, post("/api/v2/opened").content(body).header("token", token)).get("success").asBoolean(), body);
        }
        assertEquals(3, counted().size());
        assertEquals("{\"on\":false}", answer(web, get("/api/v2/friend").header("token", token)).get("data").toString());

        for (MockHttpServletRequestBuilder request : List.of(post("/api/v2/events").content("{\"names\":[\"open\"]}"), post("/api/v2/opened").content("{}"),
                get("/api/v2/friend"), post("/api/v2/friend").content("{}"))) {
            assertEquals(401, web.perform(request.contentType("application/json")).andReturn().getResponse().getStatus());
        }
    }

    private <T> T signedIn (T controller, UserTokenServiceImpl tokens) {
        AspectJProxyFactory proxy = new AspectJProxyFactory(controller);
        proxy.setProxyTargetClass(true);
        proxy.addAspect(new Interceptor(tokens, bench.users));
        return proxy.getProxy();
    }

    private static JsonNode answer (MockMvc web, MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = web.perform(request.contentType("application/json")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        return new ObjectMapper().readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
