package com.av.pixel.health;

import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.exception.Error;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class NotesMongoTest {

    private static final Logger ONE = LoggerFactory.getLogger("test.one");
    private static final Logger TWO = LoggerFactory.getLogger("test.two");

    private MongoClient client;
    private MongoTemplate mongo;
    private Notes notes;

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        notes = new Notes(mongo, new AdminLog(mongo));
        notes.start();
        notes.start();
    }

    @AfterEach
    void tearDown () {
        notes.stop();
        mongo.getDb().drop();
        client.close();
    }

    private static void until (BooleanSupplier isSo) throws InterruptedException {
        for (int i = 0; i < 200 && !isSo.getAsBoolean(); i++) {
            Thread.sleep(25);
        }
        assertTrue(isSo.getAsBoolean());
    }

    @Test
    void oneFaultIsOneNoteWithACount () throws Exception {
        for (int i = 0; i < 4; i++) {
            ONE.error("[CRITICAL] Job {} is stuck", i, new IllegalStateException("x"));
        }
        TWO.error("[CRITICAL] Job {} is stuck", 9);
        ONE.error("Job {} failed", 1);
        ONE.error("It is [CRITICAL] here");
        ONE.warn("[CRITICAL] {}", "a".repeat(2000));
        until(() -> notes.open().stream().mapToInt(Notes.View::count).sum() == 6);
        assertEquals(3, notes.open().size());
        Notes.View stuck = notes.open().stream().filter(note -> note.count() == 4).findFirst().orElseThrow();
        assertEquals("[CRITICAL] Job 3 is stuck", stuck.text());
        assertTrue(!stuck.last().before(stuck.first()));
        assertTrue(notes.open().stream().allMatch(note -> note.text().length() <= 500));

        notes.done(stuck.id());
        assertEquals(2, notes.open().size());
        ONE.error("[CRITICAL] Job {} is stuck", 5);
        until(() -> notes.open().size() == 3);
        assertEquals(5, notes.open().stream().filter(note -> note.id().equals(stuck.id())).findFirst().orElseThrow().count(), "open again");
        assertEquals("note done " + stuck.id(), mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getAction() + " " + line.getDetail()).reduce("", String::concat));
        assertThrows(Error.class, () -> notes.done("gone"));
        assertTrue(mongo.indexOps(Note.class).getIndexInfo().stream().anyMatch(index -> index.getExpireAfter().isPresent()));
    }

    @Test
    void whoeverLogsNeverWaits () {
        MongoTemplate broken = mock(MongoTemplate.class);
        when(broken.indexOps(Note.class)).thenThrow(new IllegalStateException("away"));
        when(broken.upsert(any(), any(), any(Class.class))).thenAnswer(call -> {
            // The driver says something too, on this very thread
            ONE.error("[CRITICAL] {}", "the database is away");
            Thread.sleep(50);
            throw new IllegalStateException("away");
        });
        Notes other = new Notes(broken, mock(AdminLog.class));
        other.start();
        try {
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
                for (int i = 0; i < 1000; i++) {
                    TWO.error("[CRITICAL] {}", i);
                }
            });
        } finally {
            other.stop();
        }
        assertEquals(List.of(), notes.open().stream().filter(note -> note.text().isBlank()).toList());
    }

    @Test
    void nothingIsWrittenAfterTheEnd () throws Exception {
        notes.stop();
        notes.stop();
        ONE.error("[CRITICAL] late");
        Thread.sleep(200);
        assertEquals(List.of(), notes.open());
    }
}
