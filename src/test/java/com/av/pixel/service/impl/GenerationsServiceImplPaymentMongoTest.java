package com.av.pixel.service.impl;

import com.av.pixel.cache.Cache;
import com.av.pixel.cache.RLock;
import com.av.pixel.client.GoEnhanceClient;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.credits.V1Payments;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.dto.ModelPricingDTO;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.enums.VideoEffectJobStatusEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.AsyncUtil;
import com.av.pixel.helper.GenerationHelper;
import com.av.pixel.repository.VideoEffectJobRepository;
import com.av.pixel.request.GenerateRequest;
import com.av.pixel.request.VideoEffectRequest;
import com.av.pixel.response.goenhance.GoEnhanceGenerateResponse;
import com.av.pixel.response.goenhance.GoEnhanceJobResponse;
import com.av.pixel.service.S3Service;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Work of the old apps is paid like a job. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class GenerationsServiceImplPaymentMongoTest {

    private static final UserDTO USER = new UserDTO().setCode("P1");
    private static final MockMultipartFile PHOTO = new MockMultipartFile("reference_image", new byte[]{1});

    private MoneyBench bench;
    private VideoEffectJobRepository videoJobs;
    private final GoEnhanceClient video = mock(GoEnhanceClient.class);
    private final GenerationHelper generations = mock(GenerationHelper.class);
    private final S3Service s3 = mock(S3Service.class);
    private GenerationsServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp () throws Exception {
        bench = new MoneyBench();
        videoJobs = bench.repositories.getRepository(VideoEffectJobRepository.class);
        AsyncUtil async = new AsyncUtil();
        ReflectionTestUtils.setField(async, "taskExecutor", new SyncTaskExecutor());
        List<Object> real = List.of(bench.mongo, bench.userCredits, videoJobs, video, generations, s3, async, new RLock(),
                new V1Payments(bench.wallet, bench.history, bench.mail));
        Constructor<?> constructor = GenerationsServiceImpl.class.getConstructors()[0];
        service = (GenerationsServiceImpl) constructor.newInstance(Arrays.stream(constructor.getParameterTypes())
                .map(type -> real.stream().filter(type::isInstance).findFirst().orElseGet(() -> mock(type))).toArray());
        when(s3.uploadFile(anyString(), any())).thenReturn("https://files.test/photo.jpg");
        HttpResponse<byte[]> file = mock(HttpResponse.class);
        when(file.body()).thenReturn(new byte[]{1});
        when(s3.downloadImage(any())).thenReturn(file);
        when(generations.saveVideoEffectGeneration(any(), any(), any(), any(), any(), any(), anyBoolean())).thenAnswer(call -> {
            Generations made = new Generations();
            made.setId(new ObjectId());
            return made;
        });
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void aPictureIsSetAsidePaidOrReturned () {
        bench.user("P1", 25);
        Cache.setModelPricingMap(new ConcurrentHashMap<>(Map.of("V_3_TURBO", new ModelPricingDTO().setBasePrice(10d).setBasePriceMultiplier(1d))));
        when(generations.saveUserGeneration(any(), any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            assertEquals(new Balance(15, 10), bench.wallet.balance("P1"));
            assertEquals(bench.credit("P1").getHolds().getFirst().job(), call.getArgument(6), "HoldSweep finds the picture by it");
            Generations made = new Generations().setImages(List.of());
            made.setId(new ObjectId());
            return made;
        });
        service.generate(USER, picture("PIXEL_V3"), null);
        assertEquals(new Balance(15, 0), bench.wallet.balance("P1"));
        assertEquals(OrderTypeEnum.IMAGE_GENERATION, bench.rows().getFirst().getOrderType());

        doThrow(new IllegalStateException("cannot save")).when(generations).saveUserGeneration(any(), any(), any(), any(), any(), any(), any());
        assertThrows(RuntimeException.class, () -> service.generate(USER, picture("PIXEL_V3"), null));
        // The old code leaves this mark on the thread
        Thread.interrupted();
        assertEquals(new Balance(15, 0), bench.wallet.balance("P1"));

        bench.wallet.hold("P1", "P1:job", 10);
        assertEquals(402, assertThrows(Error.class, () -> service.generate(USER, picture("PIXEL_V3"), null)).getHttpStatus().value());
        Thread.interrupted();
        assertEquals(1, bench.rows().size());
    }

    private static GenerateRequest picture (String model) {
        return new GenerateRequest().setPrompt("a cat").setNoOfImages(1).setModel(model).setPrivateImage(false);
    }

    @Test
    void aVideoThatCannotStartCostsNothing () {
        bench.user("P1", 250);
        assertThrows(Error.class, () -> service.generateVideoEffect(USER, new VideoEffectRequest().setEffect("1"), PHOTO));
        assertEquals(new Balance(250, 0), bench.wallet.balance("P1"));
        assertEquals(List.of(), bench.rows());
    }

    @Test
    void nothingIsSentWithoutFreeCredits () {
        bench.user("P1", 250);
        bench.wallet.hold("P1", "P1:job", 100);
        Error refused = assertThrows(Error.class, () -> service.generateVideoEffect(USER, new VideoEffectRequest().setEffect("1"), PHOTO));
        assertEquals(402, refused.getHttpStatus().value());
        verify(video, never()).generateVideoEffect(any(), any(), any(), any());
        assertEquals(new Balance(150, 100), bench.wallet.balance("P1"));
    }

    @Test
    void aFinishedVideoIsPaidOnce () {
        bench.user("P1", 250);
        GoEnhanceGenerateResponse accepted = mock(GoEnhanceGenerateResponse.class);
        when(accepted.getImgUuid()).thenReturn("u1");
        when(video.generateVideoEffect(any(), any(), any(), any())).thenReturn(accepted);
        GoEnhanceJobResponse done = answer(true);
        // While it is being made its credits are already gone, so nothing else can use them
        when(video.getJobStatus("u1")).thenAnswer(call -> {
            assertEquals(new Balance(50, 200), bench.wallet.balance("P1"));
            return done;
        });
        service.generateVideoEffect(USER, new VideoEffectRequest().setEffect("1"), PHOTO);
        assertEquals(new Balance(50, 0), bench.wallet.balance("P1"));
        Transactions row = bench.rows().getFirst();
        assertEquals(OrderTypeEnum.VIDEO_EFFECT, row.getOrderType());
        assertEquals(List.of(250, 200, 50), List.of(row.getCreditsBefore(), row.getCreditsInvolved(), row.getCreditsAfter()));
        verify(bench.mail).sendMilestoneMail("P1");
        assertEquals(row.getOrderId(), videoJobs.findAll().getFirst().getGenerationId());
    }

    @Test
    void theListOfWaitingVideosSettlesThem () {
        bench.user("P1", 1000);
        for (String job : List.of("done", "failed")) {
            bench.wallet.hold("P1", "v1:" + job, 200);
            videoJobs.save(new VideoEffectJob().setImgUuid(job).setUserCode("P1").setHold("v1:" + job).setStatus(VideoEffectJobStatusEnum.PENDING));
        }
        // From before 8.0: nothing was set aside
        videoJobs.save(new VideoEffectJob().setImgUuid("old").setUserCode("P1").setStatus(VideoEffectJobStatusEnum.PENDING));
        GoEnhanceJobResponse done = answer(true), failed = answer(false);
        when(video.getJobStatus("done")).thenReturn(done);
        when(video.getJobStatus("old")).thenReturn(done);
        when(video.getJobStatus("failed")).thenReturn(failed);
        service.processPendingVideoEffectJobs();
        assertEquals(new Balance(600, 0), bench.wallet.balance("P1"));
        assertEquals(400, bench.credit("P1").getUtilised());
        assertEquals(2, bench.rows().size());
    }

    private static GoEnhanceJobResponse answer (boolean success) {
        GoEnhanceJobResponse answer = mock(GoEnhanceJobResponse.class);
        when(answer.isSuccess()).thenReturn(success);
        when(answer.getVideoUrl()).thenReturn(success ? "https://files.test/video.mp4" : null);
        return answer;
    }
}
