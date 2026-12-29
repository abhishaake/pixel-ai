package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.apple.AppleKey;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.LiveContent;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.Packs;
import com.av.pixel.request.v2.DeviceRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

/** Servers that send messages, on a real MongoDB, and somebody who answers in the place of Apple. */
public class NoticeBench implements AutoCloseable {

    static final KeyPair KEYS = keys();
    public static final String TOPIC = "our.app";

    private static KeyPair keys () {
        try {
            KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
            keys.initialize(256);
            return keys.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static AppleKey key () {
        return new AppleKey("TEAM", "KEYID", Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }

    /** What arrived. @param phone the last part of the address */
    public record Request (String phone, Map<String, String> headers, String text) {
        public JsonNode body () {
            try {
                return new ObjectMapper().readTree(text);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public String header (String name) {
            return headers.get(name);
        }

        boolean isAlert () {
            return "alert".equals(header("apns-push-type"));
        }
    }

    public record Reply (int status, String body) {
        static final Reply OK = new Reply(200, "");

        static Reply no (int status, String reason) {
            return new Reply(status, "{\"reason\":\"" + reason + "\"}");
        }
    }

    /** Takes everything, unless told otherwise. */
    public static class Apple implements AutoCloseable {
        public final List<Request> got = new CopyOnWriteArrayList<>();
        /** Asked for each request. Null closes the connection without an answer */
        volatile Function<Request, Reply> answers = request -> Reply.OK;
        private final HttpServer server;
        private final ExecutorService threads = Executors.newCachedThreadPool();

        public Apple () {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            server.setExecutor(threads);
            server.createContext("/3/device/", exchange -> {
                Map<String, String> headers = new TreeMap<>();
                exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), values.getFirst()));
                String path = exchange.getRequestURI().getPath();
                Request request = new Request(path.substring(path.lastIndexOf('/') + 1), headers,
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                got.add(request);
                Reply reply = answers.apply(request);
                if (reply != null) {
                    byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            server.start();
        }

        String address () {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        List<Request> alerts () {
            return got.stream().filter(Request::isAlert).toList();
        }

        List<Request> progress () {
            return got.stream().filter(request -> !request.isAlert()).toList();
        }

        @Override
        public void close () {
            server.stop(0);
            threads.shutdownNow();
        }
    }

    public static ApplePush push (Apple apple, Clock clock) {
        return new ApplePush(key(), TOPIC, apple.address(), clock);
    }

    public static ApplePush withoutKey () {
        return new ApplePush(new AppleKey("", "", ""), TOPIC, "", Clock.systemUTC());
    }

    /** The parts of one server. */
    public static class Parts {
        final ApplePush push;
        public final Notices notices;
        public final Features features;
        public final Outbox outbox;
        public final Devices devices;
        public final Activities activities;
        public final Ideas ideas;
        /** Its credits page decides which offers there are */
        final ContentPublisher publisher = mock(ContentPublisher.class);
        public final Offers offers;
        public final OfferNotices offerNotices;
        final OfferMail mail;
        final Messages messages;
        final NoticeWorker worker;

        /** Every link leads somewhere. */
        public Parts (MongoTemplate mongo, JobStore jobs, ApplePush push, Clock clock) {
            this(mongo, jobs, push, clock, mock(LiveContent.class, withSettings().stubOnly()));
        }

        public Parts (MongoTemplate mongo, JobStore jobs, ApplePush push, Clock clock, LiveContent content) {
            Codes codes = new Codes(mongo);
            this.push = push;
            features = new Features(mongo);
            notices = new Notices(push, features);
            outbox = new Outbox(mongo, clock);
            devices = new Devices(mongo, codes, outbox, notices, clock);
            activities = new Activities(mongo, jobs, notices, push, clock);
            ideas = new Ideas(mongo, features, content, devices, codes, outbox, clock);
            offers = new Offers(mongo, codes, new OfferDesk(mongo, publisher, new Packs(mongo), new AdminLog(mongo), clock), new Steps(mongo, 600, clock), clock);
            offerNotices = new OfferNotices(mongo, notices, features, content, offers, ideas, devices, codes, outbox, clock);
            mail = new OfferMail(mongo, notices, features, content, offers, offerNotices, ideas, devices, codes, outbox, new AdminLog(mongo), clock);
            messages = new Messages(mongo);
            worker = new NoticeWorker(notices, features, outbox, devices, activities, ideas, offerNotices, messages, push, jobs, codes, clock);
        }

        public boolean turn () {
            return worker.turn();
        }

        /** All that the worker does about ideas in one minute. */
        void lookForIdeas () {
            ideas.begin();
            while (ideas.goOn()) {
                // Until the minute is over
            }
        }
    }

    final MoneyBench money = new MoneyBench();
    final MongoTemplate mongo = money.mongo;
    final MoneyBench.TestClock clock = money.clock;
    final Apple apple = new Apple();
    /** What is live. Every link leads somewhere, unless told otherwise */
    final LiveContent content = mock(LiveContent.class);
    final Map<String, String> sessions = new ConcurrentHashMap<>();
    final Parts server = server();

    NoticeBench () {
        new NoticeIndexes(mongo).create();
    }

    Parts server () {
        return new Parts(mongo, new JobStore(mongo), push(apple, clock), clock, content);
    }

    /** An address of 64 letters that is different for each name */
    public static String phone (String name) {
        return UserTokenHelper.hash(name);
    }

    String user (String code) {
        mongo.insert(new User().setCode(code));
        return code;
    }

    /** @return what the app sends to say who it is */
    String session (String userCode) {
        String token = UserTokenHelper.generateToken();
        mongo.insert(new UserToken().setTokenHash(UserTokenHelper.hash(token)).setUserCode(userCode)
                .setValidity(clock.instant().plus(Duration.ofDays(365)).toEpochMilli()));
        return token;
    }

    public static DeviceRequest wants (String phone) {
        return new DeviceRequest().setToken(phone(phone)).setZone("Asia/Kolkata").setLang("en").setVersion("8.0.0").setWork(true).setIdeas(false);
    }

    /** A phone of this user, signed in and with messages on. @return its session */
    String signedIn (String userCode, String phone) {
        String session = session(userCode);
        server.devices.save(userCode, session, wants(phone));
        return session;
    }

    /** An item that has just ended, as the last write of its work leaves it. */
    Job item (String userCode, String name, Outcome outcome) {
        return mongo.insert(new Job().setId(userCode + ":" + name).setUserCode(userCode).setPhoneId(name).setTitle("Birthday Wish").setKind("video").setCredits(260)
                .setStage(Job.Stage.ENDED).setOutcome(outcome).setCreated(new Date(clock.millis() - 120_000)).setEnded(Date.from(clock.instant())).setTell(true));
    }

    OutboxRow row (Job job) {
        return mongo.findById(OutboxRow.ready(job.getId()), OutboxRow.class);
    }

    String state (Job job) {
        OutboxRow row = row(job);
        return row == null ? null : row.getState();
    }

    /** Until nothing waits any more, but not longer than this. */
    void run (Parts server, Duration atMost) {
        for (long left = atMost.toSeconds(); left >= 0; left--) {
            while (server.turn()) {
                // It goes on at once
            }
            boolean waits = mongo.findAll(OutboxRow.class).stream().anyMatch(row -> row.getState().equals(OutboxRow.WAITING));
            if (!waits) {
                return;
            }
            clock.move(Duration.ofSeconds(1));
        }
    }

    void run () {
        run(server, Duration.ofMinutes(2));
    }

    @Override
    public void close () {
        apple.close();
        money.close();
    }
}
