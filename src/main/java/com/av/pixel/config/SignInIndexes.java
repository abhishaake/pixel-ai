package com.av.pixel.config;

import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserToken;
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

/** Creates the indexes that sign-in and purchases need. Does nothing when they are already there. */
@Component
@Slf4j
@AllArgsConstructor
public class SignInIndexes {

    private static final int BSON_STRING = 2;

    private final MongoTemplate mongoTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void create () {
        ensure(UserToken.class, new Index("tokenHash", Sort.Direction.ASC).named("tokenHash_1").sparse());
        // Sessions from before 8.0 are still found by this one.
        ensure(UserToken.class, new Index("accessToken", Sort.Direction.ASC).named("accessToken_1").sparse());
        ensure(Transactions.class, new Index("orderId", Sort.Direction.ASC).named("orderId_1"));
        ensure(User.class, onlyOnce("appleSubject"));
        ensure(User.class, onlyOnce("googleSubject"));
        ensure(UserCredit.class, onlyOnce("userCode"));
        // MongoDB does not search with those, because our questions do not say that the value is text.
        ensure(User.class, plain("code"));
        ensure(User.class, plain("appleSubject"));
        ensure(User.class, plain("googleSubject"));
        ensure(UserCredit.class, plain("userCode"));
    }

    /** No two living records may share this value. */
    private static Index onlyOnce (String field) {
        return new Index(field, Sort.Direction.ASC).named(field + "_unique").unique()
                .partial(PartialIndexFilter.of(Criteria.where(field).type(BSON_STRING).and("deleted").is(false)));
    }

    private static Index plain (String field) {
        return new Index(field, Sort.Direction.ASC).named(field + "_1");
    }

    private void ensure (Class<?> type, Index index) {
        try {
            mongoTemplate.indexOps(type).ensureIndex(index);
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on {}: {}", type.getSimpleName(), e.getMessage());
        }
    }
}
