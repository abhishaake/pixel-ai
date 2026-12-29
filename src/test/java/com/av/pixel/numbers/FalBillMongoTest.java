package com.av.pixel.numbers;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.controller.v2.HealthController;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.credits.SpendDay;
import com.av.pixel.engines.FakeFalMoney;
import com.av.pixel.engines.FalAccount;
import com.av.pixel.engines.FalAccount.State;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.health.Health;
import com.av.pixel.health.Notes;
import com.av.pixel.numbers.FalBill.Day;
import com.av.pixel.numbers.FalBill.Model;
import com.av.pixel.numbers.FalBill.Report;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.engines.FakeFalMoney.KEY;
import static com.av.pixel.engines.FakeFalMoney.day;
import static com.av.pixel.engines.FakeFalMoney.page;
import static com.av.pixel.engines.FakeFalMoney.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The page fal.ai, with a fal on this computer. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class FalBillMongoTest {

    private static final String ADMIN = "a-test-admin-key-with-at-least-32-characters";

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private MoneyBench bench;
    private FakeFalMoney fal;
    private FalBill bill;

    /** It is 12:30 on 10 January 2027. */
    @BeforeEach
    void setUp () throws IOException {
        log.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(log);
        bench = new MoneyBench();
        fal = new FakeFalMoney();
        bill = bill(KEY);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(log);
        fal.close();
        bench.close();
        assertTrue(log.list.stream().noneMatch(line -> line.getFormattedMessage().contains(KEY)));
    }

    private FalBill bill (String key) {
        return new FalBill(bench.mongo, new FalAccount(key, fal.url()), bench.clock);
    }

    private void own (String day, long micros) {
        bench.mongo.insert(new SpendDay().setId(day).setSpent(micros));
    }

    private int asked () {
        return (int) fal.asked.stream().filter(path -> path.startsWith("/account")).count();
    }

    @Test
    void theirBillBesideOurs () {
        bench.mongo.insert(new AiModel().setId("h3").setName("H3 Turbo").setProvider("fal").setEndpoint("fal-ai/h3/image").setTextEndpoint("fal-ai/h3/text"));
        bench.mongo.insert(new AiModel().setId("h3b").setName("H3 Best").setProvider("fal").setEndpoint("fal-ai/h3/image"));
        bench.mongo.insert(new AiModel().setId("other").setName("Other").setProvider("another").setEndpoint("fal-ai/new"));
        own("2027-01-10", 560_000);
        own("2027-01-09", 250_000);
        own("2027-01-03", 9_000_000);
        fal.usage(page("Mg==", day("2027-01-10", row("fal-ai/h3/image", "video", 1, 0.25), row("fal-ai/new", "image", 4, 0.5))),
                page(null, day("2027-01-10", row("fal-ai/h3/image", "video", 1, 0.25)), day("2027-01-08", row("fal-ai/h3/text", "video", 1, 0.125), row("openrouter/router", "token", 900, 0.0625)),
                        day("2027-01-08", row("fal-ai/h3/image", "second", 5, 0.25))));
        Report week = bill.of(7, false);
        assertEquals("2027-01-04 2027-01-10 ok false", week.from() + " " + week.to() + " " + week.state() + " " + week.cut());
        assertEquals(1.4375, week.fal());
        assertEquals(0.81, week.own(), 1e-9);
        assertEquals(List.of(new Day("2027-01-10", 1.0, 0.56), new Day("2027-01-09", 0.0, 0.25), new Day("2027-01-08", 0.4375, 0)), week.days().subList(0, 3));
        assertEquals(7, week.days().size());
        assertEquals(List.of(new Model("H3 Best, H3 Turbo", "video", 2, 0.5), new Model("fal-ai/new", "image", 4, 0.5), new Model("H3 Best, H3 Turbo", "second", 5, 0.25),
                new Model("H3 Turbo", "video", 1, 0.125), new Model("Improve my words", "token", 900, 0.0625)), week.models());

        Report today = bill.of(1, false);
        assertEquals("2027-01-10 2027-01-10 1.0 0.56 1 2", today.from() + " " + today.to() + " " + today.fal() + " " + today.own() + " " + today.days().size() + " " + today.models().size());
        assertEquals(1, asked(), "both from one answer");
    }

    @Test
    void anAnswerIsKeptForFiveMinutes () {
        bill.of(30, false);
        Date first = bill.of(30, false).at();
        assertEquals(30, bill.of(30, false).days().size());
        bill.of(7, false);
        bill.of(1, false);
        assertEquals(1, asked(), "30 days contain the others");
        assertEquals(90, bill.of(90, false).days().size());
        assertEquals(2, asked());
        bench.clock.move(FalBill.KEEP.minusSeconds(1));
        bill.of(30, false);
        assertEquals(2, asked());
        bench.clock.move(Duration.ofSeconds(1));
        assertTrue(bill.of(30, false).at().after(first));
        assertEquals(3, asked());
        bill.of(30, true);
        assertEquals(4, asked(), "look again");
        assertTrue(fal.asked.contains("/models/usage?start=2026-10-13&end=2027-01-11&timezone=UTC&timeframe=day&expand=time_series"), fal.asked.toString());
        for (int days : List.of(0, 2, 8, 91, -7)) {
            assertThrows(Refusal.class, () -> bill.of(days, true));
        }
        assertEquals(4, asked());
    }

    @Test
    void onlyOneAsksAtATime () throws Exception {
        FalBill now = new FalBill(bench.mongo, new FalAccount(KEY, fal.url()), Clock.systemUTC());
        fal.credit(200, "{\"credits\":{\"current_balance\":50}}", 300);
        Callable<State> look = () -> now.of(30, true).state(), open = () -> now.of(7, false).state();
        assertEquals(Collections.nCopies(12, State.ok), atOnce(Stream.concat(Collections.nCopies(6, look).stream(), Collections.nCopies(6, open).stream()).toList()));
        assertEquals(1, fal.most.get());
        assertTrue(asked() <= 2, "the others take its answer: " + asked());
    }

    @Test
    void aFailureIsKeptTooAndTheLastCreditStays () {
        own("2027-01-10", 560_000);
        fal.credit(40);
        Date before = bill.of(7, false).at();
        bench.clock.move(Duration.ofMinutes(6));
        fal.credit(503, "", 0);
        Report report = bill.of(7, false);
        assertEquals("down 40.0 null 0.56 []", report.state() + " " + report.credit().usd() + " " + report.fal() + " " + report.own() + " " + report.models());
        assertEquals(before, report.credit().at());
        assertTrue(report.at().after(before));
        assertNull(report.days().getFirst().fal());
        assertEquals(State.down, bill.of(90, false).state());
        assertEquals(2, asked(), "nobody asks again at once");
        fal.credit(30);
        assertEquals("ok 30.0", bill.of(90, true).state() + " " + bill.credit().usd());
    }

    @Test
    void theCreditIsLowBelowTenDollarsOrThreeDays () {
        for (Object[] one : new Object[][]{{10.0, 7.0, 10.0, false}, {9.99, 7.0, 10.0, true}, {29.99, 70.0, 30.0, true}, {30.0, 70.0, 30.0, false}, {-1.0, 0.0, 10.0, true}}) {
            fal.credit((double) one[0]);
            fal.usage(page(null, day("2027-01-05", row("a/b", "video", 1, (double) one[1])), day("2027-01-03", row("a/b", "video", 1, 500))));
            bill.of(30, true);
            assertEquals(one[2] + " " + one[3], bill.credit().warnBelow() + " " + bill.credit().low());
        }
        // Without their usage, our own count says how fast it goes
        own("2027-01-09", 140_000_000);
        fal.credit(50);
        fal.usage(403, "{}", 0);
        assertEquals("key null", bill.of(7, true).state() + " " + bill.of(7, false).fal());
        assertEquals("60.0 true", bill.credit().warnBelow() + " " + bill.credit().low());
    }

    @Test
    void fewerDaysAreReadAnewWhenManyWereCut () {
        fal.usage(page("same", day("2027-01-09", row("a/b", "video", 1, 1))));
        assertTrue(bill.of(90, false).cut());
        fal.usage(page(null));
        assertFalse(bill.of(7, false).cut());
        assertEquals(2, asked());
    }

    @Test
    void theAnswerToThePage () throws Exception {
        MockMvc web = web(bill);
        JsonNode data = call(web, "/fal", ADMIN);
        assertEquals("ok 50.0 30 10.0 false", data.at("/state").asText() + " " + data.at("/credit/usd") + " " + data.get("days").size() + " " + data.at("/credit/warnBelow") + " " + data.at("/credit/low"));
        assertEquals(1, asked());
        call(web, "/fal?days=7&again=true", ADMIN);
        assertEquals(2, asked());
        for (int status : List.of(401, 403, 429, 500)) {
            fal.credit(status, "{\"error\":\"a-secret-name\"}", 0);
            fal.usage(status, "{\"error\":\"a-secret-name\"}", 0);
            assertTrue(call(web, "/fal?again=true", ADMIN).get("fal").isNull());
        }
        own("2027-01-10", 560_000);
        data = call(web(bill("")), "/fal?days=1", ADMIN);
        assertEquals("no_key null null null 0.56", data.at("/state").asText() + " " + data.get("at") + " " + data.get("credit") + " " + data.get("fal") + " " + data.get("own"));
        for (String wrong : List.of("/fal?days=8", "/fal?days=x", "/fal?again=x")) {
            assertEquals(400, status(web, wrong, ADMIN), wrong);
        }
    }

    @Test
    void onlyTheAdmin () throws Exception {
        for (String key : new String[]{null, "", ADMIN + "x"}) {
            assertEquals(404, status(web(bill), "/fal", key));
            assertEquals(404, status(web(bill), "/fal?days=7&again=true", key));
        }
        assertTrue(fal.asked.isEmpty());
    }

    private static MockMvc web (FalBill bill) {
        return MockMvcBuilders.standaloneSetup(new HealthController(mock(Health.class), mock(Notes.class), bill)).addInterceptors(new AccessRuleInterceptor(ADMIN))
                .setControllerAdvice(new ExceptionResolver()).build();
    }

    private static MockHttpServletResponse send (MockMvc web, String path, String key) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v2/admin" + path);
        return web.perform(key == null ? request : request.header(AccessRuleInterceptor.ADMIN_HEADER, key)).andReturn().getResponse();
    }

    private static int status (MockMvc web, String path, String key) throws Exception {
        return send(web, path, key).getStatus();
    }

    private static JsonNode call (MockMvc web, String path, String key) throws Exception {
        MockHttpServletResponse answer = send(web, path, key);
        String text = answer.getContentAsString();
        assertEquals(200, answer.getStatus(), text);
        assertFalse(text.contains(KEY) || text.contains("a-secret") || text.contains("127.0.0.1"), text);
        return new ObjectMapper().readTree(text).get("data");
    }
}
