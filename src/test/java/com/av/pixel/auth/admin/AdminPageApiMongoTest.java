package com.av.pixel.auth.admin;

import com.av.pixel.accounts.Codes;
import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.config.AdminPageFilter;
import com.av.pixel.config.BodyLimit;
import com.av.pixel.config.WebConfig;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentOverview;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.LiveContent;
import com.av.pixel.content.MediaService;
import com.av.pixel.content.SampleMaker;
import com.av.pixel.controller.BroadcastEmailController;
import com.av.pixel.controller.v2.AdminController;
import com.av.pixel.controller.v2.AdminLoginController;
import com.av.pixel.controller.v2.AdminSessionController;
import com.av.pixel.controller.v2.ContentAdminController;
import com.av.pixel.controller.v2.ContentToolsController;
import com.av.pixel.controller.v2.NoticeAdminController;
import com.av.pixel.engines.Engines;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.notices.ApplePush;
import com.av.pixel.notices.Devices;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.Ideas;
import com.av.pixel.notices.Messages;
import com.av.pixel.notices.NoticeDesk;
import com.av.pixel.notices.Notices;
import com.av.pixel.notices.Outbox;
import com.av.pixel.notices.Suggestions;
import com.av.pixel.numbers.Funnel;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.service.BroadcastEmailService;
import com.av.pixel.service.UserTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** The admin page on a real Tomcat. Requests are written by hand, because a browser and Java would correct them. Needs a real MongoDB. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class AdminPageApiMongoTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ADMIN_KEY = "k".repeat(32);
    private static final String ORIGIN = "https://api.example.com";
    private static final String DRAFTS = "/api/v2/admin/content/drafts";
    private static final String SESSION = "/api/v2/admin/session";

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private MovingClock clock;
    private ServletWebServerApplicationContext server;
    private final Mailbox mail = new Mailbox();
    /** What a browser would keep */
    private final Map<String, String> cookies = new TreeMap<>();

    @Configuration
    @Import({BodyLimit.class, AdminPageFilter.class, WebConfig.class, AccessRuleInterceptor.class, ExceptionResolver.class, AdminPage.class, AdminLog.class,
            ContentDrafts.class, AdminSessionController.class, AdminLoginController.class, ContentAdminController.class, ContentToolsController.class, AdminController.class,
            BroadcastEmailController.class, NoticeAdminController.class, Suggestions.class, Ideas.class, Outbox.class, Devices.class, Codes.class, ApplePush.class,
            Features.class, Notices.class, Messages.class, NoticeDesk.class, Numbers.class, Funnel.class})
    static class Parts {
    }

    /** Keeps what would be sent */
    private static class Mailbox extends AdminMail {

        final List<String> all = new CopyOnWriteArrayList<>();
        volatile boolean isBroken;

        Mailbox () {
            super(null);
        }

        @Override
        public void send (String to, String subject, String html) {
            if (isBroken) {
                throw new Error(HttpStatus.BAD_GATEWAY, "Email could not be sent. Please try again later.");
            }
            all.add(to + "|" + subject + "|" + html);
        }

        String code () {
            Matcher found = Pattern.compile("<b>(\\d{6})</b>").matcher(all.getLast());
            assertTrue(found.find(), all.getLast());
            return found.group(1);
        }
    }

    private record Answer (int status, Map<String, List<String>> headers, String text) {

        String header (String name) {
            List<String> all = headers.get(name.toLowerCase());
            assertTrue(all == null || all.size() == 1, name + " is there twice");
            return all == null ? null : all.getFirst();
        }

        JsonNode body () throws IOException {
            return JSON.readTree(text);
        }

        JsonNode data () throws IOException {
            return body().path("data");
        }
    }

    @BeforeEach
    void setUp () throws IOException {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        clock = new MovingClock();
        Files.createDirectories(folder.resolve("static/admin/js"));
        Files.writeString(folder.resolve("static/admin/index.html"), "<p>index</p>");
        Files.writeString(folder.resolve("static/admin/sign-in.html"), "<p>sign in</p>");
        Files.writeString(folder.resolve("static/admin/js/main.js"), "// main");
    }

    @AfterEach
    void tearDown () {
        if (server != null) {
            server.close();
        }
        mongo.getDb().drop();
        client.close();
    }

    private void start (String[] good, String... changed) {
        if (server != null) {
            server.close();
        }
        Map<String, String> settings = new TreeMap<>();
        Stream.of(good, changed, new String[]{"server.port=0", "server.address=127.0.0.1", "admin.api-key=" + ADMIN_KEY,
                "spring.web.resources.static-locations=file:" + folder.resolve("static") + "/",
                "apple.app-store.bundle-id=our.app", "spring.config.location=optional:classpath:/none/", "spring.main.banner-mode=off"}).flatMap(Stream::of)
                .forEach(line -> settings.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1)));
        server = (ServletWebServerApplicationContext) new SpringApplicationBuilder(Parts.class, ServletWebServerFactoryAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class, JacksonAutoConfiguration.class,
                HttpMessageConvertersAutoConfiguration.class, ErrorMvcAutoConfiguration.class)
                .initializers(start -> {
                    GenericApplicationContext context = (GenericApplicationContext) start;
                    context.registerBean(MongoTemplate.class, () -> mongo);
                    context.registerBean(AdminSessions.class, () -> new AdminSessions(mongo, context.getBean(AdminPage.class), clock));
                    context.registerBean(AdminMail.class, () -> mail);
                    context.registerBean(AdminLogin.class, () -> new AdminLogin(mongo, context.getBean(AdminPage.class), mail, context.getBean(AdminLog.class), clock));
                    context.registerBean(ContentConfig.class, () -> new ContentConfig(null, "folder", "test", folder.toString(), "", ""));
                    context.registerBean(Engines.class, () -> new Engines(List.of()));
                    add(context, Ffmpeg.class);
                    add(context, ContentPublisher.class);
                    add(context, LiveContent.class);
                    add(context, MediaService.class);
                    add(context, ContentOverview.class);
                    add(context, SampleMaker.class);
                    add(context, UserTokenService.class);
                    add(context, BroadcastEmailService.class);
                })
                // The settings of a command line win over everything else
                .run(settings.entrySet().stream().map(one -> "--" + one.getKey() + "=" + one.getValue()).toArray(String[]::new));
    }

    private static <T> void add (GenericApplicationContext context, Class<T> type) {
        context.registerBean(type, () -> mock(type));
    }

    /** @param headers written as "Name: value" */
    private Answer raw (String method, String address, String body, List<String> headers) throws IOException {
        return raw(method, address, body, headers, body == null ? "" : body);
    }

    /** @param sent goes out as it is, when the headers already say what it is */
    private Answer raw (String method, String address, String body, List<String> headers, String sent) throws IOException {
        byte[] bytes = sent.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder(method + " " + address + " HTTP/1.0\r\n");
        headers.forEach(line -> head.append(line).append("\r\n"));
        if (body != null) {
            head.append("Content-Type: application/json\r\nContent-Length: ").append(bytes.length).append("\r\n");
        }
        try (Socket socket = new Socket("127.0.0.1", server.getWebServer().getPort())) {
            socket.getOutputStream().write(head.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().write(bytes);
            String all = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int cut = all.indexOf("\r\n\r\n");
            String[] lines = all.substring(0, cut).split("\r\n");
            Map<String, List<String>> found = new TreeMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                found.computeIfAbsent(lines[i].substring(0, colon).toLowerCase(), name -> new ArrayList<>()).add(lines[i].substring(colon + 1).trim());
            }
            return new Answer(Integer.parseInt(lines[0].split(" ")[1]), found, all.substring(cut + 4));
        }
    }

    private List<String> headers (String host, String origin) {
        List<String> headers = new ArrayList<>(List.of("Host: " + host, "X-Admin: 1"));
        if (origin != null) {
            headers.add("Origin: " + origin);
        }
        if (!cookies.isEmpty()) {
            headers.add("Cookie: " + String.join("; ", cookies.entrySet().stream().map(one -> one.getKey() + "=" + one.getValue()).toList()));
        }
        return headers;
    }

    /** As the page asks, and keeps the cookies. */
    private Answer page (String method, String address, String body) throws IOException {
        Answer answer = raw(method, address, body, headers("proxy:8080", ORIGIN));
        for (String line : answer.headers().getOrDefault("set-cookie", List.of())) {
            String[] parts = line.split(";")[0].split("=", 2);
            if (line.contains("Max-Age=0")) {
                cookies.remove(parts[0]);
            } else {
                cookies.put(parts[0], parts[1]);
            }
        }
        return answer;
    }

    private static final String PASSWORD = "correct horse battery";
    private static final String LOGIN = "/api/v2/admin/login/";

    /** As tools/admin-login.sh asks */
    private Answer box (String what, String text, String... more) throws IOException {
        List<String> headers = new ArrayList<>(List.of("Host: localhost:8080", "X-Admin-Key: " + ADMIN_KEY, "Content-Type: text/plain; charset=utf-8",
                "Content-Length: " + text.getBytes(StandardCharsets.UTF_8).length));
        headers.addAll(List.of(more));
        return raw("POST", LOGIN + what, null, headers, text);
    }

    private Answer type (String email, String password) throws IOException {
        return page("POST", SESSION, JSON.writeValueAsString(Map.of("email", email, "password", password)));
    }

    private Answer typeCode (String code) throws IOException {
        return page("POST", SESSION, JSON.writeValueAsString(Map.of("code", code)));
    }

    private static String other (String code) {
        return code.startsWith("1") ? "2" + code.substring(1) : "1" + code.substring(1);
    }

    private Answer signIn () throws Exception {
        if (!page("GET", SESSION, null).data().get("ready").asBoolean()) {
            assertEquals(200, box("password", PASSWORD).status());
            mongo.remove(new Query(), AdminLogEntry.class);
        }
        Answer sent = type("owner@gmail.com", PASSWORD);
        assertEquals(200, sent.status(), sent.text());
        return typeCode(mail.code());
    }

    private static void assertRefused (int status, String message, Answer answer) throws IOException {
        assertEquals(status, answer.status(), answer.text());
        JsonNode body = answer.body();
        assertEquals(message, body.get("message").asText());
        assertFalse(body.get("success").asBoolean());
        assertFalse(body.get("displayMessage").asText().isBlank());
    }

    @Test
    void signInAndOut () throws Exception {
        start(AdminPageTest.WEB, "content.channel=test");
        assertEquals(JSON.readTree("{\"signedIn\":false,\"local\":false,\"ready\":false,\"codeSent\":false}"), page("GET", SESSION, null).data());
        assertEquals(409, type("owner@gmail.com", PASSWORD).status(), "no password yet");
        assertEquals(200, box("password", PASSWORD).status());
        assertTrue(page("GET", SESSION, null).data().get("ready").asBoolean());

        Answer sent = type(" Owner@Gmail.com ", PASSWORD);
        assertEquals(JSON.readTree("{\"signedIn\":false,\"codeSent\":true}"), sent.data());
        String cookie = sent.header("Set-Cookie");
        for (String part : new String[]{"admin-start=", "HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v2/admin", "Max-Age=600"}) {
            assertTrue(cookie.contains(part), cookie);
        }
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertTrue(mail.all.getLast().startsWith("owner@gmail.com|"));
        String code = mail.code();
        assertFalse(sent.text().contains(code));
        assertFalse(mongo.getCollection("admin_codes").find().first().toJson().contains(code));
        assertFalse(mongo.getCollection("admin_password").find().first().toJson().contains(PASSWORD));

        Answer in = typeCode(" " + code.substring(0, 3) + " " + code.substring(3) + " ");
        assertEquals(200, in.status(), in.text());
        JsonNode data = in.data();
        assertTrue(data.get("signedIn").asBoolean());
        assertEquals("owner@gmail.com", data.get("email").asText());
        assertEquals("test", data.get("channel").asText());
        assertTrue(data.get("ends").asText().endsWith("+00:00"));
        assertTrue(data.get("storage").asBoolean());
        assertFalse(data.get("ai").asBoolean());
        assertEquals(0, data.at("/tests/limitUsd").asDouble());
        assertEquals(0, data.at("/tests/spentUsd").asDouble());
        cookie = String.join("\n", in.headers().get("set-cookie"));
        for (String part : new String[]{"admin=", "HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v2/admin", "Max-Age=43200"}) {
            assertTrue(cookie.contains(part), cookie);
        }
        assertFalse(cookies.containsKey("admin-start"), "a code works once");
        assertEquals(0, mongo.getCollection("admin_codes").countDocuments());

        List<AdminSession> sessions = mongo.findAll(AdminSession.class);
        assertEquals(1, sessions.size());
        assertNotEquals(cookies.get("admin"), sessions.getFirst().getId());
        assertFalse(sessions.getFirst().toString().contains("gmail"));
        assertEquals(200, page("GET", DRAFTS, null).status());
        assertEquals(data, page("GET", SESSION, null).data());

        assertTrue(page("DELETE", SESSION, null).data().asBoolean());
        assertTrue(cookies.isEmpty());
        assertEquals(0, mongo.findAll(AdminSession.class).size());
        assertTrue(page("DELETE", SESSION, null).data().asBoolean(), "works without a session too");
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertEquals(List.of("key unlock admin page", "key set admin password", "owner@gmail.com sign in", "owner@gmail.com sign out"),
                mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getWho() + " " + line.getAction()).toList());
    }

    @Test
    void threeWrongTriesLockItUntilSomebodyOnTheServerOpensIt () throws Exception {
        start(AdminPageTest.WEB);
        assertEquals(200, box("password", PASSWORD).status());
        Answer first = type("owner@gmail.com", "wrong");
        assertEquals(403, first.status());
        assertTrue(first.text().contains("2 tries are left"), first.text());
        assertEquals(200, type("owner@gmail.com", PASSWORD).status(), "right, but it does not make the wrong one good again");
        String code = mail.code();
        Answer second = typeCode(other(code));
        assertTrue(second.status() == 403 && second.text().contains("1 try is left"), second.text());
        assertEquals(423, typeCode(other(code)).status(), "codes and passwords are counted together");
        assertEquals(423, typeCode(code).status(), "now the right one does not help either");
        assertEquals(423, type("owner@gmail.com", PASSWORD).status());
        clock.add(Duration.ofDays(90));
        assertEquals(423, type("owner@gmail.com", PASSWORD).status(), "time does not open it");
        for (int i = 0; i < 100 && mail.all.size() < 2; i++) {
            Thread.sleep(20);
        }
        assertEquals(2, mail.all.size(), "one mail about the lock");
        assertTrue(mail.all.getLast().startsWith("owner@gmail.com|The Pixel AI admin page is locked"));
        start(AdminPageTest.WEB);
        assertEquals(423, type("owner@gmail.com", PASSWORD).status(), "nor a restart");

        assertEquals(200, box("unlock", "").status());
        assertEquals(200, signIn().status(), "the password is still the same");
        assertEquals(0, mongo.getCollection("admin_tries").countDocuments(), "a full sign-in begins at zero");
        assertEquals(1, mongo.findAll(AdminLogEntry.class).stream().filter(line -> line.getAction().equals("admin page locked")).count());
    }

    @Test
    void aStrangerLearnsNothing () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        for (String email : new String[]{"owner@gmail.com", "nobody@gmail.com"}) {
            assertEquals(List.of(403, 403, 423, 423), Stream.of(1, 2, 3, 4).map(i -> {
                try {
                    return type(email, i == 4 ? PASSWORD : "wrong").status();
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).toList(), email);
        }
        assertEquals(1, mongo.getCollection("admin_tries").countDocuments(new org.bson.Document("ends", new org.bson.Document("$exists", true))), "only strangers are forgotten");
        assertFalse(mongo.getCollection("admin_tries").find().first().toJson().contains("gmail"));
        assertEquals(403, type("", "wrong").status());
        assertEquals(403, type("x", "y".repeat(5000)).status());
        assertEquals(429, type("owner2@gmail.com", "wrong").status(), "10 wrong ones from one place");
    }

    @Test
    void manyAtOnceGetNoMoreThanThreeTries () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        type("owner@gmail.com", PASSWORD);
        String wrong = other(mail.code());
        List<Integer> answers = new ArrayList<>();
        try (ExecutorService many = Executors.newFixedThreadPool(9)) {
            List<Future<Answer>> all = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                all.add(many.submit(() -> raw("POST", SESSION, "{\"code\":\"" + wrong + "\"}", headers("proxy:8080", ORIGIN))));
            }
            for (Future<Answer> one : all) {
                answers.add(one.get().status());
            }
        }
        assertEquals(2, answers.stream().filter(status -> status == 403).count(), answers.toString());
        assertEquals(7, answers.stream().filter(status -> status == 423).count(), answers.toString());
    }

    @Test
    void aCodeWorksOnceForTenMinutesAndOnlyInItsBrowser () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        type("owner@gmail.com", PASSWORD);
        String code = mail.code();
        String mine = cookies.remove("admin-start");
        assertEquals(410, typeCode(code).status(), "without what the browser keeps");
        cookies.put("admin-start", "x".repeat(43));
        assertEquals(410, typeCode(code).status());
        cookies.put("admin-start", mine);
        assertEquals(200, typeCode(code).status());
        cookies.put("admin-start", mine);
        assertEquals(410, typeCode(code).status(), "a second time");

        type("owner@gmail.com", PASSWORD);
        clock.add(Duration.ofMinutes(10));
        assertEquals(410, typeCode(mail.code()).status());
        type("owner@gmail.com", PASSWORD);
        start(AdminPageTest.WEB, "admin.emails=second@example.com");
        assertEquals(410, typeCode(mail.code()).status(), "taken off the list meanwhile");
        assertEquals(1, mongo.findAll(AdminSession.class).size());
    }

    @Test
    void aCodeFromAnEarlierMailIsNoWrongTry () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        type("owner@gmail.com", PASSWORD);
        String first = mail.code();
        assertTrue(page("GET", SESSION, null).data().get("codeSent").asBoolean(), "the page may be opened again meanwhile");
        do {
            type("owner@gmail.com", PASSWORD);
        } while (mail.code().equals(first));
        for (int i = 0; i < 5; i++) {
            Answer early = typeCode(first);
            assertTrue(early.status() == 409 && early.text().contains("earlier mail"), early.text());
        }
        assertEquals(200, typeCode(mail.code()).status());
        assertEquals(410, typeCode(first).status());
    }

    @Test
    void aSignInDoesNotShowWhoseAddressItWas () throws Exception {
        start(AdminPageTest.WEB, "admin.emails=owner@gmail.com,second@example.com");
        box("password", PASSWORD);
        for (String email : new String[]{"owner@gmail.com", "nobody@gmail.com", "second@example.com"}) {
            assertTrue(type(email, "wrong").text().contains("2 tries"));
        }
        assertEquals(200, signIn().status());
        assertTrue(type("owner@gmail.com", "wrong").text().contains("2 tries"));
        assertTrue(type("nobody@gmail.com", "wrong").text().contains("2 tries"));
        assertTrue(type("second@example.com", "wrong").text().contains("1 try is"), "other people of the page keep their count");
    }

    @Test
    void oneHomeCannotUseItsManyIpv6Addresses () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        List<Integer> answers = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            List<String> headers = headers("proxy:8080", ORIGIN);
            headers.add("X-Forwarded-For: 2001:db8:1:" + Integer.toHexString(i) + "::5");
            answers.add(raw("POST", SESSION, "{\"email\":\"n" + i + "@x.com\",\"password\":\"" + "y".repeat(80) + "\"}", headers).status());
        }
        assertEquals(20, answers.stream().filter(status -> status == 403).count(), answers.toString());
        assertEquals(429, answers.getLast());
    }

    @Test
    void aMailThatDoesNotGoOutCostsNoTry () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        mail.isBroken = true;
        for (int i = 0; i < 12; i++) {
            assertEquals(502, type("owner@gmail.com", PASSWORD).status());
        }
        assertEquals(0, mongo.getCollection("admin_codes").countDocuments());
        mail.isBroken = false;
        assertEquals(200, signIn().status());
    }

    @Test
    void onlyTheServerItselfSetsThePassword () throws Exception {
        start(AdminPageTest.WEB);
        for (String trace : new String[]{"X-Forwarded-For: 1.2.3.4", "Forwarded: for=1.2.3.4", "X-Real-IP: 1.2.3.4", "Via: 1.1 proxy"}) {
            assertEquals(404, box("password", PASSWORD, trace).status(), trace);
            assertEquals(404, box("unlock", "", trace).status(), trace);
        }
        List<String> outside = List.of("Host: api.example.com", "X-Admin-Key: " + ADMIN_KEY, "Content-Type: text/plain", "Content-Length: 0");
        assertEquals(404, raw("POST", LOGIN + "unlock", null, outside).status());
        for (String key : new String[]{"X-Admin-Key: wrong", "X-Admin: 1"}) {
            assertNotEquals(200, raw("POST", LOGIN + "unlock", null, List.of("Host: localhost", key, "Content-Length: 0")).status());
        }
        assertEquals(400, box("password", "too short").status());
        assertEquals(400, box("password", "ü".repeat(40)).status());
        assertFalse(page("GET", SESSION, null).data().get("ready").asBoolean());

        assertEquals(200, signIn().status());
        assertEquals(404, page("POST", LOGIN + "unlock", null).status(), "a session is not enough");
        assertEquals(200, box("password", "Ein neues Passwört").status());
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertEquals(403, type("owner@gmail.com", PASSWORD).status());
        assertEquals(200, type("owner@gmail.com", "Ein neues Passwört").status());
    }

    @Test
    void signingInMustComeFromThePage () throws Exception {
        start(AdminPageTest.WEB);
        box("password", PASSWORD);
        String good = JSON.writeValueAsString(Map.of("email", "owner@gmail.com", "password", PASSWORD));
        assertRefused(403, "origin", raw("POST", SESSION, good, headers("proxy", "https://evil.example.com")));
        List<String> without = headers("proxy", ORIGIN);
        without.remove("X-Admin: 1");
        assertRefused(403, "origin", raw("POST", SESSION, good, without));
        assertRefused(403, "origin", raw("DELETE", SESSION, null, without));
        assertEquals(400, page("POST", SESSION, "{\"local\":true}").status());
        assertEquals(400, page("POST", SESSION, "{}").status());
        assertEquals(List.of(), mail.all);
        assertEquals(0, mongo.findAll(AdminSession.class).size());
    }

    @Test
    void aSessionThatIsOverIsRefused () throws Exception {
        start(AdminPageTest.WEB);
        assertEquals(200, signIn().status());
        clock.add(Duration.ofMinutes(119));
        assertEquals(200, page("GET", DRAFTS, null).status());
        clock.add(Duration.ofMinutes(119));
        assertEquals(200, page("GET", DRAFTS, null).status(), "counted from the last request");
        clock.add(Duration.ofHours(2));
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertFalse(page("GET", SESSION, null).data().get("signedIn").asBoolean());

        assertEquals(200, signIn().status());
        for (int i = 0; i < 11; i++) {
            clock.add(Duration.ofHours(1));
            assertEquals(200, page("GET", DRAFTS, null).status());
        }
        clock.add(Duration.ofHours(1));
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertEquals(0, mongo.findAll(AdminSession.class).size());
    }

    @Test
    void whoIsTakenOffTheListIsOutAtOnce () throws Exception {
        start(AdminPageTest.WEB);
        assertEquals(200, signIn().status());
        start(AdminPageTest.WEB);
        assertEquals(200, page("GET", DRAFTS, null).status(), "a restart signs nobody out");
        start(AdminPageTest.WEB, "admin.emails=second@example.com");
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertEquals(0, mongo.findAll(AdminSession.class).size());
    }

    @Test
    void aChangeMustComeFromThePage () throws Exception {
        start(AdminPageTest.WEB);
        signIn();
        String body = "{\"effects\":[{\"id\":\"one\"}]}";
        assertRefused(403, "origin", raw("PUT", DRAFTS, body, headers("proxy", null)));
        assertRefused(403, "origin", raw("PUT", DRAFTS, body, headers("proxy", "https://evil.example.com")));
        List<String> without = headers("proxy", ORIGIN);
        without.remove("X-Admin: 1");
        assertRefused(403, "origin", raw("PUT", DRAFTS, body, without));
        assertEquals(200, raw("GET", DRAFTS, null, without).status(), "a picture in the page cannot send a header");
        assertEquals(200, page("PUT", DRAFTS, body).status());

        cookies.clear();
        assertEquals(404, raw("GET", DRAFTS, null, List.of("Host: proxy")).status(), "a stranger sees nothing");
        cookies.put("admin", "x".repeat(43));
        assertRefused(401, "admin", page("PUT", DRAFTS, body));
        cookies.put("admin", "$ne");
        assertRefused(401, "admin", page("PUT", DRAFTS, body));
    }

    @Test
    void someAddressesNeedTheKey () throws Exception {
        start(AdminPageTest.WEB);
        signIn();
        assertEquals(200, page("PUT", DRAFTS, "{\"effects\":[{\"id\":\"one\"}]}").status());
        for (String address : new String[]{"/api/v2/admin/sign-out-everyone", "/api/v1/email/broadcast", "/api/v2/admin/content/effects/one/approve?recipe=x"}) {
            Answer answer = page("POST", address, "{}");
            assertEquals(404, answer.status(), address);
            assertFalse(answer.text().contains("recipe"), "it is refused before anybody looks at it");
        }
        List<String> key = List.of("Host: proxy", "X-Admin-Key: " + ADMIN_KEY);
        assertEquals(200, raw("POST", "/api/v2/admin/sign-out-everyone", "{}", key).status());
        assertEquals(200, raw("GET", DRAFTS, null, key).status(), "needs no origin and no X-Admin");
        assertEquals(404, raw("GET", DRAFTS, null, List.of("Host: proxy", "X-Admin-Key: " + ADMIN_KEY + "x")).status());
    }

    @Test
    void whileThePageIsOffNobodySeesIt () throws Exception {
        start(new String[]{"content.channel=test"});
        cookies.put("admin", "x".repeat(43));
        for (String address : new String[]{"/admin", "/admin/", "/admin/index.html", "/admin/sign-in.html", "/admin/js/main.js", "//admin/index.html", "/%61dmin/index.html",
                "/ADMIN/index.html", "/x/../admin/index.html", "/admin;x=1/index.html", SESSION, SESSION + ";x=1", DRAFTS}) {
            assertEquals(404, page("GET", address, null).status(), address);
        }
        assertEquals(404, page("POST", SESSION, "{\"local\":true}").status());
        assertEquals(200, raw("GET", DRAFTS, null, List.of("Host: proxy", "X-Admin-Key: " + ADMIN_KEY)).status());
        assertEquals(List.of(), mongo.findAll(AdminSession.class));
    }

    @Test
    void theFilesOfThePage () throws Exception {
        start(AdminPageTest.WEB);
        Answer moved = page("GET", "/admin", null);
        assertEquals(302, moved.status());
        assertEquals("/admin/", moved.header("Location"));
        for (String address : new String[]{"/admin/", "/admin/index.html", "//admin/index.html", "/%61dmin/index.html"}) {
            Answer index = page("GET", address, null);
            assertEquals("200 <p>index</p>", index.status() + " " + index.text(), address);
            assertHeaders(index);
            assertEquals("same-origin", index.header("Referrer-Policy"));
            assertEquals("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob:; media-src 'self' blob:; connect-src 'self'; base-uri 'none'; "
                    + "form-action 'none'; frame-ancestors 'none'; require-trusted-types-for 'script'; trusted-types 'none'", index.header("Content-Security-Policy"));
        }
        assertEquals("// main", page("GET", "/admin/js/main.js", null).text());
        assertEquals(404, page("GET", "/admin/js/other.js", null).status());

        Answer signIn = page("GET", "/admin/sign-in.html", null);
        assertEquals("<p>sign in</p>", signIn.text());
        assertHeaders(signIn);
        assertEquals("same-origin", signIn.header("Referrer-Policy"));
        assertEquals(page("GET", "/admin/", null).header("Content-Security-Policy"), signIn.header("Content-Security-Policy"));

        assertHeaders(page("GET", SESSION, null));
        assertHeaders(page("GET", DRAFTS, null));
        assertNull(raw("GET", "/api/v2/other", null, List.of("Host: proxy")).header("X-Robots-Tag"));
        assertNull(raw("GET", "/administrator", null, List.of("Host: proxy")).header("X-Robots-Tag"));
    }

    private static void assertHeaders (Answer answer) {
        assertEquals("no-store", answer.header("Cache-Control"));
        assertEquals("nosniff", answer.header("X-Content-Type-Options"));
        assertEquals("DENY", answer.header("X-Frame-Options"));
        assertEquals("same-origin", answer.header("Cross-Origin-Resource-Policy"));
        assertEquals("noindex", answer.header("X-Robots-Tag"));
    }

    @Test
    void localSignIn () throws Exception {
        start(AdminPageTest.LOCAL);
        String host = "localhost:" + server.getWebServer().getPort();
        String here = "http://" + host;
        Answer first = raw("GET", SESSION, null, headers(host, null));
        assertEquals(JSON.readTree("{\"signedIn\":false,\"local\":true}"), first.data());
        assertNull(first.header("Set-Cookie"));

        String code = server.getBean(AdminPage.class).localCode();
        String body = "{\"local\":true,\"code\":\"" + code + "\"}";
        assertRefused(403, "origin", raw("POST", SESSION, body, headers(host, "http://localhost:1")));
        // A proxy on this computer that leaves no trace makes a stranger look like us, but the stranger cannot read our log
        for (String wrong : new String[]{"{\"local\":true}", "{\"local\":true,\"code\":\"\"}", "{\"local\":true,\"code\":\"" + code + "x\"}"}) {
            assertRefused(403, "code", raw("POST", SESSION, wrong, headers(host, here)));
        }
        assertEquals(400, raw("POST", SESSION, "{\"password\":\"x\"}", headers(host, here)).status());
        for (String trace : new String[]{"X-Forwarded-For: 127.0.0.1", "Forwarded: for=127.0.0.1"}) {
            List<String> headers = headers(host, here);
            headers.add(trace);
            assertEquals(404, raw("POST", SESSION, body, headers).status(), trace);
            assertEquals(404, raw("GET", "/admin/index.html", null, headers).status(), trace);
        }
        assertEquals(404, raw("POST", SESSION, body, headers("api.example.com", "http://api.example.com")).status());

        Answer in = raw("POST", SESSION, body, headers(host, here));
        assertEquals(200, in.status(), in.text());
        assertEquals("local", in.data().get("email").asText());
        String cookie = in.headers().get("set-cookie").stream().filter(line -> line.startsWith("admin=")).findFirst().orElseThrow();
        assertFalse(cookie.contains("Secure"), "Safari refuses that on http");
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"));
        cookies.put("admin", cookie.substring(6, cookie.indexOf(';')));
        assertEquals(200, raw("GET", DRAFTS, null, headers(host, null)).status());
        assertEquals(200, raw("PUT", DRAFTS, "{\"effects\":[{\"id\":\"one\"}]}", headers(host, here)).status());
        List<String> forwarded = headers(host, here);
        forwarded.add("X-Forwarded-For: 127.0.0.1");
        assertEquals(404, raw("GET", DRAFTS, null, forwarded).status());
        assertEquals(404, raw("GET", DRAFTS, null, headers("api.example.com", null)).status());

        // The same database with a server that asks for a password: the easy session is worth nothing there
        start(AdminPageTest.WEB);
        assertRefused(401, "admin", page("GET", DRAFTS, null));
    }

    @Test
    void whatThePageReadItCanSave () throws Exception {
        start(AdminPageTest.WEB);
        signIn();
        JsonNode saved = page("PUT", DRAFTS, "{\"effects\":[{\"id\":\"one\",\"title\":\"One\"}],\"home\":{\"groups\":[]}}").data();
        assertEquals("[{\"part\":\"effects\",\"id\":\"one\"},{\"part\":\"home\",\"id\":\"home\"}]", saved.get("saved").toString());
        JsonNode effect = page("GET", DRAFTS, null).data().at("/effects/one");
        assertEquals(saved.get("updated"), effect.get("updated"));
        assertEquals(200, page("PUT", DRAFTS, "{\"effects\":[" + effect + "]}").status());

        Answer late = page("PUT", DRAFTS, "{\"effects\":[" + effect + "]}");
        assertRefused(409, "changed", late);
        JsonNode now = page("GET", DRAFTS, null).data().at("/effects/one");
        assertEquals(JSON.createObjectNode().put("code", "changed").put("part", "effects").put("id", "one").put("updated", now.get("updated").asText()), late.data());
        assertRefused(409, "there", page("PUT", DRAFTS, "{\"effects\":[{\"id\":\"one\"}]}"));
        List<String> key = List.of("Host: proxy", "X-Admin-Key: " + ADMIN_KEY);
        assertEquals(200, raw("PUT", DRAFTS, "{\"effects\":[{\"id\":\"one\",\"title\":\"By a script\"}]}", key).status());

        JsonNode copy = page("POST", "/api/v2/admin/content/effects/one/copy", "{\"id\":\"two\",\"title\":\"Two\"}").data();
        assertEquals("two Two", copy.get("id").asText() + " " + copy.get("title").asText());
        assertRefused(409, "there", page("POST", "/api/v2/admin/content/effects/one/copy", "{\"id\":\"two\",\"title\":\"Two\"}"));
        assertTrue(page("DELETE", DRAFTS + "/effects/two", null).data().asBoolean());
        Answer gone = page("PUT", DRAFTS, "{\"effects\":[" + copy + "]}");
        assertRefused(409, "changed", gone);
        assertTrue(gone.data().get("updated").isNull());
        assertEquals(List.of("owner@gmail.com sign in", "owner@gmail.com save drafts", "owner@gmail.com save drafts", "key save drafts", "owner@gmail.com copy effect",
                "owner@gmail.com remove draft"), mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getWho() + " " + line.getAction()).toList());
    }

    @Test
    void oldSessionsRemoveThemselves () throws Exception {
        start(AdminPageTest.WEB);
        String indexes = mongo.indexOps(AdminSession.class).getIndexInfo().toString();
        assertTrue(indexes.contains("ends_expires") && indexes.contains("PT0S"), indexes);
        assertTrue(mongo.indexOps(AdminLogEntry.class).getIndexInfo().toString().contains("at_-1"));
    }

    /** Ideas, texts, switches and numbers: whoever is signed in may do it, and the record says who it was. */
    @Test
    void thePageWritesMessagesToo () throws Exception {
        start(AdminPageTest.WEB);
        String idea = "/api/v2/admin/suggestions/diwali-2027";
        assertRefused(401, "admin", page("GET", "/api/v2/admin/suggestions", null));
        assertRefused(401, "admin", page("PUT", "/api/v2/admin/features", "{\"weekly\":true}"));
        signIn();
        for (String address : new String[]{"suggestions", "messages", "features", "numbers?days=7"}) {
            assertEquals(200, page("GET", "/api/v2/admin/" + address, null).status(), address);
        }
        assertEquals(403, raw("PUT", "/api/v2/admin/features", "{\"weekly\":true}", headers("proxy:8080", "https://somebody.example")).status());

        long now = System.currentTimeMillis();
        String seen = "null";
        for (String title : new String[]{"New", "New: Lan", "New: Lantern Walk"}) {
            Answer saved = page("PUT", idea, "{\"title\":\"" + title + "\",\"body\":\"Walk\",\"link\":\"effect:lantern-walk\",\"from\":" + now + ",\"to\":" + (now + 86_400_000)
                    + ",\"updated\":" + seen + "}");
            assertEquals(200, saved.status(), saved.text());
            seen = saved.data().get("updated").asText();
        }
        assertRefused(409, "test", page("POST", idea + "/start", "{}"));
        assertRefused(409, "nokey", page("POST", idea + "/test", "{\"user\":\"OWNER\"}"));
        assertEquals(200, page("PUT", "/api/v2/admin/features", "{\"weekly\":true}").status());
        assertEquals(200, page("PUT", "/api/v2/admin/messages", "{\"texts\":{\"readyVideo\":\"Watch it now.\"}}").status());
        List<String> key = List.of("Host: proxy", "X-Admin-Key: " + ADMIN_KEY);
        assertEquals(200, raw("DELETE", idea, null, key).status());
        assertEquals(List.of("owner@gmail.com sign in", "owner@gmail.com save suggestion", "owner@gmail.com switch features", "owner@gmail.com change messages",
                "key delete suggestion"), mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getWho() + " " + line.getAction()).toList());
    }
}
