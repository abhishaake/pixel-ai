package com.av.pixel.offers;

import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.Margin;
import com.av.pixel.controller.v2.OfferAdminController;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.notices.OfferMail;
import com.av.pixel.payments.PackHistory;
import com.av.pixel.payments.Packs;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.av.pixel.offers.OfferBench.BIG;
import static com.av.pixel.offers.OfferBench.BIG_OFFER;
import static com.av.pixel.offers.OfferBench.SMALL;
import static com.av.pixel.offers.OfferBench.SMALL_OFFER;
import static com.av.pixel.offers.OfferBench.pack;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** The page Offer as the browser calls it. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OfferDeskMongoTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "a-test-admin-key-with-at-least-32-characters";
    private static final String BOTH = pair(BIG, BIG_OFFER, "499") + "," + pair(SMALL, SMALL_OFFER, "149");

    private MoneyBench money;
    private OfferBench bench;
    private MockMvc web;

    private record Answer (int status, JsonNode data) {
    }

    @BeforeEach
    void setUp () {
        money = new MoneyBench();
        bench = new OfferBench(money, money.clock);
        web = MockMvcBuilders.standaloneSetup(new OfferAdminController(bench.desk, mock(OfferMail.class))).addInterceptors(new AccessRuleInterceptor(KEY))
                .setControllerAdvice(new ExceptionResolver()).build();
    }

    @AfterEach
    void tearDown () {
        money.close();
    }

    private Answer call (String method, String body, String key) {
        try {
            MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(method), "/api/v2/admin/offer");
            request = key == null ? request : request.header(AccessRuleInterceptor.ADMIN_HEADER, key);
            MockHttpServletResponse response = web.perform(body == null ? request : request.contentType("application/json").content(body)).andReturn().getResponse();
            return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8)).path("data"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode read () {
        return call("GET", null, KEY).data();
    }

    private static String pair (String instead, String productId, String cents) {
        return "{\"instead\":\"" + instead + "\",\"productId\":\"" + productId + "\",\"usdCents\":" + cents + "}";
    }

    /** With the state that is there now */
    private Answer save (String changes) {
        return call("PUT", "{\"updated\":" + read().get("updated") + "," + changes + "}", KEY);
    }

    /** What is wrong, by field */
    private Map<String, String> problems (String changes) {
        Answer answer = save(changes);
        Map<String, String> problems = new TreeMap<>();
        if (answer.status() != 200) {
            assertEquals("400 problems", answer.status() + " " + answer.data().path("code").asText());
            answer.data().get("problems").forEach(one -> problems.put(one.get("field").asText(), one.get("text").asText()));
        }
        return problems;
    }

    @Test
    void beforeTheFirstChange () throws Exception {
        assertEquals(JSON.readTree("""
                {"updated":null,"on":false,"messages":false,"wait":1,"hours":48,"days":90,"lowestPercent":35,"pairs":[
                 {"instead":"pixel_v8_credits_285","productId":"pixel_v8_offer_285","credits":285,"normalCents":199,"usdCents":null,"normalPercent":67,"percent":null,"problem":"The US price is missing"},
                 {"instead":"pixel_v8_credits_1050","productId":"pixel_v8_offer_1050","credits":1050,"normalCents":699,"usdCents":null,"normalPercent":65,"percent":null,"problem":"The US price is missing"}]}"""), read());
        when(bench.content.livePacks()).thenReturn(List.of());
        JsonNode pair = read().get("pairs").get(0);
        assertEquals("This pack is not on the live credits page", pair.get("problem").asText());
        for (String field : List.of("credits", "normalCents", "normalPercent", "percent")) {
            assertTrue(pair.has(field) && pair.get(field).isNull(), field);
        }
    }

    @Test
    void onlyForTheAdmin () {
        assertEquals(404, call("GET", null, null).status());
        assertEquals(404, call("PUT", "{\"on\":true}", "wrong").status());
        assertEquals(0, money.mongo.count(new Query(), OfferSettings.class));
    }

    @Test
    void savingAndTheRecord () {
        Answer saved = save("\"pairs\":[" + BOTH + "],\"wait\":2,\"hours\":24");
        assertEquals(200, saved.status());
        assertEquals(List.of(money.clock.millis(), false, 2, 24, 90), List.of(saved.data().get("updated").asLong(), saved.data().get("on").asBoolean(),
                saved.data().get("wait").asInt(), saved.data().get("hours").asInt(), saved.data().get("days").asInt()));
        assertEquals(List.of(51, 56), List.of(saved.data().at("/pairs/0/percent").asInt(), saved.data().at("/pairs/1/percent").asInt()));
        assertTrue(saved.data().at("/pairs/0/problem").isNull());
        assertEquals(saved.data(), read());

        saved = save("\"on\":true");
        assertTrue(saved.data().get("on").asBoolean());
        assertEquals(24, saved.data().get("hours").asInt(), "what is not named stays");
        assertEquals(2, saved.data().get("pairs").size());
        List<AdminLogEntry> record = money.mongo.findAll(AdminLogEntry.class);
        assertEquals(List.of("change offer", "change offer"), record.stream().map(AdminLogEntry::getAction).toList());
        assertEquals("on, wait 2 h, 24 h, 90 days, pixel_v8_credits_1050 > pixel_v8_offer_1050 $4.99, pixel_v8_credits_285 > pixel_v8_offer_285 $1.49",
                record.getLast().getDetail());

        saved = save("\"messages\":true");
        assertTrue(saved.data().get("messages").asBoolean() && saved.data().get("on").asBoolean());
        assertTrue(money.mongo.findAll(AdminLogEntry.class).getLast().getDetail().startsWith("on, wait 2 h, 24 h, 90 days, messages by themselves, pixel_v8"));
        save("\"messages\":false");

        save("\"on\":false,\"pairs\":[]");
        assertEquals(0, read().get("pairs").size(), "empty is not the same as nothing");
        assertEquals("off, wait 2 h, 24 h, 90 days", money.mongo.findAll(AdminLogEntry.class).getLast().getDetail());
    }

    @Test
    void nobodyWritesOverSomebodyElse () {
        save("\"hours\":24");
        for (String old : List.of("null", "5")) {
            Answer answer = call("PUT", "{\"updated\":" + old + ",\"on\":false}", KEY);
            assertEquals("409 changed", answer.status() + " " + answer.data().get("code").asText());
        }
        assertEquals(400, call("PUT", "{\"wait\":\"abc\"}", KEY).status());
        assertEquals(24, read().get("hours").asInt());
    }

    @Test
    void theTimesHaveLimits () {
        assertEquals(Map.of("wait", "It must be 1 to 72 hours", "hours", "It must be 24 to 168 hours", "days", "It must be 30 to 365 days"),
                problems("\"wait\":0,\"hours\":23,\"days\":29"));
        assertEquals(3, problems("\"wait\":73,\"hours\":169,\"days\":366").size());
        assertEquals(Map.of(), problems("\"wait\":1,\"hours\":24,\"days\":30"));
        assertEquals(Map.of(), problems("\"wait\":72,\"hours\":168,\"days\":365"));
    }

    @Test
    void whatCanBeWrongWithAPair () {
        assertEquals(Map.of("on", "Add a pair first"), problems("\"on\":true,\"pairs\":[]"));
        assertEquals(Map.of("pairs.0.usdCents", "The US price is missing", "pairs.1.usdCents", "The US price is missing"), problems("\"on\":true"));
        assertEquals(Map.of(), problems("\"pairs\":[" + pair(BIG, BIG_OFFER, "null") + "]"), "not needed while it is off");
        assertEquals(Map.of("pairs", "There can be at most 10 pairs"), problems("\"pairs\":[" + String.join(",", Collections.nCopies(11, "null")) + "]"));

        Map<String, String> live = Map.of("pairs.0.instead", "This pack is not on the live credits page");
        assertEquals(live, problems("\"pairs\":[" + pair("old", "new", "100") + "]"));
        assertEquals("It must have 1 to 100 letters, digits, dots or _", problems("\"pairs\":[null]").get("pairs.0.productId"));
        for (String id : List.of("", "a b", "a-b", "a".repeat(101))) {
            assertEquals(Map.of("pairs.0.productId", "It must have 1 to 100 letters, digits, dots or _"), problems("\"pairs\":[" + pair(BIG, id, "499") + "]"), id);
        }
        assertEquals(Map.of("pairs.1.instead", "This pack is there twice", "pairs.1.productId", "This pack is there twice"),
                problems("\"pairs\":[" + pair(BIG, BIG_OFFER, "499") + "," + pair(BIG, BIG_OFFER, "499") + "]"));
        for (String id : List.of(BIG, SMALL)) {
            assertEquals(Map.of("pairs.0.productId", "This pack is on the credits page for everybody"), problems("\"pairs\":[" + pair(BIG, id, "499") + "]"));
        }
        assertEquals(Map.of("pairs.0.productId", "This pack gives 285 credits for ever. It needs a new product id"),
                problems("\"pairs\":[" + pair(BIG, SMALL_OFFER, "499") + "]"));
        for (int cents : List.of(699, 700)) {
            assertEquals(Map.of("pairs.0.usdCents", "It must be lower than the normal price"), problems("\"pairs\":[" + pair(BIG, BIG_OFFER, "" + cents) + "]"));
        }
        assertEquals(Map.of("pairs.0.usdCents", "Only 31% would be left. It must be at least 35%"), problems("\"pairs\":[" + pair(BIG, BIG_OFFER, "349") + "]"));
        for (int cents : List.of(1, 0, -5)) {
            assertEquals(Map.of("pairs.0.usdCents", "Only 0% would be left. It must be at least 35%"), problems("\"pairs\":[" + pair(BIG, BIG_OFFER, "" + cents) + "]"));
        }
        assertEquals("[]", money.mongo.findAll(PackHistory.class).stream().filter(pack -> pack.getId().equals("new")).toList().toString());
    }

    @Test
    void switchingOffAlwaysWorks () {
        save("\"on\":true,\"pairs\":[" + BOTH + "]");
        when(bench.content.livePacks()).thenReturn(List.of());
        assertEquals(Map.of(), problems("\"hours\":72"));
        assertEquals(Map.of(), problems("\"on\":false"));
        assertFalse(read().get("on").asBoolean());
        assertEquals(2, problems("\"on\":true").size(), "and not on again");
    }

    /** The database deletes an offer after the days that were said when it was given. More days count for it too, fewer do not. */
    @Test
    void moreDaysCountForOffersThatWereGivenBefore () {
        assertEquals(Map.of(), problems("\"on\":true,\"days\":30,\"pairs\":[" + BOTH + "]"));
        money.user("P1", 0);
        money.user("P2", 0);
        long end = bench.give("P1", BIG).until();
        bench.offers.unfinished("P2", BIG, 0.0);
        Date given = bench.ago(Duration.ZERO), forgotten = bench.row("P2").getGoneAt();
        money.clock.move(Duration.ofDays(20));
        for (int days : List.of(90, 30, 60)) {
            assertEquals(Map.of(), problems("\"days\":" + days));
            assertEquals(Date.from(given.toInstant().plus(Duration.ofDays(90))), bench.row("P1").getGoneAt(), days + " days");
        }
        assertEquals(end, bench.row("P1").getOffer().getTo().getTime());
        assertEquals(forgotten, bench.row("P2").getGoneAt(), "there was no offer");
        assertEquals(Map.of(), problems("\"days\":90"));
        money.clock.move(Duration.ofDays(11));
        money.mongo.remove(Query.query(Criteria.where("goneAt").lte(bench.ago(Duration.ZERO))), OfferPerson.class);
        assertNull(bench.give("P1", BIG));
    }

    /** Somebody may buy it a second later. */
    @Test
    void theCreditsOfANewOfferPackAreKeptBeforeItIsSaved () {
        assertEquals(Map.of(), problems("\"on\":true,\"pairs\":[" + pair("pixel_v8_credits_2400", "brand.new_2", "1199") + "]"));
        assertEquals(2400, new Packs(money.mongo).credits("brand.new_2"));
        assertEquals(Map.of("pairs.0.productId", "This pack gives 2400 credits for ever. It needs a new product id"),
                problems("\"pairs\":[" + pair("pixel_v8_credits_5200", "brand.new_2", "2499") + "]"));
        assertEquals(1, money.mongo.count(new Query(), PackHistory.class));
    }

    @Test
    void whatIsLeft () {
        int[][] cases = {{285, 149, 56}, {285, 99, 34}, {285, 199, 67}, {1050, 499, 51}, {1050, 399, 39}, {1050, 349, 31}, {1050, 699, 65}, {2400, 1199, 54}, {2400, 999, 45},
                {2400, 1499, 63}, {5200, 2499, 52}, {5200, 1999, 40}, {5200, 2999, 60}};
        for (int[] one : cases) {
            assertEquals(one[2], Margin.ofPack(one[0], one[1], OfferBench.packs()), one[0] + " for " + one[1]);
        }
        assertEquals(0, Margin.ofPack(285, 0, OfferBench.packs()));
        assertEquals(100, Margin.ofPack(285, 100, List.of(pack("a", 0, 100))));
    }
}
