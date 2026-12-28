package com.av.pixel.credits;

import com.av.pixel.accounts.SessionCount;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.UserCredit;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Indexes for credits, limits and guests. That each user has one balance is kept by SignInIndexes. */
@Component
@Slf4j
@AllArgsConstructor
public class MoneyIndexes {

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void create () {
        ensure(UserCredit.class, new Index("holds.at", Sort.Direction.ASC).named("holds_at").sparse());
        ensure(Transactions.class, new Index("userCode", Sort.Direction.ASC).on("orderType", Sort.Direction.ASC).named("userCode_1_orderType_1"));
        ensure(UserTries.class, new Index("at", Sort.Direction.ASC).named("at_expires").expire(Duration.ofDays(7)));
        ensure(SessionCount.class, new Index("at", Sort.Direction.ASC).named("at_expires").expire(Duration.ofHours(2)));
    }

    private void ensure (Class<?> type, Index index) {
        try {
            mongoTemplate.indexOps(type).ensureIndex(index);
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on {}: {}", type.getSimpleName(), e.getMessage());
        }
    }
}
