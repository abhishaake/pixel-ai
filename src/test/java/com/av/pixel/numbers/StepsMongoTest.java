package com.av.pixel.numbers;

import com.av.pixel.accounts.HourCounts;
import com.av.pixel.accounts.SessionCount;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.controller.v2.StepController;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.notices.NoticeIndexes;
import com.av.pixel.numbers.Funnel.Blocker;
import com.av.pixel.numbers.Funnel.Report;
import com.av.pixel.numbers.Funnel.Step;
import com.av.pixel.offers.OfferSettings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Which steps phones reached, as they send it and as the page Funnel shows it. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class StepsMongoTest {

    private static final String PHONE = "203.0.113.9";
    private static final ObjectMapper JSON = new ObjectMapper();

    private MoneyBench bench;
    private Steps steps;
    private Funnel funnel;
    private MockMvc web;
    private final ContentState switches = new ContentState();

    /** It is 12:30 on 10 January 2027. */
    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        new NoticeIndexes(bench.mongo).create();
        steps = steps(1000);
        ContentPublisher content = mock(ContentPublisher.class);
        when(content.state()).thenReturn(switches);
        funnel = new Funnel(bench.mongo, content, bench.clock);
        web = MockMvcBuilders.standaloneSetup(new StepController(steps)).setControllerAdvice(new ExceptionResolver()).build();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private Steps steps (int limit) {
        return new Steps(bench.mongo, limit, bench.clock);
    }

    private void send (String json) {
        steps.add(PHONE, json.replace('\'', '"').getBytes(StandardCharsets.UTF_8));
    }

    private static String first (String day, String... names) {
        return "{'first':'" + day + "','reached':['" + String.join("','", names) + "']}";
    }

    private static String day (String day, String... names) {
        return "{'days':[{'day':'" + day + "','names':['" + String.join("','", names) + "']}]}";
    }

    /** Every sum and its count */
    private Map<String, Long> sums () {
        Map<String, Long> sums = new TreeMap<>();
        bench.mongo.findAll(StepSum.class).forEach(sum -> sums.put(sum.getId(), sum.getCount()));
        return sums;
    }

    // ---- What phones send

    @Test
    void addsToSumsAndKeepsNothingElse () {
        String sent = "{'first':'2027-01-10','reached':['open','effect'],'days':[{'day':'2027-01-10','names':['open','effect','ok_no']},{'day':'2027-01-09','names':['open']}]}";
        send(sent);
        send(sent);
        assertEquals(Map.of("first:2027-01-10:open", 2L, "first:2027-01-10:effect", 2L, "day:2027-01-10:open", 2L, "day:2027-01-10:effect", 2L,
                "day:2027-01-10:ok_no", 2L, "day:2027-01-09:open", 2L), sums());
        bench.clock.move(Duration.ofHours(2));
        send(first("2027-01-10", "open"));
        Document row = bench.mongo.getCollection("step_sums").find(new Document("_id", "first:2027-01-10:open")).first();
        assertEquals(Set.of("_id", "kind", "day", "name", "count", "at"), row.keySet());
        assertEquals("first 2027-01-10 open 3", row.get("kind") + " " + row.get("day") + " " + row.get("name") + " " + row.get("count"));
        assertEquals(Date.from(bench.clock.instant()), row.getDate("at"), "the last change");
    }

    @Test
    void everyNameOfTheContractIsKnown () {
        List<String> names = List.of("open", "effect", "input", "create", "ok_shown", "ok_yes", "started", "done", "credits", "buy", "paid", "ok_no", "photo_bad", "words_bad",
                "wall", "not_now", "failed", "no_prices", "buy_cancelled", "buy_waiting", "buy_failed");
        assertEquals(Set.copyOf(names), Steps.NAMES);
        send(first("2027-01-10", names.toArray(String[]::new)));
        send(day("2027-01-10", names.toArray(String[]::new)));
        assertEquals(2 * names.size(), sums().size());
    }

    @Test
    void onlyDaysThatCanBeTrue () {
        for (String day : List.of("2026-10-11", "2027-01-12", "2028-01-10", "0001-01-01", "2027-02-30", "10.01.2027", "2027-1-10", "+999999999-12-31", "2027-01-10T10:00", "", " ")) {
            send(first(day, "open"));
            send(day(day, "open"));
        }
        send(day("2027-01-02", "open"));
        assertEquals(Map.of(), sums());
        send(first("2026-10-12", "open"));
        send(first("2027-01-11", "open"));
        send(day("2027-01-03", "open"));
        send(day("2027-01-11", "open"));
        assertEquals(Set.of("first:2026-10-12:open", "first:2027-01-11:open", "day:2027-01-03:open", "day:2027-01-11:open"), sums().keySet());
    }

    @Test
    void aNameCountsOnceAndNotTooManyAreRead () {
        send(first("2027-01-10", "open", "open", "Open", "$where", "new thing"));
        // The same day twice is one day
        send("{'days':[{'day':'2027-01-10','names':['open','open']},{'day':'2027-01-10','names':['open','wall']}]}");
        assertEquals(Map.of("first:2027-01-10:open", 1L, "day:2027-01-10:open", 1L, "day:2027-01-10:wall", 1L), sums());

        List<String> names = new ArrayList<>(Collections.nCopies(29, "new thing"));
        names.addAll(List.of("buy", "paid"));
        send(first("2027-01-10", names.toArray(String[]::new)));
        send("{'days':[" + String.join(",", Collections.nCopies(7, "{}")) + ",{'day':'2027-01-09','names':['open']},{'day':'2027-01-08','names':['open']}]}");
        assertTrue(sums().containsKey("first:2027-01-10:buy") && !sums().containsKey("first:2027-01-10:paid"), "30 names");
        assertTrue(sums().containsKey("day:2027-01-09:open") && !sums().containsKey("day:2027-01-08:open"), "8 days");
    }

    /** What is right in it counts all the same. */
    @Test
    void oddThingsAreLeftOutAndNeverRefused () throws Exception {
        for (String body : List.of("", " ", "null", "[]", "{}", "1", "'text'", "{", "{'first':", "nonsense", "{'first':null,'reached':null,'days':null}", "{'first':{},'reached':{'a':'open'},'days':{'a':1}}",
                "{'first':20270110,'reached':['open']}", "{'reached':['open']}", "{'first':'2027-01-10'}", "{'first':'2027-01-10','reached':'open'}", "{'days':['2027-01-10',null,7,[],{}]}",
                "{'days':[{'day':null,'names':['open']},{'day':['2027-01-10'],'names':['open']},{'day':'2027-01-10'},{'day':'2027-01-10','names':{'open':1}}]}",
                "[".repeat(5_000), "{'first':1e999999999,'days':" + "9".repeat(5_000) + "}")) {
            isFine(post("/api/v2/steps").content(body.replace('\'', '"')), body);
        }
        isFine(post("/api/v2/steps"), "no body");
        isFine(post("/api/v2/steps").content(new byte[]{(byte) 0xff, 0, (byte) 0xc3, 0x28}), "no text");
        assertEquals(Map.of(), sums());

        String mixed = "{'first':'2027-01-10','reached':[null,7,{},['open'],true,'effect'],'later':{'a':1},'days':[null,{'day':'2027-01-10','names':[null,1,['wall'],'ok_no'],'more':1}]}";
        isFine(post("/api/v2/steps").content(mixed.replace('\'', '"')), mixed);
        assertEquals(Map.of("first:2027-01-10:effect", 1L, "day:2027-01-10:ok_no", 1L), sums());
    }

    private void isFine (MockHttpServletRequestBuilder request, String what) throws Exception {
        MockHttpServletResponse response = web.perform(request.contentType("application/json")).andReturn().getResponse();
        assertEquals(200, response.getStatus(), what);
        JsonNode answer = JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertTrue(answer.get("success").asBoolean(), what);
        // Our answers leave out what is empty, and the app knows that
        assertNull(answer.get("data"), what);
        assertNull(response.getHeader("Set-Cookie"));
    }

    @Test
    void manyAtOnceLoseNothing () throws Exception {
        List<Callable<Object>> calls = Collections.nCopies(40, () -> {
            steps(1000).add(PHONE, "{\"first\":\"2027-01-10\",\"reached\":[\"open\",\"effect\"]}".getBytes(StandardCharsets.UTF_8));
            return true;
        });
        atOnce(calls);
        assertEquals(Map.of("first:2027-01-10:open", 40L, "first:2027-01-10:effect", 40L), sums());
    }

    // ---- The limit

    @Test
    void whoSendsTooMuchIsNoLongerCounted () {
        steps = steps(3);
        for (int i = 0; i < 5; i++) {
            send(first("2027-01-10", "open"));
        }
        assertEquals(Map.of("first:2027-01-10:open", 3L), sums());
        steps.add("198.51.100.1", first("2027-01-10", "open").replace('\'', '"').getBytes(StandardCharsets.UTF_8));
        assertEquals(4, sums().get("first:2027-01-10:open"), "somebody else is still counted");
        assertTrue(bench.mongo.findAll(SessionCount.class).stream().allMatch(count -> count.getId().contains(":steps:") && !count.getId().contains(PHONE)));
        bench.clock.move(Duration.ofHours(1));
        send(first("2027-01-10", "open"));
        assertEquals(5, sums().get("first:2027-01-10:open"));
    }

    /** One person can own a whole /48, so that counts as one too. */
    @Test
    void theLimitKnowsLargeNetworksAndNotTheNewSessions () {
        steps = steps(3);
        IntStream.range(0, 6).forEach(i -> steps.add("2001:db8:1:" + i + "00::/64", first("2027-01-10", "open").replace('\'', '"').getBytes(StandardCharsets.UTF_8)));
        assertEquals(3, sums().get("first:2027-01-10:open"));
        assertEquals(1, new HourCounts(bench.mongo, bench.clock).add("", "2001:db8:1::/48"), "new sessions have their own count");
        long before = bench.mongo.count(new Query(), SessionCount.class);
        send("{'first':'2027-01-10','reached':['new thing']}");
        assertEquals(before, bench.mongo.count(new Query(), SessionCount.class), "nothing to add is not counted");
    }

    // ---- What the admin page shows

    private void sum (String kind, String day, String name, long count) {
        bench.mongo.insert(new StepSum().setId(kind + ":" + day + ":" + name).setKind(kind).setDay(day).setName(name).setCount(count));
    }

    @Test
    void theFunnelAddsUpTheDays () throws Exception {
        sum("first", "2027-01-10", "open", 100);
        sum("first", "2027-01-04", "open", 20);
        sum("first", "2027-01-03", "open", 7);
        sum("first", "2027-01-11", "open", 9);
        sum("first", "2027-01-10", "effect", 60);
        sum("first", "2027-01-10", "done", 11);
        sum("first", "2027-01-09", "credits", 30);
        sum("first", "2027-01-09", "wall", 5);
        sum("day", "2027-01-10", "open", 1_000);
        sum("day", "2027-01-10", "ok_no", 6);
        sum("day", "2027-01-04", "ok_no", 8);
        sum("day", "2027-01-03", "ok_no", 50);
        sum("day", "2027-01-09", "wall", 20);
        sum("day", "2027-01-09", "failed", 1);

        Report report = funnel.of(7);
        assertEquals(new Report("2027-01-04", "2027-01-10", false, List.of(new Step("open", 120), new Step("effect", 60), new Step("input", 0), new Step("create", 0),
                new Step("ok_shown", 0), new Step("ok_yes", 0), new Step("started", 0), new Step("done", 11)),
                List.of(new Step("open", 120), new Step("credits", 30), new Step("buy", 0), new Step("paid", 0)),
                List.of(new Blocker("wall", 20), new Blocker("ok_no", 14), new Blocker("failed", 1)), new Funnel.Offers(false, 0, 0, 0, 0)), report);
        assertEquals(127, funnel.of(30).result().getFirst().phones());
        assertEquals(List.of("2026-12-12", "2026-10-13"), List.of(funnel.of(30).from(), funnel.of(90).from()));
        String json = JSON.writeValueAsString(report);
        assertTrue(json.startsWith("{\"from\":\"2027-01-04\",\"to\":\"2027-01-10\",\"okIsOff\":false,\"result\":[{\"name\":\"open\",\"phones\":120}"), json);
        assertTrue(json.endsWith("{\"name\":\"failed\",\"times\":1}],\"offer\":{\"on\":false,\"given\":0,\"seen\":0,\"bought\":0,\"normal\":0}}"), json);

        switches.setOffConsent(true);
        assertTrue(funnel.of(7).okIsOff());
        for (int days : List.of(0, 1, 31, -7)) {
            assertEquals("form", assertThrows(Refusal.class, () -> funnel.of(days)).getData().get("code"));
        }
    }

    /** Four sums that only the server writes, because the address for phones is open to everybody. */
    @Test
    void offersAreCountedByTheServerAlone () {
        String[] names = {"offer_given", "offer_seen", "offer_bought", "offer_normal"};
        send(first("2027-01-10", names));
        send(day("2027-01-10", names));
        assertEquals(Map.of(), sums());

        for (int i = 0; i < names.length; i++) {
            for (int j = 0; j <= i; j++) {
                steps.count(names[i]);
            }
        }
        sum("day", "2027-01-04", "offer_given", 10);
        sum("day", "2027-01-03", "offer_given", 100);
        bench.mongo.save(new OfferSettings().setOn(true));
        assertEquals(new Funnel.Offers(true, 11, 2, 3, 4), funnel.of(7).offer());
        assertEquals(111, funnel.of(30).offer().given());
        assertEquals(List.of(), funnel.of(7).blockers(), "they are no blockers");
    }

    @Test
    void withoutAnythingThereAreZeros () {
        Report report = funnel.of(30);
        assertEquals(List.of(8, 4, 0), List.of(report.result().size(), report.pay().size(), report.blockers().size()));
        assertTrue(report.result().stream().allMatch(step -> step.phones() == 0));
        assertFalse(report.okIsOff());
    }

    /** What phones send is what the page shows. */
    @Test
    void fromThePhoneToThePage () {
        send("{'first':'2027-01-10','reached':['open','effect','input','create','ok_shown'],'days':[{'day':'2027-01-10','names':['open','ok_no']}]}");
        send(first("2027-01-09", "open"));
        Report report = funnel.of(7);
        assertEquals(List.of(2L, 1L, 1L, 1L, 1L, 0L, 0L, 0L), report.result().stream().map(Step::phones).toList());
        assertEquals(List.of(new Blocker("ok_no", 1)), report.blockers());
    }
}
