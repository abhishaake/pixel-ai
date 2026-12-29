package com.av.pixel.engines;

import com.av.pixel.engines.EngineHttp.Answer;
import com.av.pixel.engines.EngineHttp.NotConnected;
import com.av.pixel.engines.EngineHttp.TooLarge;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Our credit at fal.ai and what they billed, see https://fal.ai/docs/platform-apis/v1/account/billing and .../models/usage
 * It has a key of its own, which can read money and nothing else. The key that makes videos is never used here.
 * What fal writes stays out of our log, and the key out of everything.
 */
@Component
@Slf4j
public class FalAccount {

    static final String ADDRESS = "https://api.fal.ai/v1";
    private static final int LARGEST_ANSWER = 4 * 1024 * 1024;
    static final int MOST_PAGES = 50;
    private static final int LONGEST_NAME = 200;

    /** key: they do not accept our key. busy: we asked too often. odd: an answer that we do not understand */
    public enum State { ok, no_key, key, busy, slow, down, odd }

    /** @param unit what they count, such as video. Null when they do not say it */
    public record Use (LocalDate day, String endpoint, String unit, double quantity, double usd) {
    }

    /**
     * @param state  the first thing that went wrong
     * @param credit in dollars, null when it could not be read
     * @param uses   null when they could not be read. One model can be there more than once for a day
     * @param cut    there is more than we read, so the sums are too low
     */
    public record Bill (State state, Double credit, List<Use> uses, boolean cut) {
    }

    private static class No extends Exception {
        private final State state;

        No (State state, String code) {
            super(code);
            this.state = state;
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final String key;
    private final String address;
    private final Duration each;
    private final Duration whole;
    private final EngineHttp http;

    @Autowired
    public FalAccount (@Value("${engine.fal.billing-key:}") String key, @Value("${engine.fal.api:" + ADDRESS + "}") String address) {
        this(key, address, Duration.ofSeconds(10), Duration.ofSeconds(25));
    }

    /** @param each the longest for one call. @param whole the longest for all pages, because somebody waits for them */
    FalAccount (String key, String address, Duration each, Duration whole) {
        this.key = StringUtils.trimToEmpty(key);
        this.address = StringUtils.stripEnd(StringUtils.trimToEmpty(address), "/");
        URI uri = FalAddresses.uri(this.address);
        if (!FalAddresses.isHttps(uri) && !FalAddresses.isLocal(uri)) {
            throw new IllegalArgumentException("engine.fal.api must be an https address");
        }
        this.each = each;
        this.whole = whole;
        this.http = new EngineHttp(EngineHttp.CONNECT, each);
    }

    /** Both days are included, in UTC. */
    public Bill read (LocalDate from, LocalDate to) {
        if (key.isEmpty()) {
            return new Bill(State.no_key, null, null, false);
        }
        if (!StringUtils.isAsciiPrintable(key)) {
            // The HTTP client would repeat the key in its error. Only this page needs it, so the server starts all the same
            log.warn("engine.fal.billing-key contains characters that cannot be sent");
            return new Bill(State.key, null, null, false);
        }
        long end = System.nanoTime() + whole.toNanos();
        State state = State.ok;
        Double credit = null;
        try {
            credit = credit(ask("/account/billing?expand=credits", end));
        } catch (No no) {
            state = report("credit", no);
            if (state != State.key && state != State.odd) {
                return new Bill(state, null, null, false);
            }
        }
        try {
            List<Use> uses = new ArrayList<>();
            boolean cut = !readUses(from, to, end, uses);
            return new Bill(state, credit, uses, cut);
        } catch (No no) {
            State second = report("usage", no);
            return new Bill(state == State.ok ? second : state, credit, null, false);
        }
    }

    private static State report (String what, No no) {
        log.warn("fal.ai did not tell our {}: {}", what, no.getMessage());
        return no.state;
    }

    private static double credit (JsonNode answer) throws No {
        JsonNode credits = answer.path("credits");
        checkDollars(credits);
        return number(credits, "current_balance");
    }

    /** @return false when there is more than we read */
    private boolean readUses (LocalDate from, LocalDate to, long end, List<Use> uses) throws No {
        // The end is not included
        String address = "/models/usage?start=" + from + "&end=" + to.plusDays(1) + "&timezone=UTC&timeframe=day&expand=time_series";
        Set<String> seen = new HashSet<>();
        String cursor = null;
        for (int page = 0; page < MOST_PAGES && (page == 0 || System.nanoTime() < end); page++) {
            JsonNode answer = ask(cursor == null ? address : address + "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8), end);
            JsonNode days = answer.path("time_series");
            if (!days.isArray()) {
                throw new No(State.odd, "no-list");
            }
            for (JsonNode day : days) {
                LocalDate date = day(day.path("bucket").asText());
                for (JsonNode row : day.path("results")) {
                    checkDollars(row);
                    Use use = new Use(date, text(row, "endpoint_id"), text(row, "unit"), row.path("quantity").asDouble(0), number(row, "cost_total"));
                    if (!date.isBefore(from) && !date.isAfter(to)) {
                        uses.add(use);
                    }
                }
            }
            cursor = answer.path("next_cursor").asText("");
            boolean hasMore = answer.path("has_more").asBoolean(!cursor.isEmpty() && answer.path("next_cursor").isTextual());
            if (!hasMore) {
                return true;
            }
            if (cursor.isEmpty() || !answer.path("next_cursor").isTextual() || !seen.add(cursor)) {
                return false;
            }
        }
        return false;
    }

    private JsonNode ask (String path, long end) throws No {
        Duration left = Duration.ofNanos(end - System.nanoTime());
        if (left.toMillis() < 1) {
            throw new No(State.slow, "timeout");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(address + path)).header("Authorization", "Key " + key).GET().build();
            Answer answer = http.call(request, LARGEST_ANSWER, left.compareTo(each) < 0 ? left : each);
            int status = answer.status();
            if (status != 200) {
                throw new No(status == 401 || status == 403 ? State.key : status == 429 ? State.busy : status >= 500 ? State.down : State.odd, "http-" + status);
            }
            JsonNode body = mapper.readTree(answer.body());
            if (body == null || !body.isObject()) {
                throw new No(State.odd, "no-object");
            }
            return body;
        } catch (HttpTimeoutException e) {
            throw new No(State.slow, "timeout");
        } catch (NotConnected e) {
            throw new No(State.down, "no-connection");
        } catch (TooLarge | JsonProcessingException e) {
            throw new No(State.odd, e.getClass().getSimpleName());
        } catch (IOException e) {
            throw new No(State.down, e.getClass().getSimpleName());
        }
    }

    /** Wrong money is worse than none, so one row without a proper sum spoils the answer. */
    private static double number (JsonNode node, String name) throws No {
        JsonNode value = node.path(name);
        if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
            throw new No(State.odd, "no-" + name);
        }
        return value.asDouble();
    }

    private static void checkDollars (JsonNode node) throws No {
        if (!"USD".equalsIgnoreCase(node.path("currency").asText("USD"))) {
            throw new No(State.odd, "currency");
        }
    }

    private static String text (JsonNode node, String name) {
        String text = node.path(name).asText("");
        return text.isBlank() || node.path(name).isNull() ? null : StringUtils.left(text, LONGEST_NAME);
    }

    private static LocalDate day (String bucket) throws No {
        try {
            return bucket.length() == 10 ? LocalDate.parse(bucket) : OffsetDateTime.parse(bucket).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        } catch (DateTimeParseException e) {
            throw new No(State.odd, "bucket");
        }
    }
}
