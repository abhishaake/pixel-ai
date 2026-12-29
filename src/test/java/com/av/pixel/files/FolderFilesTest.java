package com.av.pixel.files;

import com.av.pixel.controller.v2.FileController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FolderFilesTest {

    private static final String LINK_KEY = "a-test-link-key-with-at-least-32-characters";
    private static final Duration TIME = Duration.ofMinutes(10);
    private static final byte[] BODY = {1, 2, 3, 4, 5};

    @TempDir
    private Path folder;
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private FolderFiles files;
    private MockMvc http;

    @BeforeEach
    void setUp () {
        files = files(LINK_KEY);
        http = MockMvcBuilders.standaloneSetup(new FileController(files)).build();
    }

    private FolderFiles files (String key) {
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone () {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone (java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant () {
                return Instant.ofEpochMilli(now.get());
            }
        };
        return new FolderFiles(folder, "http://localhost:8080/", key, clock);
    }

    private static URI path (String url) {
        assertTrue(url.startsWith("http://localhost:8080/api/v2/files/"), url);
        return URI.create(url.substring("http://localhost:8080".length()));
    }

    @Test
    void keepsAndDeletesFilesOfUsersOnly () throws Exception {
        files.put("user/up/a", BODY, "image/jpeg");
        assertArrayEquals(BODY, files.get("user/up/a"));
        files.delete("user/up/a");
        files.delete("user/up/a");
        assertNull(files.get("user/up/a"));

        Files.createDirectories(folder.resolve("private/ref"));
        Files.write(folder.resolve("private/ref/dance.mp4"), BODY);
        assertArrayEquals(BODY, files.get("private/ref/dance.mp4"));
        for (String key : List.of("private/ref/dance.mp4", "user/../private/ref/dance.mp4", "../x", "/etc/passwd", "user", "userx/a", "", "user/a\nb")) {
            assertThrows(IllegalArgumentException.class, () -> files.delete(key), key);
            assertThrows(IllegalArgumentException.class, () -> files.put(key, BODY, "image/jpeg"), key);
            assertThrows(IllegalArgumentException.class, () -> files.upload(key, "image/jpeg", 5, TIME), key);
        }
        for (String key : List.of("../x", "/etc/passwd", "user/../../x")) {
            assertThrows(IllegalArgumentException.class, () -> files.get(key), key);
        }
        assertTrue(Files.exists(folder.resolve("private/ref/dance.mp4")));
    }

    @Test
    void theAiCompanyGetsTheFileItself () {
        files.put("user/ph/a.jpg", BODY, "image/jpeg");
        assertEquals("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(BODY), files.forEngine("user/ph/a.jpg", "image/jpeg", TIME));
        assertThrows(IllegalStateException.class, () -> files.forEngine("user/ph/b.jpg", "image/jpeg", TIME));
    }

    @Test
    void aPhoneMaySendExactlyTheAnnouncedFile () throws Exception {
        PrivateFiles.Upload upload = files.upload("user/up/a", "image/jpeg", 5, TIME);
        assertEquals(Map.of("Content-Type", "image/jpeg"), upload.headers());
        URI url = path(upload.url());
        http.perform(put(url).contentType("image/jpeg").content(new byte[4])).andExpect(status().isForbidden());
        http.perform(put(url).contentType("image/jpeg").content(new byte[6])).andExpect(status().isForbidden());
        http.perform(put(url).contentType("text/html").content(BODY)).andExpect(status().isForbidden());
        http.perform(put(url).content(BODY)).andExpect(status().isForbidden());
        assertNull(files.get("user/up/a"));
        http.perform(get(url)).andExpect(status().isNotFound());
        http.perform(put(url).contentType("image/jpeg").content(BODY)).andExpect(status().isOk());
        assertArrayEquals(BODY, files.get("user/up/a"));
    }

    @Test
    void linksReadOneFileAndEnd () throws Exception {
        files.put("user/re/a.mp4", BODY, "video/mp4");
        URI url = path(files.link("user/re/a.mp4", TIME));
        http.perform(get(url)).andExpect(status().isOk()).andExpect(content().bytes(BODY)).andExpect(content().contentType("video/mp4"));
        http.perform(get(url).header("Range", "bytes=1-2")).andExpect(status().isPartialContent()).andExpect(content().bytes(new byte[]{2, 3}))
                .andExpect(header().string("Content-Range", "bytes 1-2/5"));
        http.perform(put(url).contentType("video/mp4").content(new byte[0])).andExpect(status().isNotFound());
        now.addAndGet(TIME.toMillis());
        http.perform(get(url)).andExpect(status().isNotFound());
        http.perform(get(path(files.link("user/re/b.mp4", TIME)))).andExpect(status().isNotFound());
    }

    @Test
    void nobodyCanMakeOrChangeALink () {
        String url = files.link("user/re/a.mp4", TIME);
        String token = url.substring(url.lastIndexOf('/') + 1);
        assertEquals("user/re/a.mp4", files.permit(token, FolderFiles.READ).key());
        String says = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]));
        String other = Base64.getUrlEncoder().withoutPadding().encodeToString(says.replace("a.mp4", "b.mp4").getBytes());
        for (String wrong : List.of(other + "." + token.split("\\.")[1], token.split("\\.")[0], token.split("\\.")[0] + ".", token + "x", "..", ".", "", "%%.%%")) {
            assertNull(files.permit(wrong, FolderFiles.READ), wrong);
        }
        assertNull(files("another-link-key-with-at-least-32-characters").permit(token, FolderFiles.READ));
        assertNull(files("").permit(token, FolderFiles.READ), "without a setting every start has its own key");
        assertThrows(IllegalArgumentException.class, () -> files("short"));
    }

    @Test
    void theAddressesDoNotExistWithAnotherStore () throws Exception {
        String url = files.link("user/re/a.mp4", TIME);
        files.put("user/re/a.mp4", BODY, "video/mp4");
        MockMvc other = MockMvcBuilders.standaloneSetup(new FileController(new NoFiles())).build();
        other.perform(get(path(url))).andExpect(status().isNotFound());
        other.perform(put(path(files.upload("user/up/a", "image/jpeg", 5, TIME).url())).contentType("image/jpeg").content(BODY)).andExpect(status().isNotFound());
        assertFalse(Files.exists(folder.resolve("user/up/a")));
    }
}
