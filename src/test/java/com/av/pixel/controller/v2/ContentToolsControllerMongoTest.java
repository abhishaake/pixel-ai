package com.av.pixel.controller.v2;

import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.config.AdminPageFilter;
import com.av.pixel.config.BodyLimit;
import com.av.pixel.config.WebConfig;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentOverview;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.MediaService;
import com.av.pixel.content.SampleMaker;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.files.FilesConfig;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

/** Effects and their files as the admin page works with them, on a real Tomcat with a folder as storage. Needs a real MongoDB. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ContentToolsControllerMongoTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient BROWSER = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final String KEY = "k".repeat(32);
    private static final int MB = 1024 * 1024;
    private static final String FOREVER = "private, max-age=31536000, immutable";

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private ServletWebServerApplicationContext server;

    @Configuration
    @Import({BodyLimit.class, AdminPageFilter.class, WebConfig.class, ExceptionResolver.class, AdminPage.class, AdminLog.class, ContentConfig.class,
            FilesConfig.class, ContentDrafts.class, ContentPublisher.class, ContentOverview.class, MediaService.class, SampleMaker.class, ImageReader.class, Ffmpeg.class,
            ContentAdminController.class, ContentToolsController.class})
    static class Parts {
    }

    @BeforeEach
    void setUp () throws Exception {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        server = (ServletWebServerApplicationContext) new SpringApplicationBuilder(Parts.class, ServletWebServerFactoryAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class, JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class)
                .initializers(start -> {
                    GenericApplicationContext context = (GenericApplicationContext) start;
                    context.registerBean(MongoTemplate.class, () -> mongo);
                    context.registerBean(AccessRuleInterceptor.class, () -> new AccessRuleInterceptor(KEY));
                    context.registerBean(S3Client.class, () -> mock(S3Client.class));
                    context.registerBean(DeviceCheck.class, () -> mock(DeviceCheck.class));
                })
                // As in application.properties: the private clips lie where the files of users are
                .properties("server.port=0", "server.address=127.0.0.1", "spring.config.location=optional:classpath:/none/", "spring.main.banner-mode=off",
                        "content.store=folder", "content.folder=" + folder, "files.store=folder", "files.folder=" + folder.resolve("private"))
                .run();
        assertEquals(200, send("PUT", "/drafts", BodyPublishers.ofByteArray(resource("small.json"))).statusCode());
    }

    @AfterEach
    void tearDown () {
        server.close();
        mongo.getDb().drop();
        client.close();
    }

    private static byte[] resource (String name) throws IOException {
        try (InputStream in = ContentToolsControllerMongoTest.class.getResourceAsStream("/content/" + name)) {
            return in.readAllBytes();
        }
    }

    private HttpResponse<byte[]> send (String method, String address, BodyPublisher body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + "/api/v2/admin/content" + address))
                .method(method, body).header(AccessRuleInterceptor.ADMIN_HEADER, KEY);
        if (Arrays.stream(headers).noneMatch("Content-Type"::equals)) {
            request.header("Content-Type", "application/json");
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        return BROWSER.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get (String address, String... headers) throws Exception {
        return send("GET", address, BodyPublishers.noBody(), headers);
    }

    private static JsonNode data (HttpResponse<byte[]> answer) throws IOException {
        assertEquals(200, answer.statusCode(), new String(answer.body(), StandardCharsets.UTF_8));
        return JSON.readTree(answer.body()).path("data");
    }

    private HttpResponse<byte[]> post (String address, String json) throws Exception {
        return send("POST", address, BodyPublishers.ofString(json));
    }

    private static String file (String key) {
        return "/media/file?key=" + URLEncoder.encode(key, StandardCharsets.UTF_8);
    }

    private void assumeFfmpeg () {
        assumeTrue(server.getBean(Ffmpeg.class).isThere(), "ffmpeg is not on this computer");
    }

    @Test
    void fromAFileToAPictureInThePage () throws Exception {
        assumeFfmpeg();
        JsonNode sample = data(send("POST", "/effects/four/sample?what=result&moment=start", BodyPublishers.ofByteArray(resource("five-seconds.mp4")), "Content-Type", "video/mp4"));
        assertEquals("video 5", sample.get("kind").asText() + " " + sample.get("seconds").asInt());
        assertEquals(4, sample.get("media").size());
        String full = sample.at("/media/fx~1four~1full/key").asText(), poster = sample.at("/media/fx~1four~1poster/key").asText();

        HttpResponse<byte[]> picture = get(file(poster));
        assertEquals(200, picture.statusCode());
        assertEquals("image/webp", picture.headers().firstValue("Content-Type").orElseThrow());
        assertEquals(List.of(FOREVER), picture.headers().allValues("Cache-Control"));
        assertEquals("nosniff", picture.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals("RIFF", new String(picture.body(), 0, 4, StandardCharsets.US_ASCII));

        byte[] whole = get(file(full)).body();
        HttpResponse<byte[]> part = get(file(full), "Range", "bytes=10-29");
        assertEquals(206, part.statusCode());
        assertEquals("bytes 10-29/" + whole.length, part.headers().firstValue("Content-Range").orElseThrow());
        assertEquals("video/mp4", part.headers().firstValue("Content-Type").orElseThrow());
        assertArrayEquals(Arrays.copyOfRange(whole, 10, 30), part.body());

        JsonNode moved = data(post("/media/focus", "{\"name\":\"fx/four/poster\",\"focus\":30}"));
        assertEquals("30 " + poster, moved.get("focus").asInt() + " " + moved.get("key").asText());

        JsonNode still = data(send("POST", "/effects/four/sample", BodyPublishers.ofByteArray(resource("small.webp")), "Content-Type", "image/webp"));
        assertEquals("image", still.get("kind").asText());
        assertTrue(still.at("/media/fx~1four~1loop").isNull() && still.get("seconds").isNull(), "the page forgets what is null");
        assertEquals(200, get(file(full)).statusCode(), "older versions still use the file");
        assertEquals("pic/new/header", data(send("POST", "/pictures?name=pic/new/header", BodyPublishers.ofByteArray(resource("small.webp")), "Content-Type", "image/webp")).get("id").asText());
    }

    @Test
    void whatIsRefused () throws Exception {
        assumeFfmpeg();
        HttpResponse<byte[]> broken = send("POST", "/effects/four/sample", BodyPublishers.ofString("this is not a picture at all"), "Content-Type", "image/png");
        assertEquals(422, broken.statusCode());
        JsonNode body = JSON.readTree(broken.body());
        assertEquals("We can't read this file. Save the picture as JPEG or PNG, or the video as MP4.", body.get("displayMessage").asText());
        assertFalse(body.has("data"));
        assertEquals(List.of("no-store"), broken.headers().allValues("Cache-Control"));
        assertEquals(400, post("/effects/four/sample?what=other", "x").statusCode());
        assertEquals(400, post("/effects/four/sample?moment=middle", "x").statusCode());
        assertEquals(404, post("/effects/gone/sample", "x").statusCode());
        assertEquals(400, post("/pictures?name=fx/four/poster", "x").statusCode());
        assertEquals(400, post("/media/focus", "{\"name\":\"fx/four/poster\",\"focus\":300}").statusCode());
        assertEquals(404, post("/media/focus", "{\"name\":\"fx/gone/poster\",\"focus\":30}").statusCode());
    }

    @Test
    void aFilmMayBeLargeButNotEndless () throws Exception {
        assumeFfmpeg();
        // More than the 11 MB of the other addresses. It arrives and only then nobody can read it
        byte[] large = new byte[30 * MB];
        assertEquals(422, send("POST", "/effects/four/sample", BodyPublishers.ofByteArray(large), "Content-Type", "video/quicktime").statusCode());
        assertEquals(422, send("POST", "/effects/four/sample", BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(large)), "Content-Type", "video/quicktime").statusCode());
        try {
            assertEquals(413, send("POST", "/effects/four/sample", BodyPublishers.ofByteArray(new byte[60 * MB + 1]), "Content-Type", "video/quicktime").statusCode());
        } catch (IOException e) {
            // Tomcat closes the connection while we are still sending
        }
        try (Stream<Path> left = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertTrue(left.noneMatch(path -> path.getFileName().toString().startsWith("pixel-look-") && path.resolve("in").toFile().length() >= 30 * MB));
        }
    }

    @Test
    void onlyFilesOfEffectsAreGivenOut () throws Exception {
        MediaAsset clip = JSON.convertValue(data(send("PUT", "/media?name=ref/dance/new", BodyPublishers.ofByteArray(resource("fast.mp4")), "Content-Type", "video/mp4")), MediaAsset.class);
        assertTrue(clip.isHidden() && clip.getKey().startsWith("private/ref/"), clip.toString());
        assertArrayEquals(resource("fast.mp4"), get(file(clip.getKey())).body(), "a private clip has a record");

        // All of these are really there
        for (String key : List.of("private/ref/dance/old-1f2e3d4c5b6a7980.mp4", "user/p1/photo.jpg", "user/p1/video.mp4", "private/user/p1.mp4")) {
            Path there = folder.resolve("private").resolve(key);
            Files.createDirectories(there.getParent());
            Files.writeString(there, "secret");
        }
        for (String key : List.of("content/ios/1/manifest.json", "media/plan.json", "secret.webp")) {
            Path there = folder.resolve("public").resolve(key);
            Files.createDirectories(there.getParent());
            Files.writeString(there, "secret");
        }
        // Even when a record names it
        mongo.save(new MediaAsset().setId("ref/trick").setKey("user/p1/video.mp4").setHidden(true).setType("video/mp4"));
        mongo.save(new MediaAsset().setId("ref/open").setKey("private/user/p1.mp4").setHidden(false).setType("video/mp4"));
        for (String key : List.of("user/p1/photo.jpg", "user/p1/video.mp4", "private/user/p1.mp4", "private/ref/dance/old-1f2e3d4c5b6a7980.mp4", "media/../secret.webp",
                "media/../../private/user/p1/video.mp4", "media/a/../../secret.webp", "/media/x/y.webp", "content/ios/1/manifest.json", "media/plan.json", "media//x.webp",
                "media/%2e%2e/secret.webp", "media/fx/gone/poster-1f2e3d4c5b6a7980.webp", "media/a/b.webp\n", "", " ")) {
            HttpResponse<byte[]> answer = get(file(key));
            assertEquals(404, answer.statusCode(), key);
            assertFalse(new String(answer.body(), StandardCharsets.UTF_8).contains("secret"), key);
            assertEquals(List.of("no-store"), answer.headers().allValues("Cache-Control"), "a file that comes later must be found");
        }
        assertEquals(400, get("/media/file").statusCode());
    }

    @Test
    void checksListsAndRules () throws Exception {
        JsonNode check = data(get("/check?part=effects&id=one"));
        assertEquals("{\"error\":true,\"where\":\"Effect one\",\"what\":\"the poster file is not uploaded\"}", check.at("/problems/0").toString());
        assertEquals("[{\"option\":null,\"credits\":45,\"costMicros\":50000,\"percent\":62}]", check.get("prices").toString());
        assertEquals(16, check.get("recipe").asText().length());
        assertFalse(check.get("tested").asBoolean());
        JsonNode store = data(get("/check?part=store"));
        assertEquals("[] []", store.get("problems") + " " + store.get("prices"));
        assertTrue(store.get("recipe").isNull());
        assertEquals(404, get("/check?part=effects&id=gone").statusCode());
        assertEquals(400, get("/check?part=effects").statusCode());

        JsonNode overview = data(get("/overview"));
        assertEquals(0, overview.get("live").asInt());
        assertEquals("{\"ready\":true,\"live\":false,\"changed\":false,\"off\":false,\"tested\":false,"
                + "\"prices\":[{\"option\":null,\"credits\":45,\"costMicros\":50000,\"percent\":62}]}", overview.at("/effects/one").toString());
        assertEquals("{\"live\":false,\"changed\":false,\"off\":false}", overview.at("/models/mover").toString());
        assertEquals("{}", data(get("/rules")).at("/sections/chips").toString());

        JsonNode preview = data(get("/preview"));
        assertEquals("[] {}", preview.get("changes") + " " + preview.get("files"));
        assertEquals(preview.get("errors").size() + preview.get("warnings").size(), preview.get("problems").size());
        assertEquals(422, post("/publish?drafts=" + preview.get("drafts").asText(), "").statusCode());
        assertEquals(409, post("/publish?drafts=old", "").statusCode());
    }

    @Test
    void publishGoBackAndPutTheDraftsBack () throws Exception {
        for (String effect : List.of("one", "two", "three", "four")) {
            for (String name : List.of("poster", "large")) {
                data(send("PUT", "/media?name=fx/" + effect + "/" + name + "&blur=L6PZfSi_.AyE_3t7t7R**0o%23DgR4", BodyPublishers.ofByteArray(resource("small.webp"))));
            }
        }
        for (String name : List.of("loop", "full")) {
            data(send("PUT", "/media?name=fx/four/" + name, BodyPublishers.ofByteArray(resource("fast.mp4"))));
        }
        assertEquals(1, data(post("/publish?drafts=" + data(get("/preview")).get("drafts").asText(), "")).get("version").asInt());
        JsonNode one = data(get("/drafts")).at("/effects/one").deepCopy();
        data(send("PUT", "/drafts", BodyPublishers.ofString("{\"effects\":[" + ((ObjectNode) one).put("title", "Uno") + "]}")));
        assertEquals(2, data(post("/publish?drafts=" + data(get("/preview")).get("drafts").asText(), "")).get("version").asInt());
        data(post("/go-back?from=2", ""));

        assertEquals(409, post("/drafts/restore?version=1&drafts=old", "").statusCode());
        assertEquals(404, post("/drafts/restore?version=9&drafts=old", "").statusCode());
        JsonNode restored = data(post("/drafts/restore?version=1&drafts=" + data(get("/preview")).get("drafts").asText(), ""));
        assertEquals("[\"Effect one\"]", restored.get("changed").toString());
        JsonNode now = data(get("/drafts")).at("/effects/one");
        assertEquals("One " + restored.get("updated").asText(), now.get("title").asText() + " " + now.get("updated").asText());
        assertEquals("[]", data(get("/preview")).get("changes").toString());
        // The history for the page stays small
        JsonNode version = data(get("/status")).at("/versions/0");
        for (String left : List.of("files", "effects", "home", "campaigns", "store", "media")) {
            assertTrue(version.get(left).isNull(), left);
        }
    }
}
