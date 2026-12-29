package com.av.pixel.config;

import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class SignInIndexesMongoTest {

    /** Each open Making page asks these every few seconds. */
    @Test
    void nothingReadsAWholeTable () {
        try (MoneyBench bench = new MoneyBench()) {
            for (int i = 0; i < 50; i++) {
                bench.user("P" + i, 1);
            }
            assertUsesAnIndex(bench, "user_credit", "userCode");
            for (String field : new String[]{"code", "appleSubject", "googleSubject"}) {
                assertUsesAnIndex(bench, "users", field);
            }
        }
    }

    @Test
    void sessionsFromBeforeAreFoundWithoutReadingAll () {
        try (MoneyBench bench = new MoneyBench()) {
            new SignInIndexes(bench.mongo).create();
            Document plan = bench.mongo.getCollection("user_token").find(new Document("accessToken", "a")).explain();
            assertTrue(plan.get("queryPlanner", Document.class).get("winningPlan").toString().contains("IXSCAN"));
        }
    }

    @Test
    void nothingIsThereTwice () {
        try (MoneyBench bench = new MoneyBench()) {
            bench.user("P1", 1);
            assertThrows(DuplicateKeyException.class, () -> bench.mongo.insert(new UserCredit().setUserCode("P1")));
            bench.users.save(new User().setCode("P2").setAppleSubject("a"));
            assertThrows(DuplicateKeyException.class, () -> bench.users.save(new User().setCode("P3").setAppleSubject("a")));
        }
    }

    private static void assertUsesAnIndex (MoneyBench bench, String table, String field) {
        Document plan = bench.mongo.getCollection(table).find(new Document(field, "P7").append("deleted", false)).explain();
        String how = plan.get("queryPlanner", Document.class).get("winningPlan").toString();
        assertTrue(how.contains("IXSCAN"), () -> table + "." + field + ": " + how);
        assertTrue(plan.get("executionStats", Document.class).getInteger("totalDocsExamined") <= 1);
        assertEquals(true, plan.get("executionStats", Document.class).getBoolean("executionSuccess"));
    }
}
