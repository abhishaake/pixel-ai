package com.av.pixel.content;

import com.av.pixel.auth.admin.AdminCaller;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class AdminLogMongoTest {

    private MongoClient client;
    private MongoTemplate mongo;
    private AdminLog log;

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        log = new AdminLog(mongo);
    }

    @AfterEach
    void tearDown () {
        RequestContextHolder.resetRequestAttributes();
        mongo.getDb().drop();
        client.close();
    }

    private static void asks (String who) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (who != null) {
            AdminCaller.set(request, who);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private List<String> lines () {
        return mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getWho() + ": " + line.getAction() + " " + line.getDetail()).toList();
    }

    @Test
    void saysWho () {
        log.write("publish", "1");
        asks(null);
        log.write("publish", "2");
        assertFalse(AdminCaller.isKey());
        asks(AdminCaller.KEY);
        log.write("publish", "3");
        assertTrue(AdminCaller.isKey());
        asks("owner@gmail.com");
        log.write("publish", "4");
        assertEquals(List.of("server: publish 1", "server: publish 2", "key: publish 3", "owner@gmail.com: publish 4"), lines());
    }

    @Test
    void tenMinutesOfTypingAreOneLine () {
        asks("owner@gmail.com");
        for (int i = 0; i < 5; i++) {
            log.write(AdminLog.SAVE, "effect one");
        }
        log.write(AdminLog.SAVE, "home");
        asks("second@example.com");
        log.write(AdminLog.SAVE, "effect one");
        List<String> all = List.of("owner@gmail.com: save drafts effect one", "owner@gmail.com: save drafts home", "second@example.com: save drafts effect one");
        assertEquals(all, lines());

        mongo.updateMulti(new Query(), Update.update("at", new Date(System.currentTimeMillis() - 601_000)), AdminLogEntry.class);
        log.write(AdminLog.SAVE, "effect one");
        assertEquals(4, lines().size());
        // Everything else counts each time
        log.write("switch off", "test effects one");
        log.write("switch off", "test effects one");
        assertEquals(6, lines().size());
    }

    /** The page saves ideas and the texts of messages while somebody types too. A switch or a test is a click. */
    @Test
    void ideasAndTextsAreTypedToo () {
        asks("owner@gmail.com");
        for (int i = 0; i < 3; i++) {
            log.write("save suggestion", "diwali");
            log.write("change messages", "readyTitle");
            log.write("switch features", "ready true");
            log.write("test suggestion", "diwali with OWNER, phones: 1");
        }
        log.write("save suggestion", "holi");
        assertEquals(List.of(1L, 1L, 1L, 3L, 3L), Stream.of("save suggestion diwali", "save suggestion holi", "change messages readyTitle", "switch features ready true",
                "test suggestion diwali with OWNER, phones: 1").map(line -> lines().stream().filter(("owner@gmail.com: " + line)::equals).count()).toList());
    }

    private void line (String detail, long at) {
        mongo.insert(new AdminLogEntry().setAt(new Date(at)).setAction("x").setDetail(detail));
    }

    @Test
    void pageByPageNothingIsLost () {
        assertEquals(new AdminLog.Page(List.of(), null), log.page(null));
        // Several lines at one moment, also at the end of a page
        for (int i = 0; i < 120; i++) {
            line(String.valueOf(i), 1_000_000 + i / 3);
        }
        List<String> seen = new java.util.ArrayList<>();
        String next = null;
        int pages = 0;
        do {
            AdminLog.Page page = log.page(next);
            assertTrue(page.items().size() <= AdminLog.PAGE);
            page.items().forEach(one -> seen.add(one.detail()));
            next = page.next();
            pages++;
        } while (next != null);
        assertEquals(3, pages);
        assertEquals(120, seen.size());
        assertEquals(120, java.util.Set.copyOf(seen).size());
        assertEquals("119", seen.getFirst());
        assertEquals("0", seen.getLast());
        org.junit.jupiter.api.Assertions.assertThrows(com.av.pixel.exception.Error.class, () -> log.page("x"));
    }
}
