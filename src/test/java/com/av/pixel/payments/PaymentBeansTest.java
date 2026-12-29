package com.av.pixel.payments;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.MeView;
import com.av.pixel.cache.RLock;
import com.av.pixel.config.RestTemplateConfig;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.credits.Wallet;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.notices.Features;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.offers.Offers;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.UserCreditService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.ses.SesClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class PaymentBeansTest {

    @Test
    void springCanBuildEveryPart () {
        server().run(context -> {
            context.getBean(ApplePurchases.class);
            context.getBean(MeView.class);
            assertFalse(context.getBean(DeviceCheck.class).isOn(), "off until somebody switches it on");
        });
        server().withPropertyValues("jobs.free-pictures=true", "devicecheck.team=a", "devicecheck.key-id=b", "devicecheck.key=c")
                .run(context -> assertTrue(context.getBean(DeviceCheck.class).isOn()));
    }

    private static ApplicationContextRunner server () {
        ApplicationContextRunner server = new ApplicationContextRunner();
        for (Class<?> other : List.of(SesClient.class, S3Client.class, MongoTemplate.class, UserRepository.class, TransactionRepository.class,
                UserCreditService.class, SesEmailService.class, Wallet.class, AppleTransactionVerifier.class)) {
            server = withMock(server, other);
        }
        return server.withUserConfiguration(RestTemplateConfig.class, RLock.class, Codes.class, Packs.class, SandboxDays.class, CreditGrantService.class,
                ApplePurchases.class, DeviceCheckConfig.class, AdminLog.class, ContentConfig.class, ContentDrafts.class, ContentPublisher.class,
                Features.class, FreePictures.class, MeView.class, Offers.class, OfferDesk.class, Steps.class);
    }

    private static <T> ApplicationContextRunner withMock (ApplicationContextRunner server, Class<T> type) {
        return server.withBean(type, () -> mock(type));
    }
}
