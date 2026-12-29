package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.LiveContent;
import com.av.pixel.controller.v2.NoticeAdminController;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.numbers.Funnel;
import com.av.pixel.numbers.Numbers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static com.av.pixel.notices.NoticeBench.wants;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** What the admin page can do. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class NoticeAdminMongoTest {

    private static final String KEY = "a-test-admin-key-with-at-least-32-characters";
    private static final String IDEA = "/suggestions/diwali-2027";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final LiveContent content = mock(LiveContent.class);
    private final ContentPublisher publisher = mock(ContentPublisher.class);
    private NoticeBench bench;
    private MockMvc web;

    private record Answer (int status, JsonNode body) {
        JsonNode data () {
            return body.path("data");
        }

        String code () {
            return status + " " + data().path("code").asText();
        }

        /** Which fields are wrong */
        List<String> fields () {
            assertEquals("400 problems", code());
            return data().get("problems").findValuesAsText("field");
        }
    }

    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        when(content.linkProblem("effect:gone")).thenReturn("This effect is not live");
        web = server(NoticeBench.push(bench.apple, bench.clock));
    }

    private MockMvc server (ApplePush push) {
        AdminLog log = new AdminLog(bench.mongo);
        NoticeBench.Parts parts = bench.server;
        Suggestions suggestions = new Suggestions(bench.mongo, content, parts.ideas, parts.outbox, parts.devices, new Codes(bench.mongo), push, log, bench.clock);
        NoticeDesk desk = new NoticeDesk(bench.mongo, parts.features, parts.messages, parts.outbox, push, log, bench.clock);
        return MockMvcBuilders.standaloneSetup(new NoticeAdminController(suggestions, desk, new Numbers(bench.mongo, parts.devices, parts.outbox),
                        new Funnel(bench.mongo, publisher)))
                .addInterceptors(new AccessRuleInterceptor(KEY)).setControllerAdvice(new ExceptionResolver()).build();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private Answer call (MockMvc server, String method, String path, String body) {
        try {
            MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(method), "/api/v2/admin" + path).header(AccessRuleInterceptor.ADMIN_HEADER, KEY);
            MockHttpServletResponse response = server.perform(body == null ? request : request.contentType("application/json").content(body)).andReturn().getResponse();
            return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Answer call (String method, String path, String body) {
        return call(web, method, path, body);
    }

    private long in (int days) {
        return bench.clock.millis() + Duration.ofDays(days).toMillis();
    }

    private String idea (String title, String body, String link, Long from, Long to, Long updated) {
        try {
            return JSON.writeValueAsString(JSON.createObjectNode().put("title", title).put("body", body).put("link", link).put("from", from).put("to", to).put("updated", updated));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String idea (String title, Long updated) {
        return idea(title, "Walk through a sky of lights.", "effect:lantern-walk", in(0), in(7), updated);
    }

    /** A new one, as a draft. */
    private Answer draft () {
        Answer saved = call("PUT", IDEA, idea("New: Lantern Walk", null));
        assertEquals(200, saved.status());
        return saved;
    }

    private String state () {
        return bench.mongo.findById("diwali-2027", Suggestion.class).getState();
    }

    /** The owner, with a phone. */
    private void owner () {
        String session = bench.session(bench.user("OWNER"));
        bench.server.devices.save("OWNER", session, wants("owner"));
    }

    private Answer test () {
        return call("POST", IDEA + "/test", "{\"user\":\"OWNER\"}");
    }

    private List<String> log () {
        return bench.mongo.findAll(AdminLogEntry.class).stream().map(entry -> entry.getAction() + ": " + entry.getDetail()).toList();
    }

    // ---- The funnel

    @Test
    void theFunnelHasItsAddress () {
        when(publisher.state()).thenReturn(new ContentState().setOffConsent(true));
        Answer usual = call("GET", "/funnel", null);
        assertEquals(200, usual.status());
        assertTrue(usual.data().get("okIsOff").asBoolean());
        assertEquals(List.of(8, 4, 0), List.of(usual.data().get("result").size(), usual.data().get("pay").size(), usual.data().get("blockers").size()));
        assertEquals("400 form", call("GET", "/funnel?days=8", null).code());
    }

    // ---- Who may

    @Test
    void withoutTheKeyThereIsNothing () throws Exception {
        draft();
        for (String address : List.of("GET /suggestions", "PUT " + IDEA, "POST " + IDEA + "/test", "POST " + IDEA + "/start", "POST " + IDEA + "/stop", "DELETE " + IDEA,
                "GET /messages", "PUT /messages", "GET /features", "PUT /features", "GET /numbers", "GET /numbers?days=7", "GET /funnel", "GET /funnel?days=90")) {
            String[] parts = address.split(" ");
            for (String key : new String[]{null, "", KEY + "x"}) {
                MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(parts[0]), "/api/v2/admin" + parts[1]).contentType("application/json").content("{}");
                if (key != null) {
                    request.header(AccessRuleInterceptor.ADMIN_HEADER, key);
                }
                assertEquals(404, web.perform(request).andReturn().getResponse().getStatus(), address);
            }
        }
        assertEquals(1, bench.mongo.count(new Query(), Suggestion.class));
        assertEquals(1, log().size());
    }

    // ---- Writing

    @Test
    void anIdeaIsWrittenAndRead () throws Exception {
        assertEquals(JSON.readTree("{\"push\":true,\"suggestions\":[]}"), call("GET", "/suggestions", null).data());
        Answer saved = draft();
        assertEquals(JSON.readTree("""
                {"id":"diwali-2027","title":"New: Lantern Walk","body":"Walk through a sky of lights.","link":"effect:lantern-walk","from":%d,"to":%d,
                "state":"draft","testedAt":null,"sent":0,"opened":0,"updated":%d,"wouldGet":0}""".formatted(in(0), in(7), in(0))), saved.data());
        bench.clock.move(Duration.ofSeconds(1));
        call("PUT", "/suggestions/second", idea("Second", null));
        JsonNode all = call("GET", "/suggestions", null).data().get("suggestions");
        assertEquals(List.of("second", "diwali-2027"), all.findValuesAsText("id"), "newest first");
        assertEquals(saved.data(), all.get(1));
        assertEquals(List.of("save suggestion: diwali-2027", "save suggestion: second"), log());
    }

    @Test
    void whatIsWrongIsSaidForEachField () {
        String at = IDEA;
        assertEquals(List.of("title", "body", "from", "to"), call("PUT", at, idea(" ", "", "effect:lantern-walk", null, null, null)).fields());
        assertEquals(List.of("title", "body", "from", "to"), call("PUT", at, "{}").fields());
        assertEquals(List.of("title"), call("PUT", at, idea("x".repeat(41), null)).fields());
        assertEquals(List.of("body"), call("PUT", at, idea("Title", "x".repeat(121), "effect:lantern-walk", in(0), in(7), null)).fields());
        assertEquals(List.of("to"), call("PUT", at, idea("Title", "Body", "effect:lantern-walk", in(1), in(1), null)).fields());
        assertEquals(List.of("to"), call("PUT", at, idea("Title", "Body", "effect:lantern-walk", in(0), in(30) + 1, null)).fields());
        Answer link = call("PUT", at, idea("Title", "Body", "effect:gone", in(0), in(7), null));
        assertEquals("[{\"field\":\"link\",\"text\":\"This effect is not live\"}]", link.data().get("problems").toString());
        for (String id : List.of("Diwali", "a_b", "x".repeat(41), "a:b")) {
            assertEquals(List.of("id"), call("PUT", "/suggestions/" + id, idea("Title", null)).fields());
        }
        assertEquals(0, bench.mongo.count(new Query(), Suggestion.class));
        assertEquals(200, call("PUT", at, idea("\uD83C\uDF89".repeat(40), "x".repeat(120), "effect:lantern-walk", in(0), in(30), null)).status());
    }

    @Test
    void nobodyWritesOverSomebodyElse () throws Exception {
        long first = draft().data().get("updated").asLong();
        assertEquals("409 changed", call("PUT", IDEA, idea("Mine", null)).code(), "somebody made it in the meantime");
        assertEquals("409 changed", call("PUT", "/suggestions/other", idea("Mine", first)).code(), "somebody deleted it");
        long second = call("PUT", IDEA, idea("Changed", first)).data().get("updated").asLong();
        assertTrue(second > first, "also within the same millisecond");
        assertEquals("409 changed", call("PUT", IDEA, idea("Mine", first)).code());
        assertEquals("Changed", bench.mongo.findById("diwali-2027", Suggestion.class).getTitle());

        for (String path : List.of(IDEA, "/suggestions/new")) {
            Long seen = path.equals(IDEA) ? second : null;
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String title = "Writer " + i;
                calls.add(() -> call("PUT", path, idea(title, seen)).status());
            }
            assertEquals(1, atOnce(calls).stream().filter(status -> status == 200).count(), path);
        }
    }

    // ---- From a draft to people

    @Test
    void notWithoutATest () {
        draft();
        owner();
        assertEquals("409 test", call("POST", IDEA + "/start", null).code());
        assertEquals("draft", state());
        // At night, and on the owner's phone that wants no ideas
        bench.clock.move(Duration.ofHours(8));
        Answer sent = test();
        assertEquals("{\"sent\":1}", sent.data().toString());
        assertEquals("tested", state());
        JsonNode message = bench.apple.got.getFirst().body();
        assertEquals("Test: New: Lantern Walk", message.at("/aps/alert/title").asText());
        assertEquals("idea effect:lantern-walk", message.get("kind").asText() + " " + message.get("link").asText());
        assertEquals("on", call("POST", IDEA + "/start", null).data().get("state").asText());
        assertEquals("on", call("POST", IDEA + "/start", null).data().get("state").asText(), "twice is the same");
        assertEquals(List.of("save suggestion: diwali-2027", "test suggestion: diwali-2027 with OWNER, phones: 1", "start suggestion: diwali-2027"), log());
        Suggestion idea = bench.mongo.findById("diwali-2027", Suggestion.class);
        assertEquals(0, idea.getSent(), "a test is nobody's idea");
        assertEquals(0, call("GET", "/features", null).data().at("/push/sentToday").asInt());
        assertEquals(0, bench.mongo.count(new Query(), IdeaPerson.class));
    }

    @Test
    void aChangedTextNeedsANewTest () {
        long updated = draft().data().get("updated").asLong();
        owner();
        test();
        // Only another time: these are still the words that somebody saw
        Answer later = call("PUT", IDEA, idea("New: Lantern Walk", "Walk through a sky of lights.", "effect:lantern-walk", in(1), in(9), updated));
        assertEquals("tested", later.data().get("state").asText());
        assertFalse(later.data().get("testedAt").isNull());
        updated = later.data().get("updated").asLong();
        for (String[] change : new String[][]{{"Other", "Walk through a sky of lights.", "effect:lantern-walk"}, {"Other", "Other words", "effect:lantern-walk"},
                {"Other", "Other words", "page:credits"}}) {
            Answer changed = call("PUT", IDEA, idea(change[0], change[1], change[2], in(1), in(9), updated));
            assertEquals("draft null", changed.data().get("state").asText() + " " + changed.data().get("testedAt").asText());
            assertEquals("409 test", call("POST", IDEA + "/start", null).code());
            updated = changed.data().get("updated").asLong();
            bench.clock.move(Duration.ofSeconds(1));
            assertEquals(200, test().status());
            assertEquals("tested", state());
        }
        assertEquals(200, call("POST", IDEA + "/start", null).status());
    }

    /** While Apple is asked somebody writes other words. */
    @Test
    void aTestOfOldWordsDoesNotCount () {
        long updated = draft().data().get("updated").asLong();
        owner();
        bench.apple.answers = request -> {
            assertEquals(200, call("PUT", IDEA, idea("Nobody saw this", updated)).status());
            return Reply.OK;
        };
        assertEquals(200, test().status());
        assertEquals("draft", state());
        assertEquals("409 test", call("POST", IDEA + "/start", null).code());
    }

    @Test
    void aTestSaysWhatIsWrong () {
        assertEquals("404 missing", test().code());
        draft();
        Answer none = test();
        assertEquals("409 nophone", none.code());
        assertTrue(none.body().toString().contains("This user has no phone that allows messages"));
        assertEquals("409 nophone", call("POST", IDEA + "/test", "{}").code());
        owner();
        assertEquals("409 nokey", call(server(NoticeBench.withoutKey()), "POST", IDEA + "/test", "{\"user\":\"OWNER\"}").code());
        bench.apple.answers = request -> null;
        assertTrue(test().body().toString().contains("Apple did not answer"));
        bench.apple.answers = request -> Reply.no(400, "BadDeviceToken");
        bench.clock.move(Duration.ofSeconds(1));
        Answer refused = test();
        assertEquals("409 apple", refused.code());
        assertTrue(refused.body().toString().contains("Apple refused it: BadDeviceToken"));
        assertEquals("409 nophone", test().code(), "the phone was deleted");
        assertEquals("draft", state());
    }

    /** One of two phones is enough. A second test in the same millisecond is no problem either. */
    @Test
    void aTestGoesToAllPhonesOfThatPerson () {
        draft();
        owner();
        bench.signedIn("OWNER", "tablet");
        assertEquals(2, test().data().get("sent").asInt());
        bench.apple.answers = request -> request.phone().equals(phone("tablet")) ? Reply.no(503, "ServiceUnavailable") : Reply.OK;
        assertEquals(1, test().data().get("sent").asInt());
        assertEquals("tested", state());
    }

    @Test
    void stoppingAndDeleting () {
        long updated = draft().data().get("updated").asLong();
        owner();
        test();
        call("POST", IDEA + "/start", null);
        assertEquals("409 on", call("PUT", IDEA, idea("Other", updated)).code());
        assertEquals("409 on", call("DELETE", IDEA, null).code());

        String session = bench.session(bench.user("A1"));
        bench.server.devices.save("A1", session, wants("A1").setIdeas(true));
        bench.mongo.updateFirst(Query.query(Criteria.where("userCode").is("A1")), Update.update("seenAt", new Date(in(-2))), Device.class);
        assertEquals(1, call("GET", "/suggestions", null).data().at("/suggestions/0/wouldGet").asInt());
        bench.server.lookForIdeas();
        assertEquals(1, bench.server.outbox.waiting());
        int before = bench.apple.got.size();
        Answer stopped = call("POST", IDEA + "/stop", null);
        assertEquals("tested", stopped.data().get("state").asText());
        assertEquals(0, bench.server.outbox.waiting());
        bench.run();
        assertEquals(before, bench.apple.got.size());
        assertEquals("409 changed", call("PUT", IDEA, idea("Other", updated - 1)).code());

        call("POST", IDEA + "/start", null);
        bench.clock.move(Duration.ofDays(7));
        assertEquals("done", call("GET", "/suggestions", null).data().at("/suggestions/0/state").asText());
        assertEquals("409 on", call("DELETE", IDEA, null).code());
        assertEquals("409 test", call("POST", IDEA + "/start", null).code());
        call("POST", IDEA + "/stop", null);
        assertEquals(List.of("to"), call("POST", IDEA + "/start", null).fields(), "its time is over");
        assertEquals(200, call("DELETE", IDEA, null).status());
        for (String[] gone : new String[][]{{"DELETE", IDEA}, {"POST", IDEA + "/stop"}, {"POST", IDEA + "/start"}}) {
            assertEquals("404 missing", call(gone[0], gone[1], null).code());
        }
        assertEquals("delete suggestion: diwali-2027", log().getLast());
    }

    @Test
    void whatIsNotLiveAnyMoreDoesNotStart () {
        draft();
        owner();
        test();
        when(content.linkProblem("effect:lantern-walk")).thenReturn("This effect is not live");
        assertEquals(List.of("link"), call("POST", IDEA + "/start", null).fields());
        assertEquals("tested", state());
    }

    // ---- Texts

    @Test
    void theTextsOfMessages () throws Exception {
        assertEquals(JSON.readTree("""
                {"updated":null,"texts":{"readyTitle":"{effect} is ready","readyVideo":"Tap to watch it.","readyPicture":"Tap to see it.",
                "failedTitle":"That one didn’t work","failedBody":"Your {credits} credits are back.","failedFree":"No credits were used."},
                "example":{"title":"Birthday Wish is ready","body":"Tap to watch it."}}"""), call("GET", "/messages", null).data());
        Answer saved = call("PUT", "/messages", "{\"updated\":null,\"texts\":{\"readyTitle\":\" {effect} waits for you \",\"readyVideo\":\"Watch it now.\"}}");
        assertEquals("{\"title\":\"Birthday Wish waits for you\",\"body\":\"Watch it now.\"}", saved.data().get("example").toString());
        assertEquals("Tap to see it.", saved.data().at("/texts/readyPicture").asText(), "a text that is not named is the usual one");
        assertEquals("409 changed", call("PUT", "/messages", "{\"updated\":null,\"texts\":{}}").code());
        long updated = saved.data().get("updated").asLong();

        bench.signedIn(bench.user("A1"), "A1");
        bench.item("A1", "a", Outcome.DONE);
        bench.clock.move(Duration.ofSeconds(4));
        bench.run();
        assertEquals("Birthday Wish waits for you", bench.apple.got.getFirst().body().at("/aps/alert/title").asText());

        assertEquals(List.of("readyTitle"), texts("readyTitle", "x".repeat(61), updated).fields());
        assertEquals(List.of("readyVideo"), texts("readyVideo", "x".repeat(121), updated).fields());
        for (String text : List.of("", " ", "{name}", "{effect", "a } b", "{{effect}}", "{Effect}")) {
            assertEquals(List.of("readyTitle"), texts("readyTitle", text, updated).fields(), text);
        }
        assertEquals(List.of("nothing"), texts("nothing", "Text", updated).fields());
        assertEquals(200, call("PUT", "/messages", "{\"updated\":" + updated + "}").status());
        assertEquals("Birthday Wish is ready", call("GET", "/messages", null).data().at("/example/title").asText());
        assertEquals(List.of("change messages: readyTitle, readyVideo", "change messages: "), log());
    }

    private Answer texts (String name, String text, long updated) {
        return call("PUT", "/messages", "{\"updated\":" + updated + ",\"texts\":{\"" + name + "\":\"" + text + "\"}}");
    }

    // ---- Switches

    @Test
    void theSwitches () throws Exception {
        assertEquals(JSON.readTree("""
                {"updated":null,"ready":true,"ideas":true,"weekly":false,"friend":false,
                "push":{"on":true,"sentToday":0,"givenUpToday":0,"waiting":0,"lastProblem":null}}"""), call("GET", "/features", null).data());
        Answer saved = call("PUT", "/features", "{\"updated\":null,\"ready\":false,\"ideas\":true,\"weekly\":true,\"friend\":false}");
        assertEquals("false true true false", switches(saved));
        assertFalse(bench.server().features.now().isReady(), "at once on all servers");
        assertEquals("409 changed", call("PUT", "/features", "{\"ready\":true}").code());
        long updated = saved.data().get("updated").asLong();
        assertEquals("true true true false", switches(call("PUT", "/features", "{\"updated\":" + updated + ",\"ready\":true}")), "what is not named stays");
        assertEquals(2, log().size());

        List<Callable<Integer>> calls = new ArrayList<>();
        long seen = call("GET", "/features", null).data().get("updated").asLong();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> call("PUT", "/features", "{\"updated\":" + seen + ",\"friend\":true}").status());
        }
        assertEquals(1, atOnce(calls).stream().filter(status -> status == 200).count());
        bench.mongo.remove(new Query(), Features.Switches.class);
        calls.clear();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> call("PUT", "/features", "{\"friend\":true}").status());
        }
        assertEquals(1, atOnce(calls).stream().filter(status -> status == 200).count(), "the first time too");
    }

    private static String switches (Answer answer) {
        return answer.data().get("ready") + " " + answer.data().get("ideas") + " " + answer.data().get("weekly") + " " + answer.data().get("friend");
    }

    @Test
    void howTheMessagesGo () {
        bench.signedIn(bench.user("A1"), "A1");
        bench.item("A1", "yesterday", Outcome.DONE);
        bench.clock.move(Duration.ofSeconds(4));
        bench.run();
        bench.clock.move(Duration.ofDays(1));
        bench.item("A1", "a", Outcome.DONE);
        bench.clock.move(Duration.ofSeconds(4));
        bench.run();
        bench.apple.answers = request -> Reply.no(403, "InvalidProviderToken");
        bench.item("A1", "b", Outcome.DONE);
        bench.clock.move(Duration.ofSeconds(4));
        bench.server.turn();
        MockMvc same = server(bench.server.push);
        JsonNode push = call(same, "GET", "/features", null).data().get("push");
        assertEquals(List.of("1", "0", "1", "InvalidProviderToken"),
                List.of(push.get("sentToday").asText(), push.get("givenUpToday").asText(), push.get("waiting").asText(), push.get("lastProblem").asText()));
        bench.clock.move(Duration.ofMinutes(61));
        bench.server.turn();
        push = call(same, "GET", "/features", null).data().get("push");
        assertEquals(List.of(1, 1, 0), List.of(push.get("sentToday").asInt(), push.get("givenUpToday").asInt(), push.get("waiting").asInt()));
    }
}
