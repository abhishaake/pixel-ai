package com.av.pixel.accounts;

import com.av.pixel.jobs.FreePictures;
import com.av.pixel.apple.AppleSignIn;
import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.config.RestTemplateConfig;
import com.av.pixel.controller.v2.AccountController;
import com.av.pixel.controller.v2.SessionController;
import com.av.pixel.credits.Wallet;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.jobs.UserFiles;
import com.av.pixel.library.OldItems;
import com.av.pixel.offers.Offers;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.photos.PhotoServiceImpl;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.service.UserCreditService;
import com.av.pixel.service.UserTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

class AccountBeansTest {

    /** Also before the owner has made the key for Sign in with Apple. */
    @Test
    void springCanBuildEveryPart () {
        ApplicationContextRunner server = new ApplicationContextRunner().withPropertyValues("apple.app-store.bundle-id=our.app");
        for (Class<?> other : List.of(MongoTemplate.class, UserRepository.class, UserCreditService.class, UserTokenService.class, Wallet.class,
                SequenceGeneratorService.class, IdentityVerifier.class, PrivateFiles.class, ImageReader.class, SafetyCheck.class, OldItems.class, FreePictures.class, Offers.class)) {
            server = withMock(server, other);
        }
        server.withUserConfiguration(RestTemplateConfig.class, Codes.class, Identities.class, AccountIndexes.class, SessionLimit.class, MeView.class,
                        Guests.class, Join.class, SignIn.class, JobStore.class, Ffmpeg.class, ClipCheck.class, PhotoServiceImpl.class, UserFiles.class,
                        AppleSignIn.class, Leaving.class, AccountView.class, CreditList.class, AccountController.class, SessionController.class)
                .run(context -> {
                    assertNotNull(context.getBean(AccountController.class));
                    assertNotNull(context.getBean(SessionController.class));
                });
    }

    private static <T> ApplicationContextRunner withMock (ApplicationContextRunner server, Class<T> type) {
        return server.withBean(type, () -> mock(type));
    }
}
