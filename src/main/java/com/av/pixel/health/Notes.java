package com.av.pixel.health;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentJson;
import com.av.pixel.exception.Error;
import com.mongodb.client.result.UpdateResult;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * Keeps the [CRITICAL] lines of the log, because nobody reads a log every day. Whoever writes such a line never waits
 * for the database, and nothing here writes to the log while it works, or one fault would make the next.
 */
@Component
@Slf4j
public class Notes {

    static final String MARK = "[CRITICAL]";
    private static final int ROOM = 200;
    private static final int LONGEST = 500;
    private static final int LIST = 100;
    private static final Duration KEEP = Duration.ofDays(30);
    private static final String NAME = "admin-notes";

    private final MongoTemplate mongoTemplate;
    private final AdminLog adminLog;
    private final BlockingQueue<Line> lines = new ArrayBlockingQueue<>(ROOM);
    private final Listener listener = new Listener();
    private volatile Thread writer;

    private record Line (String id, String text, Date at) {
    }

    /** @param first and last are when it happened */
    public record View (String id, String text, int count, Date first, Date last) {
    }

    public Notes (MongoTemplate mongoTemplate, AdminLog adminLog) {
        this.mongoTemplate = mongoTemplate;
        this.adminLog = adminLog;
    }

    /** Before the others who begin their work at this moment, because they may have something to say. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public synchronized void start () {
        if (writer != null || !(LoggerFactory.getILoggerFactory() instanceof LoggerContext logs)) {
            return;
        }
        listener.setContext(logs);
        listener.setName(NAME);
        listener.start();
        logs.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(listener);
        writer = Thread.ofPlatform().name(NAME).daemon().start(this::work);
        try {
            mongoTemplate.indexOps(Note.class).ensureIndex(new Index("last", Sort.Direction.ASC).named("last_expires").expire(KEEP));
        } catch (RuntimeException e) {
            log.error("[CRITICAL] The index for notes could not be created: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    public synchronized void stop () {
        if (writer == null) {
            return;
        }
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).detachAppender(listener);
        listener.stop();
        writer.interrupt();
        writer = null;
    }

    private class Listener extends UnsynchronizedAppenderBase<ILoggingEvent> {
        @Override
        protected void append (ILoggingEvent event) {
            String line = event.getMessage();
            if (line == null || !line.startsWith(MARK) || Thread.currentThread() == writer) {
                return;
            }
            // Full means that there is trouble enough to look at already
            lines.offer(new Line(id(event.getLoggerName(), line), cut(event.getFormattedMessage()), new Date(event.getTimeStamp())));
        }
    }

    /** The line before its values are filled in, so one fault is one note. */
    static String id (String logger, String line) {
        return ContentJson.hash((logger + "\n" + line).getBytes(StandardCharsets.UTF_8));
    }

    private static String cut (String text) {
        return text.length() <= LONGEST ? text : text.substring(0, text.offsetByCodePoints(0, text.codePointCount(0, LONGEST) - 1)) + "…";
    }

    private void work () {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                write(lines.take());
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                // The database is away. The line is in the log all the same, and this thread must go on
            }
        }
    }

    private void write (Line line) {
        Query query = Query.query(Criteria.where("_id").is(line.id()));
        Update update = new Update().setOnInsert("first", line.at()).max("last", line.at()).set("text", line.text()).inc("count", 1).unset("done");
        try {
            mongoTemplate.upsert(query, update, Note.class);
        } catch (DuplicateKeyException e) {
            // Another server wrote it for the first time at the same moment, so now it is there
            mongoTemplate.upsert(query, update, Note.class);
        }
    }

    /** What nobody has looked at yet, the newest first. */
    public List<View> open () {
        return mongoTemplate.find(Query.query(Criteria.where("done").is(null)).with(Sort.by(Sort.Direction.DESC, "last")).limit(LIST), Note.class).stream()
                .map(note -> new View(note.getId(), note.getText(), note.getCount(), note.getFirst(), note.getLast())).toList();
    }

    public void done (String id) {
        UpdateResult result = mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(id)), Update.update("done", new Date()), Note.class);
        if (result.getMatchedCount() == 0) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such note");
        }
        adminLog.write("note done", id);
    }
}
