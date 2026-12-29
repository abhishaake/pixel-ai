package com.av.pixel.engines;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.engines.FalAccount.Bill;
import com.av.pixel.engines.FalAccount.State;
import com.av.pixel.engines.FalAccount.Use;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import static com.av.pixel.engines.FakeFalMoney.KEY;
import static com.av.pixel.engines.FakeFalMoney.day;
import static com.av.pixel.engines.FakeFalMoney.page;
import static com.av.pixel.engines.FakeFalMoney.row;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FalAccountTest {

    private static final LocalDate FROM = LocalDate.parse("2027-01-04"), TO = LocalDate.parse("2027-01-10");

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private FakeFalMoney fal;
    private FalAccount account;

    @BeforeEach
    void setUp () throws IOException {
        log.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(log);
        fal = new FakeFalMoney();
        account = account(KEY, 1000, 4000);
    }

    /** Whatever happened in a test, no key, name, address or words of fal may be in the log. And no [CRITICAL], or Health would become red. */
    @AfterEach
    void nothingPrivateWasLogged () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(log);
        fal.close();
        for (ILoggingEvent line : log.list) {
            for (String hidden : List.of(KEY, "a-secret", "http://", "CRITICAL", "their words")) {
                assertFalse(line.getFormattedMessage().contains(hidden) || line.getThrowableProxy() != null, line.getFormattedMessage());
            }
        }
    }

    private FalAccount account (String key, int each, int whole) {
        return new FalAccount(key, fal.url(), Duration.ofMillis(each), Duration.ofMillis(whole));
    }

    private Bill read () {
        return account.read(FROM, TO);
    }

    @Test
    void asksExactlyThisAndUsesTheFinalCost () {
        fal.credit(24.5);
        fal.usage(page(null, day("2027-01-09", row("fal-ai/one", "video", 2, 0.56), row("fal-ai/two", "image", 3, 0.03)), day("2027-01-10")));
        assertEquals(new Bill(State.ok, 24.5, List.of(new Use(TO.minusDays(1), "fal-ai/one", "video", 2, 0.56), new Use(TO.minusDays(1), "fal-ai/two", "image", 3, 0.03)), false), read());
        assertEquals(List.of("/account/billing?expand=credits", "/models/usage?start=2027-01-04&end=2027-01-11&timezone=UTC&timeframe=day&expand=time_series"), fal.asked);
        assertTrue(log.list.isEmpty());
    }

    @Test
    void readsAllPages () {
        fal.usage(page("Mg==", day("2027-01-09", row("a/b", "video", 1, 0.25))), page("x&start=1", day("2027-01-09", row("a/b", "video", 1, 0.25))), page(null, day("2027-01-10", row("a/b", "video", 1, 0.5))));
        Bill bill = read();
        assertEquals("ok 3 false", bill.state() + " " + bill.uses().size() + " " + bill.cut());
        assertTrue(fal.asked.get(2).endsWith("&expand=time_series&cursor=Mg%3D%3D"), fal.asked.get(2));
        assertTrue(fal.asked.get(3).endsWith("&cursor=x%26start%3D1"), fal.asked.get(3));
    }

    @Test
    void pagesWithoutAnEndAreCut () {
        fal.usage(page("same", day("2027-01-09", row("a/b", "video", 1, 0.25))));
        Bill bill = read();
        assertEquals("ok 2 true 3", bill.state() + " " + bill.uses().size() + " " + bill.cut() + " " + fal.asked.size(), "the same page never comes twice");

        fal.usage(IntStream.range(0, FalAccount.MOST_PAGES + 5).mapToObj(i -> page("c" + i, day("2027-01-09", row("a/b", "video", 1, 0.25)))).toArray(String[]::new));
        bill = read();
        assertEquals("ok 50 true", bill.state() + " " + bill.uses().size() + " " + bill.cut());

        fal.usage(page(null).replace("false", "true"));
        assertTrue(read().cut(), "more without saying where");
    }

    @Test
    void withoutAKeyNobodyIsAsked () {
        for (String none : new String[]{null, "", "  "}) {
            assertEquals(new Bill(State.no_key, null, null, false), account(none, 1000, 1000).read(FROM, TO));
        }
        assertEquals(State.key, account("k\u00e9y\n1", 1000, 1000).read(FROM, TO).state(), "cannot be sent, and does not stop the server");
        assertTrue(fal.asked.isEmpty());
    }

    @Test
    void everyFailureHasAName () {
        for (Object[] one : new Object[][]{{401, State.key}, {403, State.key}, {429, State.busy}, {500, State.down}, {503, State.down}, {400, State.odd}, {302, State.odd}}) {
            fal.credit((int) one[0], "{\"error\":{\"message\":\"their words\"}}", 0);
            fal.usage((int) one[0], "{\"error\":{\"message\":\"their words\"}}", 0);
            assertEquals(new Bill((State) one[1], null, null, false), read(), String.valueOf(one[0]));
        }
        assertEquals(State.key, account("another", 1000, 1000).read(FROM, TO).state());
        fal.close();
        assertEquals(new Bill(State.down, null, null, false), read());
    }

    @Test
    void anOddAnswerIsNoMoney () {
        for (String odd : List.of("", "their words", "[]", "null", "{", "{}", "{\"credits\":null}", "{\"credits\":{\"current_balance\":\"24\"}}", "{\"credits\":{\"current_balance\":24,\"currency\":\"EUR\"}}",
                "{\"credits\":{\"current_balance\":1e999}}")) {
            fal.credit(200, odd, 0);
            Bill bill = read();
            assertEquals("odd null", bill.state() + " " + bill.credit(), odd);
            assertEquals(List.of(), bill.uses(), "the other half is still there");
        }
        fal.credit(24);
        String good = page(null, day("2027-01-09", row("a/b", "video", 1, 0.25)));
        for (String odd : List.of("", "{}", "{\"time_series\":{}}", good.replace("0.25", "null"), good.replace("cost_total", "total"), good.replace("USD", "EUR"), good.replace("2027-01-09T", "soon"), good.substring(9))) {
            fal.usage(odd);
            assertEquals(new Bill(State.odd, 24.0, null, false), read(), odd);
        }
    }

    @Test
    void daysAreInUtcAndOnlyThoseThatWereAsked () {
        fal.usage(page(null, day("2027-01-03", row("a/b", "video", 1, 1)), day("2027-01-11", row("a/b", "video", 1, 1)),
                day("2027-01-05", row("a/b", "video", 1, 2)).replace("T00:00:00+00:00", "T00:00:00+05:30"), "{\"bucket\":\"2027-01-06\",\"results\":[" + row("a/b", "video", 1, 3) + "]}"));
        assertEquals(List.of("2027-01-04 2.0", "2027-01-06 3.0"), read().uses().stream().map(use -> use.day() + " " + use.usd()).toList());
    }

    @Test
    void whoeverIsSlowIsNotWaitedFor () {
        account = account(KEY, 200, 5000);
        fal.credit(200, "{}", 3000);
        long before = System.nanoTime();
        assertEquals(new Bill(State.slow, null, null, false), read());
        assertTrue(Duration.ofNanos(System.nanoTime() - before).toMillis() < 2000);
        assertEquals(1, fal.asked.size(), "the other address is not tried too");

        account = account(KEY, 1000, 700);
        fal.credit(24);
        fal.usage(200, page("a", day("2027-01-09", row("a/b", "video", 1, 1))), 400);
        Bill bill = read();
        assertEquals(24, bill.credit());
        assertTrue(bill.state() == State.slow && bill.uses() == null || bill.cut(), "all pages together have an end: " + bill);
    }

    @Test
    void theAddressMustBeSafe () {
        for (String bad : List.of("http://api.fal.ai/v1", "ftp://x", "", "api.fal.ai", "http://localhost.example.com/v1")) {
            assertThrows(IllegalArgumentException.class, () -> new FalAccount(KEY, bad), bad);
        }
        assertNull(new FalAccount("", FalAccount.ADDRESS).read(FROM, TO).credit());
    }
}
