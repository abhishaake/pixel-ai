package com.av.pixel.config;

import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.AccessRuleInterceptor;
import com.av.pixel.auth.Interceptor;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.MediaService;
import com.av.pixel.controller.ImagesController;
import com.av.pixel.controller.v2.ContentAdminController;
import com.av.pixel.controller.v2.FileController;
import com.av.pixel.controller.v2.JobController;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.files.FolderFiles;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.JobService;
import com.av.pixel.jobs.JobService.Started;
import com.av.pixel.notices.Activities;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.GenerationsService;
import com.av.pixel.service.ImagePrivacyService;
import com.av.pixel.service.UserTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.MultipartAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A real Tomcat with the real addresses, because only there bodies arrive in pieces. */
class BodyLimitTest {

    private static final int KB = 1024, MB = 1024 * KB;
    private static final HttpClient PHONE = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ServletWebServerApplicationContext server;

    @Configuration
    @Import({SlowBodies.class, BodyLimit.class, BodyLimit.Refusals.class, WebConfig.class, Interceptor.class, ExceptionResolver.class,
            JobController.class, FileController.class, ImagesController.class, ContentAdminController.class})
    static class Parts {

        @Bean
        AccessRuleInterceptor accessRules () {
            return new AccessRuleInterceptor("a".repeat(32));
        }

        @Bean
        UserTokenService tokens () {
            UserTokenService tokens = mock(UserTokenService.class);
            when(tokens.getUserFromToken("t")).thenReturn(new UserDTO().setCode("P1"));
            return tokens;
        }

        @Bean
        JobService jobs () {
            JobService jobs = mock(JobService.class);
            when(jobs.start(any(), any())).thenReturn(new Started(Map.of("id", "a"), true));
            return jobs;
        }

        @Bean
        PrivateFiles files () {
            FolderFiles files = mock(FolderFiles.class);
            when(files.permit("good", FolderFiles.WRITE)).thenReturn(new FolderFiles.Permit("k", "image/jpeg", 15 * MB));
            return files;
        }
    }

    @BeforeAll
    static void start () {
        server = (ServletWebServerApplicationContext) new SpringApplicationBuilder(Parts.class, AopAutoConfiguration.class,
                ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class, MultipartAutoConfiguration.class)
                .initializers(context -> {
                    for (Class<?> other : new Class<?>[]{UserRepository.class, MeView.class, GenerationsService.class, ImagePrivacyService.class,
                            ContentDrafts.class, ContentPublisher.class, MediaService.class, Activities.class}) {
                        register((GenericApplicationContext) context, other);
                    }
                })
                .properties("server.port=0", "server.address=127.0.0.1", "spring.config.location=optional:classpath:/none/", "spring.main.banner-mode=off").run();
    }

    private static <T> void register (GenericApplicationContext context, Class<T> type) {
        context.registerBean(type, () -> mock(type));
    }

    @AfterAll
    static void stop () {
        server.close();
    }

    @Test
    void anEndlessBodyOfAStrangerIsStopped () throws Exception {
        Endless words = new Endless("{\"words\":{", "\"%d\":\"x\",");
        assertStopsEarly(words, 413, "POST", "/api/v2/jobs");
        for (String json : new String[]{"/api/v1/images/filter", "/api/v1/images/report", "/api/v1/images"}) {
            assertTooLarge(send("POST", json, "application/json", chunked(64 * KB + 1)));
        }
    }

    @Test
    void aLengthThatIsTooLargeIsRefusedBeforeAnythingIsRead () throws Exception {
        assertTooLarge(send("POST", "/api/v2/jobs", "application/json", BodyPublishers.ofByteArray(json(64 * KB + 1))));
        assertTooLarge(send("POST", "/api/v1/images/report", "application/json", BodyPublishers.ofByteArray(json(64 * KB + 1))));
    }

    @Test
    void usualRequestsGoOn () throws Exception {
        assertEquals(401, send("POST", "/api/v2/jobs", "application/json", chunked(64 * KB)).statusCode());
        for (BodyPublisher body : new BodyPublisher[]{chunked(64 * KB), BodyPublishers.ofByteArray(json(64 * KB)), BodyPublishers.ofString("{}")}) {
            assertEquals(201, send("POST", "/api/v2/jobs", "application/json", body, "token", "t").statusCode());
        }
        assertEquals(400, send("POST", "/api/v2/jobs", "application/json", BodyPublishers.ofString("{"), "token", "t").statusCode());
        assertEquals(404, send("GET", "/api/v2/files/other", null, BodyPublishers.noBody()).statusCode());
    }

