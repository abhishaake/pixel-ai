package com.av.pixel.accounts;

import com.av.pixel.dao.LikeGenerationMap;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Indexes for joining, leaving and the list of credits, and one for the numbers of the admin page. */
@Component
@Slf4j
@AllArgsConstructor
public class AccountIndexes {

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void create () {
        ensure(User.class, new Index("email", Sort.Direction.ASC).named("email_any_case").sparse().collation(Identities.ANY_CASE));
        ensure(User.class, new Index("sweepAt", Sort.Direction.ASC).named("sweepAt_1").sparse());
        ensure(User.class, new Index("joinedTo", Sort.Direction.ASC).named("joinedTo_1").sparse());
        ensure(UserToken.class, new Index("userCode", Sort.Direction.ASC).named("userCode_1"));
        ensure(Transactions.class, new Index("userCode", Sort.Direction.ASC).on("created", Sort.Direction.DESC).named("userCode_1_created_-1"));
        ensure(LeftIdentity.class, new Index("at", Sort.Direction.ASC).named("at_expires").expire(Duration.ofDays(365)));
        // Each deletion looks through all of these many times, and some are the big tables of the old app
        for (Leaving.Table table : Leaving.DELETED) {
            Index index = new Index(table.field(), Sort.Direction.ASC);
            // Everybody has one code for friends. The same as in NoticeIndexes
            ensure(table.name(), table.name().equals(Leaving.FRIEND_CODES) ? index.unique() : index);
        }
        ensure(LikeGenerationMap.class, new Index("userCode", Sort.Direction.ASC));
    }

    private void ensure (Class<?> type, Index index) {
        ensure(mongoTemplate.getCollectionName(type), index);
    }

    private void ensure (String table, Index index) {
        try {
            mongoTemplate.indexOps(table).ensureIndex(index);
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on {}: {}", table, e.getMessage());
        }
    }
}
