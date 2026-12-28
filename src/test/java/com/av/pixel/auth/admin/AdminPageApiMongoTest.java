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
import com.av.pixel.controller.v2.AdminSessionController;
import com.av.pixel.controller.v2.ContentAdminController;
import com.av.pixel.controller.v2.ContentToolsController;
import com.av.pixel.controller.v2.NoticeAdminController;
import com.av.pixel.engines.Engines;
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
    /** What a browser would keep */
    private final Map<String, String> cookies = new TreeMap<>();

    @Configuration
    @Import({BodyLimit.class, AdminPageFilter.class, WebConfig.class, AccessRuleInterceptor.class, ExceptionResolver.class, AdminPage.class, AdminLog.class,
            ContentDrafts.class, AdminSessionController.class, ContentAdminController.class, ContentToolsController.class, AdminController.class,
            BroadcastEmailController.class, NoticeAdminController.class, Suggestions.class, Ideas.class, Outbox.class, Devices.class, Codes.class, ApplePush.class,
            Features.class, Notices.class, Messages.class, NoticeDesk.class, Numbers.class})
    static class Parts {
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
                    context.registerBean(AdminGoogle.class, () -> new AdminGoogle(context.getBean(AdminPage.class), GoogleStandIn.keys(), clock));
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
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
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

    private Answer signIn () throws Exception {
        String nonce = page("GET", SESSION, null).data().get("nonce").asText();
        return page("POST", SESSION, "{\"idToken\":\"" + GoogleStandIn.token(nonce, c -> { }) + "\"}");
    }

    private static void assertRefused (int status, String message, Answer answer) throws IOException {
        assertEquals(status, answer.status(), answer.text());
        JsonNode body = answer.body();
        assertEquals(message, body.get("message").asText());
        assertFalse(body.get("success").asBoolean());
        assertFalse(body.get("displayMessage").asText().isBlank());
    }

    @Test
    void signInWithGoogleAndOut () throws Exception {
        start(AdminPageTest.GOOGLE, "content.channel=test");
        Answer first = page("GET", SESSION, null);
        assertEquals(200, first.status());
        assertFalse(first.data().get("signedIn").asBoolean());
        assertFalse(first.data().get("local").asBoolean());
        assertEquals("page-client", first.data().get("clientId").asText());
        String cookie = first.header("Set-Cookie");
        for (String part : new String[]{"admin-start=", "HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v2/admin", "Max-Age=600"}) {
            assertTrue(cookie.contains(part), cookie);
        }
        String nonce = first.data().get("nonce").asText();
        assertFalse(cookie.contains(nonce), "Google and the page see only the hash");
        assertEquals(nonce, page("GET", SESSION, null).data().get("nonce").asText(), "a second tab does not disturb the first");

        Answer in = page("POST", SESSION, "{\"idToken\":\"" + GoogleStandIn.token(nonce, c -> { }) + "\"}");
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
        assertFalse(cookies.containsKey("admin-start"), "a token works once");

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
        assertEquals(List.of("owner@gmail.com sign in", "owner@gmail.com sign out"),
                mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getWho() + " " + line.getAction()).toList());
    }

    @Test
    void aWrongTokenOpensNothing () throws Exception {
        start(AdminPageTest.GOOGLE);
        String nonce = page("GET", SESSION, null).data().get("nonce").asText();
        assertEquals(403, page("POST", SESSION, "{\"idToken\":\"" + GoogleStandIn.token("other", c -> { }) + "\"}").status());
        assertEquals(403, page("POST", SESSION, "{\"idToken\":\"" + GoogleStandIn.token(nonce, c -> c.audience("app-one")) + "\"}").status());
        assertEquals(403, page("POST", SESSION, "{\"local\":true}").status());
        String good = "{\"idToken\":\"" + GoogleStandIn.token(nonce, c -> { }) + "\"}";
        assertRefused(403, "origin", raw("POST", SESSION, good, headers("proxy", "https://evil.example.com")));
        List<String> without = headers("proxy", ORIGIN);
        without.remove("X-Admin: 1");
        assertRefused(403, "origin", raw("POST", SESSION, good, without));
        assertRefused(403, "origin", raw("DELETE", SESSION, null, without));
        assertEquals(0, mongo.findAll(AdminSession.class).size());
        for (int i = 0; i < 7; i++) {
            assertEquals(403, page("POST", SESSION, "{}").status());
        }
        assertEquals(429, page("POST", SESSION, good).status());
    }

    @Test
    void aSessionThatIsOverIsRefused () throws Exception {
        start(AdminPageTest.GOOGLE);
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
        start(AdminPageTest.GOOGLE);
        assertEquals(200, signIn().status());
        start(AdminPageTest.GOOGLE);
        assertEquals(200, page("GET", DRAFTS, null).status(), "a restart signs nobody out");
        start(AdminPageTest.GOOGLE, "admin.emails=second@example.com");
        assertRefused(401, "admin", page("GET", DRAFTS, null));
        assertEquals(0, mongo.findAll(AdminSession.class).size());
    }

    @Test
    void aChangeMustComeFromThePage () throws Exception {
        start(AdminPageTest.GOOGLE);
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
        start(AdminPageTest.GOOGLE);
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
        start(AdminPageTest.GOOGLE);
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
        assertEquals("strict-origin-when-cross-origin", signIn.header("Referrer-Policy"));
        assertEquals("default-src 'none'; script-src 'self' https://accounts.google.com/gsi/client; style-src 'self' 'unsafe-inline' https://accounts.google.com/gsi/style; "
                + "connect-src 'self' https://accounts.google.com/gsi/; frame-src https://accounts.google.com/gsi/; img-src 'self'; base-uri 'none'; form-action 'none'; "
                + "frame-ancestors 'none'", signIn.header("Content-Security-Policy"));
        assertNull(signIn.header("Cross-Origin-Opener-Policy"), "it would break Google's window");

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
        assertEquals(400, raw("POST", SESSION, "{\"idToken\":\"x\"}", headers(host, here)).status());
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

        // The same database with a server that asks Google: the easy session is worth nothing there
        start(AdminPageTest.GOOGLE);
        assertRefused(401, "admin", page("GET", DRAFTS, null));
    }

    @Test
    void whatThePageReadItCanSave () throws Exception {
        start(AdminPageTest.GOOGLE);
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
        start(AdminPageTest.GOOGLE);
        String indexes = mongo.indexOps(AdminSession.class).getIndexInfo().toString();
        assertTrue(indexes.contains("ends_expires") && indexes.contains("PT0S"), indexes);
        assertTrue(mongo.indexOps(AdminLogEntry.class).getIndexInfo().toString().contains("at_-1"));
    }

    /** Ideas, texts, switches and numbers: whoever is signed in may do it, and the record says who it was. */
    @Test
    void thePageWritesMessagesToo () throws Exception {
        start(AdminPageTest.GOOGLE);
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
