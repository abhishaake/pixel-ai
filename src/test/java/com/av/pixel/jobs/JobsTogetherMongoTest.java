package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.credits.CreditHistory;
import com.av.pixel.credits.SpendDay;
import com.av.pixel.credits.SpendLimitMongo;
import com.av.pixel.credits.TriesMongo;
import com.av.pixel.credits.UserTries;
import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.credits.WalletMongo;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.engines.Engine.Look;
import com.av.pixel.engines.Engine.State;
import com.av.pixel.engines.Engines;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.FilesConfig;
import com.av.pixel.files.FolderFiles;
import com.av.pixel.files.FolderFiles.Permit;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Features;
import com.av.pixel.notices.NoticeBench;
import com.av.pixel.notices.Notices;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.photos.PhotoServiceImpl;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.IdeaCheck;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyConfig;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.impl.TransactionServiceImpl;
import com.av.pixel.service.impl.UserCreditServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The parts as they work together on a server: the real credits, daily limit, photos, permission and files. Only the AI
 * company is played, and nobody looks at the finished file. Needs a real MongoDB, see CreditGrantServiceMongoTest.
 */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobsTogetherMongoTest {

    @TempDir
    private Path folder;
    private Bench bench;
    private Wallet wallet;
    private FolderFiles files;
    private PhotoServiceImpl photos;
    private Consent consent;
    private JobStore store;
    private JobWorker worker;
    private JobService service;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        bench.clock.now = Instant.now();
        MongoRepositoryFactory repositories = new MongoRepositoryFactory(bench.mongo);
        UserCreditHelper first = mock(UserCreditHelper.class);
        when(first.getDefaultUserCredit()).thenReturn(0);
        wallet = new WalletMongo(bench.mongo, new UserCreditServiceImpl(repositories.getRepository(UserCreditRepository.class), bench.mongo, first,
                new TransactionServiceImpl(repositories.getRepository(TransactionRepository.class)), mock(SesEmailService.class)), new CreditHistory(bench.mongo));
        SafetyCheck safety = new SafetyConfig().safetyCheck(null, "trust", "", "");
        Codes codes = new Codes(bench.mongo);
        IdeaCheck ideas = new SafetyConfig().ideaCheck("trust", "us-east-1", "", "");
        files = (FolderFiles) new FilesConfig().privateFiles(null, "folder", folder.toString(), "http://localhost:8080", "", "", "", "", "", "", "");
        ClipCheck clips = new ClipCheck(new Ffmpeg(), safety, 20);
        photos = new PhotoServiceImpl(bench.mongo, files, new ImageReader(new Ffmpeg()), clips, safety, wallet, codes, 20_000);
        consent = Bench.consent(bench.mongo, photos, bench.publisher);
        store = new JobStore(bench.mongo, bench.clock);
        SpendLimitMongo limit = new SpendLimitMongo(bench.mongo, new BigDecimal("20"));
        TriesMongo tries = new TriesMongo(bench.mongo);
        Engines engines = new Engines(List.of(bench.engine));
        FreePictures free = new FreePictures(bench.mongo, codes, bench.phones, bench.publisher, new Features(bench.mongo), 30);
        Notices notices = new NoticeBench.Parts(bench.mongo, store, bench.push, bench.clock).notices;
        JobSteps steps = new JobSteps(store, wallet, limit, tries, files, photos, clips, bench.results, bench.music, engines, bench.publisher, consent, codes, "", 5, free, notices);
        worker = new JobWorker(store, steps, bench.results, 0);
        service = new JobService(store, worker, new JobViews(store, files, photos, notices), new UserFiles(store, files, photos, codes), bench.live, wallet, limit, tries, photos,
                safety, ideas, bench.results, engines, consent, new StoppedUsers(bench.mongo, null, codes, null), codes, 20, free);
        // Reading the balance makes it
        wallet.balance(Bench.USER);
        credits(1000);
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void credits (int credits) {
        bench.mongo.updateFirst(Query.query(Criteria.where("userCode").is(Bench.USER)), Update.update("available", credits), UserCredit.class);
    }

    /** What the phone does. */
    private String photo () throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(900, 600, BufferedImage.TYPE_INT_RGB), "jpeg", jpeg);
        PhotoService.Start start = photos.start(Bench.USER, jpeg.size(), "image/jpeg");
        String url = start.upload().url();
        Permit permit = files.permit(url.substring(url.lastIndexOf('/') + 1), FolderFiles.WRITE);
        files.put(permit.key(), jpeg.toByteArray(), permit.type());
        return photos.done(Bench.USER, start.id()).getId();
    }

    private static StartJobRequest request (String effect, String photo) {
        return Bench.request(effect).setPhotos(Map.of("photo", photo));
    }

    private Job finish (StartJobRequest request) {
        String id = JobStore.key(Bench.USER, request.getId());
        for (int i = 0; i < 500 && store.find(id).getStage() != Stage.ENDED; i++) {
            if (!worker.turn()) {
                bench.pass(5);
            }
        }
        return store.find(id);
    }

    private Job make (String effect, String photo) {
        StartJobRequest request = request(effect, photo);
        service.start(Bench.USER, request);
        assertEquals(new Balance(800, 200), wallet.balance(Bench.USER));
        return finish(request);
    }

    private long files () throws IOException {
        try (var all = Files.walk(folder)) {
            return all.filter(Files::isRegularFile).count();
        }
    }

    private Photo.State state (String photo) {
        return bench.mongo.findById(photo, Photo.class).getState();
    }

    private long spent () {
        return bench.mongo.findAll(SpendDay.class).getFirst().getSpent();
    }

    private static void refused (int status, String code, Executable call) {
        Refusal refusal = assertThrows(Refusal.class, call);
        assertEquals(status + " " + code, refusal.getStatus().value() + " " + refusal.getData().get("code"));
    }

    @Test
    void oneVideoFromPhotoToHistoryAndDeleted () throws IOException {
        String photo = photo();
        Job job = make("two", photo);
        assertEquals(Outcome.DONE, job.getOutcome());
        assertEquals(new Balance(800, 0), wallet.balance(Bench.USER));
        List<Transactions> rows = bench.mongo.findAll(Transactions.class).stream().filter(row -> row.getOrderType() == OrderTypeEnum.VIDEO_JOB).toList();
        assertEquals(1, rows.size());
        assertEquals(280_000, spent());
        assertTrue(files.get(job.getResultKey()).length > 0 && files.get(job.getPosterKey()).length > 0);

        service.delete(Bench.USER, job.getPhoneId());
        assertEquals(Photo.State.DELETED, state(photo));
        assertEquals(0, files(), "nothing of the user is left");
        assertEquals(new Balance(800, 0), wallet.balance(Bench.USER));
    }

    @Test
    void aFailureAndARefusalReturnTheCredits () throws IOException {
        for (State state : List.of(State.BROKEN, State.REFUSED)) {
            bench.engine.looks.put(Bench.MOVE, new Look(state, null, "code", state == State.REFUSED));
            Job job = make("one", photo());
            assertEquals(state == State.BROKEN ? Outcome.FAILED : Outcome.REFUSED, job.getOutcome());
            assertEquals(new Balance(1000, 0), wallet.balance(Bench.USER));
        }
        assertTrue(bench.mongo.findAll(Transactions.class).stream().noneMatch(row -> row.getOrderType() == OrderTypeEnum.VIDEO_JOB));
        assertEquals(230_000, spent(), "only the refusal costs us something");
        assertEquals(1, bench.mongo.findAll(UserTries.class).size());
    }

    @Test
    void tooFewCreditsThenThePermissionIsTakenBack () throws IOException {
        credits(199);
        String photo = photo();
        StartJobRequest request = request("one", photo);
        refused(402, "credits", () -> service.start(Bench.USER, request));
        assertEquals(new Balance(199, 0), wallet.balance(Bench.USER));
        consent.withdraw(Bench.USER);
        assertEquals(Photo.State.DELETED, state(photo));
        assertEquals(0, files());
        credits(1000);
        refused(403, "consent", () -> service.start(Bench.USER, request));
        assertEquals(new Balance(1000, 0), wallet.balance(Bench.USER));
        assertEquals(0, bench.engine.requests.size(), "the company never got the photo");
    }

    @Test
    void aFreePictureTouchesNoBalance () throws IOException {
        StartJobRequest request = Bench.freeRequest("phone").setPhotos(Map.of("photo", photo()));
        service.start(Bench.USER, request);
        assertEquals(new Balance(1000, 0), wallet.balance(Bench.USER));
        assertEquals(Outcome.DONE, finish(request).getOutcome());
        assertEquals(new Balance(1000, 0), wallet.balance(Bench.USER));
        assertTrue(bench.mongo.findAll(Transactions.class).isEmpty(), "nothing was paid, so the credit history says nothing");
        assertEquals(15_000, spent(), "it costs us something all the same");
    }

    @Test
    void takingThePermissionBackAfterAnItemAndDuringOne () throws IOException {
        String first = photo();
        make("one", first);
        credits(1000);
        String second = photo();
        StartJobRequest running = request("one", second);
        service.start(Bench.USER, running);
        consent.withdraw(Bench.USER);
        assertEquals(List.of(Photo.State.DELETED, Photo.State.CHECKED), List.of(state(first), state(second)));

        assertEquals(Outcome.DONE, finish(running).getOutcome(), "what runs may finish");
        assertEquals(Photo.State.DELETED, state(second));
        refused(403, "consent", () -> service.start(Bench.USER, request("one", first)));
        assertEquals(2, bench.engine.requests.size());

        consent.give(Bench.USER, 1);
        refused(422, "photo", () -> service.start(Bench.USER, request("one", first)));
        credits(1000);
        assertEquals(Outcome.DONE, make("one", photo()).getOutcome());
    }

    @Test
    void theSameItemAgainIsPaidOnce () throws IOException {
        StartJobRequest request = request("one", photo());
        assertTrue(service.start(Bench.USER, request).isNew());
        assertFalse(service.start(Bench.USER, request).isNew());
        finish(request);
        assertEquals("done", service.start(Bench.USER, request).job().get("state"));
        assertEquals(new Balance(800, 0), wallet.balance(Bench.USER));
    }

    /** The guest signed in after the job was written, but before it took its credits. */
    @Test
    void aClosedUserPaysNothing () throws IOException {
        for (boolean isHeld : List.of(false, true)) {
            StartJobRequest request = request("one", photo());
            service.start(Bench.USER, request);
            String id = JobStore.key(Bench.USER, request.getId());
            if (!isHeld) {
                wallet.giveBack(Bench.USER, id, 200);
            }
            bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(id)), Update.update("stage", Stage.HOLDING), Job.class);
            closed("A1");
            assertEquals(Outcome.UNPAID, finish(request).getOutcome());
            assertEquals(new Balance(1000, 0), wallet.balance(Bench.USER));
            closed(null);
        }
        assertEquals(0, bench.engine.requests.size());
    }

    private void closed (String joinedTo) {
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(Bench.USER)), Update.update("joinedTo", joinedTo), User.class);
    }

    @Test
    void aPhotoOfTheGuestStillWorksAfterSignIn () throws IOException {
        String photo = photo();
        bench.mongo.insert(new User().setCode("A1").setJoined(List.of(Bench.USER)));
        closed("A1");
        assertEquals(photo, photos.done("A1", photo).getId());
        Date later = Date.from(Instant.now().plusSeconds(3600));
        assertNotNull(photos.use("A1", photo, later));
        assertNull(photos.use("B1", photo, later));
        photos.delete("B1", List.of(photo));
        assertEquals(Photo.State.CHECKED, state(photo));
        photos.deleteUnused("A1");
        assertEquals(Photo.State.DELETED, state(photo));
    }
}