    @Test
    void aPhotoFitsAndNothingMore () throws Exception {
        assertEquals(200, send("PUT", "/api/v2/files/good", "image/jpeg", BodyPublishers.ofByteArray(new byte[15 * MB])).statusCode());
        assertEquals(200, send("PUT", "/api/v2/files/good", "image/jpeg", BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[15 * MB]))).statusCode());
        assertEquals(15 * MB + 64 * KB, BodyLimit.limit("/api/v2/files/good"));
    }

    @Test
    void theOldAppsCanStillUpload () throws Exception {
        String body = "--b\r\nContent-Disposition: form-data; name=\"body\"\r\n\r\n{}\r\n--b\r\n"
                + "Content-Disposition: form-data; name=\"character_reference_images\"; filename=\"a.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"
                + "x".repeat(900 * KB) + "\r\n--b--\r\n";
        String type = "multipart/form-data; boundary=b";
        for (BodyPublisher publisher : new BodyPublisher[]{BodyPublishers.ofString(body),
                BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))}) {
            assertEquals(201, send("POST", "/api/v1/images/generate/v2", type, publisher, "token", "t").statusCode());
        }
        // Tomcat reads these past our counter
        assertTooLarge(send("POST", "/api/v2/jobs", type, BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)))));
        assertTooLarge(send("POST", "/api/v1/images/generate/v2", type, BodyPublishers.ofByteArray(new byte[11 * MB + 1])));
    }

    @Test
    void theAdminKeyIsAskedBeforeALargeBodyIsRead () throws Exception {
        Endless words = new Endless("{\"effects\":{", "\"%d\":\"x\",");
        assertStopsEarly(words, 404, "PUT", "/api/v2/admin/content/drafts");
        assertEquals(200, send("PUT", "/api/v2/admin/content/drafts", "application/json", chunked(MB), AccessRuleInterceptor.ADMIN_HEADER, "a".repeat(32)).statusCode());
    }

    @Test
    void theServerFindsBothParts () {
        var found = new ClassPathScanningCandidateComponentProvider(true).findCandidateComponents("com.av.pixel.config").stream()
                .map(BeanDefinition::getBeanClassName).toList();
        assertTrue(found.containsAll(List.of(BodyLimit.class.getName(), BodyLimit.Refusals.class.getName())), found.toString());
    }

    @Test
    void onlyTheExactAddressMayHaveMore () {
        for (String address : new String[]{"/api/v2/jobs", "/api/v2/photos", "/api/v2/files", "/api/v2/jobs;/api/v2/files/a", "//api/v2/files/a",
                "/api/v1/images/generate/v2/x", "/api/v1/images/generate", "/api/v1/user/signIn", "/api/v2/callbacks/fal"}) {
            assertEquals(64 * KB, BodyLimit.limit(address), address);
        }
        assertEquals(64 * KB, BodyLimit.limit("/api/v2/admin/session"), "everybody may call it");
        for (String address : new String[]{"/api/v2/admin/%73ession", "/api/v2/admin/session;x=1", "/api/v2/admin/session/", "/api/v2/admin//session", "/api/v2/admin/./session",
                "/api/v2/admin/content/../session", "/api/v2/admin;x=1/session", "/api/v2/%61dmin/session", "/api/v2/admin/content/drafts;x=1"}) {
            assertEquals(64 * KB, BodyLimit.limit(address), address);
        }
        assertEquals(11 * MB, BodyLimit.limit("/api/v2/admin/content/drafts"));
        assertEquals(11 * MB, BodyLimit.limit("/api/v1/email/broadcast"));
        assertEquals(60 * MB, BodyLimit.limit("/api/v2/admin/content/effects/family-hug/sample"));
        assertEquals(60 * MB, BodyLimit.limit("/api/v2/admin/tests/photos"), "a clip as an iPhone makes it");
        for (String address : new String[]{"/api/v2/admin/content/effects/family-hug/copy", "/api/v2/admin/content/effects/a/b/sample", "/api/v2/admin/content/pictures",
                "/api/v2/admin/content/effects/family-hug/sample/x"}) {
            assertEquals(11 * MB, BodyLimit.limit(address), address);
        }
        assertEquals(MB, BodyLimit.limit("/api/v2/callbacks/fal/job/secret"));
        assertEquals(MB, BodyLimit.limit("/api/v1/payment/verify"), "receipts of the old iPhone app");
        assertEquals(11 * MB, BodyLimit.limit("/api/v1/images/generate/goenhance"));
    }

    private static void assertStopsEarly (Endless words, int status, String method, String address) throws Exception {
        try {
            assertEquals(status, send(method, address, "application/json", BodyPublishers.ofInputStream(() -> words)).statusCode());
        } catch (IOException e) {
            // Tomcat reads 2 MB more so that the answer arrives, and then closes the connection while we are still sending.
        }
        assertTrue(words.sent < 6 * MB, "read " + words.sent);
    }

    private static void assertTooLarge (HttpResponse<String> answer) throws IOException {
        assertEquals(413, answer.statusCode(), answer.body());
        JsonNode body = JSON.readTree(answer.body());
        assertEquals(413, body.get("statusCode").asInt());
        assertFalse(body.get("success").asBoolean());
        assertFalse(body.get("displayMessage").asText().isBlank());
    }

    private static HttpResponse<String> send (String method, String address, String type, BodyPublisher body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getWebServer().getPort() + address)).method(method, body);
        if (type != null) {
            request.header("Content-Type", type);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        return PHONE.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static byte[] json (int bytes) {
        return ("{" + " ".repeat(bytes - 2) + "}").getBytes(StandardCharsets.UTF_8);
    }

    private static BodyPublisher chunked (int bytes) {
        return BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(json(bytes)));
    }

    /** Ends after 100 MB, so that a missing limit fails the test and not the computer. */
    private static class Endless extends InputStream {

        private final String more;
        private byte[] part;
        private int at;
        private int number;
        private volatile long sent;

        Endless (String start, String more) {
            this.part = start.getBytes(StandardCharsets.UTF_8);
            this.more = more;
        }

        @Override
        public int read () {
            if (sent > 100 * MB) {
                return -1;
            }
            if (at == part.length) {
                part = String.format(more, number++).getBytes(StandardCharsets.UTF_8);
                at = 0;
            }
            sent++;
            return part[at++];
        }
    }
}
