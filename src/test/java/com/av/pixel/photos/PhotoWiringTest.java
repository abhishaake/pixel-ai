package com.av.pixel.photos;

import com.av.pixel.accounts.Codes;
import com.av.pixel.credits.Wallet;
import com.av.pixel.files.FilesConfig;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.LiveGuard;
import com.av.pixel.safety.ResultCheck;
import com.av.pixel.safety.ResultCheckFfmpeg;
import com.av.pixel.safety.SafetyConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import software.amazon.awssdk.services.rekognition.RekognitionClient;
import software.amazon.awssdk.services.s3.S3Client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** Spring can put the parts together, also with nothing set. */
class PhotoWiringTest {

    private final ApplicationContextRunner server = new ApplicationContextRunner()
            .withBean(S3Client.class, () -> mock(S3Client.class)).withBean(RekognitionClient.class, () -> mock(RekognitionClient.class))
            .withBean(MongoTemplate.class, () -> mock(MongoTemplate.class)).withBean(Wallet.class, () -> mock(Wallet.class)).withBean(Codes.class, () -> mock(Codes.class))
            .withUserConfiguration(FilesConfig.class, SafetyConfig.class, LiveGuard.class, Ffmpeg.class, ImageReader.class, ResultCheckFfmpeg.class, ClipCheck.class, PhotoServiceImpl.class);

    @Test
    void starts () {
        server.run(context -> {
            assertNull(context.getStartupFailure());
            assertNotNull(context.getBean(PhotoService.class));
            assertNotNull(context.getBean(ResultCheck.class));
            assertNotNull(context.getBean(ClipCutter.class));
        });
        server.withPropertyValues("files.store=s3", "files.bucket=private-bucket", "aws.region=ap-south-1", "aws.access-key=test", "aws.secret-key=test", "content.channel=live")
                .run(context -> assertNull(context.getStartupFailure()));
    }

    /** All fixedDelay methods share one thread, and old work without time limits can block it for ever. */
    @Test
    void cleaningDoesNotWaitForOtherWork () throws Exception {
        Scheduled when = PhotoServiceImpl.class.getMethod("clean").getAnnotation(Scheduled.class);
        assertEquals("600000 60000 -1", when.fixedRate() + " " + when.initialDelay() + " " + when.fixedDelay());
    }
}
