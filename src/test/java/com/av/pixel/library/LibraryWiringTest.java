package com.av.pixel.library;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.MeView;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.LiveContent;
import com.av.pixel.controller.v2.HelpController;
import com.av.pixel.controller.v2.IdeaController;
import com.av.pixel.controller.v2.JobController;
import com.av.pixel.controller.v2.OldItemController;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.credits.TriesMongo;
import com.av.pixel.credits.Wallet;
import com.av.pixel.engines.Engines;
import com.av.pixel.engines.FalText;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.help.HelpService;
import com.av.pixel.jobs.BetterWords;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.jobs.JobService;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.jobs.JobViews;
import com.av.pixel.jobs.JobWorker;
import com.av.pixel.jobs.UserFiles;
import com.av.pixel.notices.Activities;
import com.av.pixel.notices.Notices;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.safety.SafetyConfig;
import com.av.pixel.service.S3Service;
import com.av.pixel.service.SesEmailService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import software.amazon.awssdk.services.rekognition.RekognitionClient;
import software.amazon.awssdk.services.ses.SesClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

class LibraryWiringTest {

    @Test
    void springCanBuildEveryPart () {
        ApplicationContextRunner server = new ApplicationContextRunner();
        for (Class<?> other : List.of(MongoTemplate.class, UserRepository.class, S3Service.class, SesClient.class, SesEmailService.class, RekognitionClient.class, JobWorker.class, UserFiles.class,
                PrivateFiles.class, LiveContent.class, Wallet.class, SpendLimit.class,
                PhotoService.class, ResultCheck.class, Engines.class, Consent.class, MeView.class, FreePictures.class, AdminLog.class, Notices.class, Activities.class)) {
            server = withMock(server, other);
        }
        server.withUserConfiguration(Codes.class, OldItems.class, TriesMongo.class, SafetyConfig.class, StoppedUsers.class, FalText.class, BetterWords.class, JobStore.class, JobViews.class, JobService.class,
                HelpService.class, JobController.class, OldItemController.class, HelpController.class, IdeaController.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertNotNull(context.getBean(OldItemController.class));
            assertNotNull(context.getBean(HelpController.class));
            assertNotNull(context.getBean(IdeaController.class));
        });
    }

    private static <T> ApplicationContextRunner withMock (ApplicationContextRunner server, Class<T> type) {
        return server.withBean(type, () -> mock(type));
    }
}
