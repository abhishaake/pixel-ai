package com.av.pixel.notices;

import com.av.pixel.accounts.Leaving;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Indexes for messages, ideas, offers, counts and friends. Those by user code are in AccountIndexes too, and must be the same there. */
@Component
@Slf4j
@AllArgsConstructor
public class NoticeIndexes {

    private static final Duration KEEP = Duration.ofDays(90);

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void create () {
        ensure("devices", by("userCode"));
        ensure("devices", by("session"));
        // Only phones that want ideas, in the order in which Ideas goes through them
        ensure("devices", by("ideas").on("_id", Sort.Direction.ASC).partial(PartialIndexFilter.of(Criteria.where("ideas").is(true))));
        // To know quickly that nobody wants offers
        ensure("devices", by("offers").partial(PartialIndexFilter.of(Criteria.where("offers").is(true))));
        ensure("devices", by("seenAt").expire(Duration.ofDays(180)));
        ensure("outbox", by("state").on("due", Sort.Direction.ASC));
        ensure("outbox", by("userCode"));
        ensure("outbox", by("created").expire(KEEP));
        ensure("activities", by("userCode"));
        ensure("activities", by("at").expire(Duration.ofDays(1)));
        ensure("idea_people", by("userCode"));
        ensure("offer_people", by("userCode"));
        ensure("offer_people", by("offer.from"));
        // At the moment that stands there
        ensure("offer_people", by("goneAt").expire(Duration.ZERO));
        ensure("events", by("day").on("name", Sort.Direction.ASC));
        ensure("events", by("userCode"));
        ensure("events", by("at").expire(KEEP));
        ensure("visits", by("first"));
        ensure("visits", by("userCode"));
        ensure("visits", by("at").expire(KEEP));
        ensure("step_sums", by("at").expire(KEEP));
        ensure(Leaving.FRIEND_CODES, by("userCode").unique());
        ensure("friends", by("userCode"));
        ensure("friends", by("inviter"));
        ensure("friends", by("state").on("payAt", Sort.Direction.ASC));
        // For the first purchase of somebody with a friend's code
        ensure("credit_claims", by("userCode"));
    }

    private static Index by (String field) {
        return new Index(field, Sort.Direction.ASC);
    }

    private void ensure (String table, Index index) {
        try {
            mongoTemplate.indexOps(table).ensureIndex(index);
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on {}: {}", table, e.getMessage());
        }
    }
}
