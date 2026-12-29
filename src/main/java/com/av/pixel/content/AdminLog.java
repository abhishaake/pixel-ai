package com.av.pixel.content;

import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.exception.Error;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;

@Component
@Slf4j
@AllArgsConstructor
public class AdminLog {

    static final String SAVE = "save drafts";
    /** The page saves these by itself while somebody types. That must not become a line for every second. */
    private static final Set<String> TYPED = Set.of(SAVE, "save suggestion", "change messages");
    private static final Duration SAME = Duration.ofMinutes(10);
    static final int PAGE = 50;

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void createIndex () {
        try {
            mongoTemplate.indexOps(AdminLogEntry.class).ensureIndex(new Index("at", Sort.Direction.DESC).named("at_-1"));
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on admin_log: {}", e.getMessage());
        }
    }

    public void write (String action, String detail) {
        String who = AdminCaller.who();
        Date now = new Date();
        if (TYPED.contains(action) && mongoTemplate.exists(Query.query(Criteria.where("at").gt(new Date(now.getTime() - SAME.toMillis()))
                .and("who").is(who).and("action").is(action).and("detail").is(detail)), AdminLogEntry.class)) {
            return;
        }
        mongoTemplate.insert(new AdminLogEntry().setAt(now).setWho(who).setAction(action).setDetail(detail));
    }

    /** @param who null on lines from before 8.0 */
    public record Line (Date at, String who, String action, String detail) {
    }

    /** @param next for the page after this one, or null */
    public record Page (List<Line> items, String next) {
    }

    /** The newest first. @param before what the page before gave as next, or null */
    public Page page (String before) {
        Query query = before == null ? new Query() : Query.query(Criteria.where("at").lt(time(before)));
        List<AdminLogEntry> found = mongoTemplate.find(query.with(Sort.by(Sort.Direction.DESC, "at", "_id")).limit(PAGE + 1), AdminLogEntry.class);
        boolean isMore = found.size() > PAGE;
        List<AdminLogEntry> page = isMore ? found.subList(0, PAGE) : found;
        if (isMore) {
            // The next page begins with an earlier moment, so lines of one moment stay together
            Date cut = found.getLast().getAt();
            List<AdminLogEntry> whole = page.stream().filter(line -> !line.getAt().equals(cut)).toList();
            page = whole.isEmpty() ? page : whole;
        }
        return new Page(page.stream().map(line -> new Line(line.getAt(), line.getWho(), line.getAction(), line.getDetail())).toList(),
                isMore ? String.valueOf(page.getLast().getAt().getTime()) : null);
    }

    private static Date time (String before) {
        try {
            return new Date(Long.parseLong(before));
        } catch (NumberFormatException e) {
            throw new Error("before must be what the last page gave as next");
        }
    }
}
