package com.av.pixel.credits;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.Guests;
import com.av.pixel.accounts.MeView;
import com.av.pixel.accounts.People;
import com.av.pixel.accounts.SessionCount;
import com.av.pixel.accounts.SessionLimit;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.controller.v2.CreditAdminController;
import com.av.pixel.controller.v2.MeController;
import com.av.pixel.controller.v2.SessionController;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.offers.Offers;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.UserCreditService;
import com.av.pixel.service.UserTokenService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;

import software.amazon.awssdk.services.ses.SesClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class MoneyBeansTest {

    /** Also without the parts for photos and for running jobs. */
    @Test
    void springCanBuildEveryPart () {
        ApplicationContextRunner server = new ApplicationContextRunner().withBean(SesClient.class, () -> mock(SesClient.class));
        for (Class<?> other : List.of(MongoTemplate.class, UserRepository.class, UserCreditService.class, UserTokenService.class,
                SequenceGeneratorService.class, SesEmailService.class, FreePictures.class, AdminLog.class, ContentPublisher.class, Offers.class)) {
            server = withMock(server, other);
        }
        server.withUserConfiguration(WalletMongo.class, CreditHistory.class, V1Payments.class, HoldSweep.class, SpendLimitMongo.class,
                TriesMongo.class, Gifts.class, MoneyIndexes.class, Consent.class, Guests.class, Codes.class, MeView.class, People.class, StoppedUsers.class, SessionLimit.class,
                SessionController.class, MeController.class, CreditAdminController.class).run(context -> context.getBean(MeController.class));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
    void theDatabaseHasItsIndexes () {
        try (MoneyBench bench = new MoneyBench()) {
            assertTrue(index(bench, UserCredit.class, "holds_at").isSparse());
            assertEquals(2, index(bench, Transactions.class, "userCode_1_orderType_1").getIndexFields().size());
            assertEquals(7 * 24, index(bench, UserTries.class, "at_expires").getExpireAfter().orElseThrow().toHours());
            assertEquals(2, index(bench, SessionCount.class, "at_expires").getExpireAfter().orElseThrow().toHours());
        }
    }

    private static <T> ApplicationContextRunner withMock (ApplicationContextRunner server, Class<T> type) {
        return server.withBean(type, () -> mock(type));
    }

    private static IndexInfo index (MoneyBench bench, Class<?> type, String name) {
        return bench.mongo.indexOps(type).getIndexInfo().stream().filter(index -> index.getName().equals(name)).findFirst().orElseThrow();
    }
}
