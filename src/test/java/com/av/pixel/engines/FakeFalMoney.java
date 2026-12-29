package com.av.pixel.engines;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Tells credit and usage like fal, on this computer. Use {@link #url()} as engine.fal.api. */
public class FakeFalMoney implements AutoCloseable {

    public static final String KEY = "billing-key-of-a-test";

    private record Reply (int status, String body, int waitMillis) {
    }

    /** Everything that was asked, such as /account/billing?expand=credits */
    public final List<String> asked = new CopyOnWriteArrayList<>();
    /** The most calls at the same time */
    public final AtomicInteger most = new AtomicInteger();
    private final AtomicInteger now = new AtomicInteger();
    private final Deque<Reply> credits = new ArrayDeque<>();
    private final Deque<Reply> usages = new ArrayDeque<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;

    public FakeFalMoney () throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setExecutor(threads);
        server.createContext("/v1/", exchange -> {
            most.accumulateAndGet(now.incrementAndGet(), Math::max);
            String path = exchange.getRequestURI().toString().substring("/v1".length());
            asked.add(path);
            Reply reply = ("Key " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization")) && exchange.getRequestMethod().equals("GET")
                    ? next(path.startsWith("/account/billing?") ? credits : usages) : new Reply(401, "{\"error\":{\"type\":\"authorization_error\",\"message\":\"no\"}}", 0);
            try {
                Thread.sleep(reply.waitMillis());
            } catch (InterruptedException e) {
                return;
            } finally {
                now.decrementAndGet();
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        credit(50);
        usage(page(null));
    }

    /** The last one stays. */
    private static synchronized Reply next (Deque<Reply> replies) {
        return replies.size() > 1 ? replies.poll() : replies.peek();
    }

    public String url () {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
    }

    public void credit (double usd) {
        credit(200, "{\"username\":\"a-secret-name\",\"credits\":{\"current_balance\":" + usd + ",\"currency\":\"USD\"}}", 0);
    }

    public void credit (int status, String body, int waitMillis) {
        credits.clear();
        credits.add(new Reply(status, body, waitMillis));
    }

    /** One after the other */
    public void usage (String... pages) {
        usages.clear();
        for (String page : pages) {
            usages.add(new Reply(200, page, 0));
        }
    }

    public void usage (int status, String body, int waitMillis) {
        usages.clear();
        usages.add(new Reply(status, body, waitMillis));
    }

    /** @param next the cursor, or null for the last page */
    public static String page (String next, String... days) {
        return "{\"next_cursor\":" + (next == null ? null : "\"" + next + "\"") + ",\"has_more\":" + (next != null) + ",\"time_series\":[" + String.join(",", days) + "]}";
    }

    public static String day (String day, String... rows) {
        return "{\"bucket\":\"" + day + "T00:00:00+00:00\",\"results\":[" + String.join(",", rows) + "]}";
    }

    public static String row (String endpoint, String unit, double quantity, double usd) {
        // cost is the old name, and must not be used
        return "{\"endpoint_id\":\"" + endpoint + "\",\"unit\":\"" + unit + "\",\"quantity\":" + quantity + ",\"unit_price\":9,\"cost_subtotal\":99,\"cost_total\":" + usd
                + ",\"cost\":77,\"currency\":\"USD\"}";
    }

    @Override
    public void close () {
        server.stop(0);
        threads.shutdownNow();
    }
}
