package com.av.pixel.photos;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.accounts.Codes;
import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.User;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.Job;
import com.av.pixel.photos.Photo.State;
import com.av.pixel.photos.PhotoService.Start;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Clips;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class PhotoServiceImplMongoTest {

    private static final String JPEG = "image/jpeg";
    private static final String MP4 = "video/mp4";
    private static final PhotoFindings FINE = new PhotoFindings(Verdict.FINE, List.of(new Face(25, 35, 0.3)));
    private static final PhotoFindings UNKNOWN = new PhotoFindings(Verdict.UNKNOWN, List.of());

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private final Memory files = new Memory();
    private final Answers safety = new Answers();
    private final Time clock = new Time();
    private final Wallet wallet = mock(Wallet.class);
    private PhotoServiceImpl photos;
    private byte[] picture;

    /** Files in memory. It can fail like a network, and it checks that a name is on a record before its file exists. */
    private class Memory implements PrivateFiles {
        final Map<String, byte[]> all = new ConcurrentHashMap<>();
        final Map<String, String> types = new ConcurrentHashMap<>();
        volatile boolean down;
        volatile Runnable beforePut = () -> {
        };
        volatile Runnable beforeGet = () -> {
        };

        @Override
        public void put (String key, byte[] body, String type) {
            beforePut.run();
            fail();
            assertTrue(mongo.findAll(Photo.class).stream().anyMatch(photo -> key.equals(photo.getKey()) || key.equals(photo.getSmallKey())), "first the record, then the file");
            all.put(key, body);
            types.put(key, type);
        }

        @Override
        public byte[] get (String key) {
            beforeGet.run();
            fail();
            return all.get(key);
        }

        @Override
        public void delete (String key) {
            fail();
            all.remove(key);
        }

        @Override
        public String link (String key, Duration lasts) {
            return key;
        }

        @Override
        public String forEngine (String key, String type, Duration lasts) {
            return key;
        }

        @Override
        public Upload upload (String key, String type, int bytes, Duration lasts) {
            return new Upload(key, Map.of("Content-Type", type));
        }

        private void fail () {
            if (down) {
                throw new IllegalStateException("storage is down");
            }
        }
    }

    private static class Answers implements SafetyCheck {
        volatile PhotoFindings findings = FINE;
        volatile int unknownFirst;
        final AtomicInteger looks = new AtomicInteger();
        volatile Verdict people = Verdict.FINE;
        final AtomicInteger asked = new AtomicInteger();

        @Override
        public PhotoFindings photo (byte[] jpeg) {
            return looks.incrementAndGet() <= unknownFirst ? UNKNOWN : findings;
        }

        @Override
        public Verdict picture (byte[] jpeg, boolean strict) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Verdict people (byte[] jpeg) {
            asked.incrementAndGet();
            return people;
        }

        @Override
        public Verdict words (String words) {
            throw new UnsupportedOperationException();
        }
    }

    private static class Time extends Clock {
        volatile Instant now = Instant.parse("2027-01-10T08:00:00Z");

        void pass (Duration time) {
            now = now.plus(time);
        }

        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant () {
            return now;
        }
    }

    @BeforeEach
    void setUp () throws IOException {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        photos = server(new ImageReader(new Ffmpeg()), safety, 20_000);
        photos.createIndexes();
        when(wallet.balance(any())).thenReturn(new Balance(0, 0));
        picture = picture(900, 600);
    }

    private PhotoServiceImpl server (ImageReader images, SafetyCheck safety, int perDay) {
        Patience.Pause pause = millis -> clock.pass(Duration.ofMillis(millis));
        ClipCheck clips = new ClipCheck(new Ffmpeg(), safety, 20, new Patience(clock, pause));
        return new PhotoServiceImpl(mongo, files, images, clips, safety, wallet, new Codes(mongo), perDay, clock, pause);
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    private static byte[] picture (int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        return out.toByteArray();
    }

    /** What the phone does. */
    private String send (String user, byte[] body) {
        Start start = photos.start(user, body.length, JPEG);
        files.all.put(start.upload().url(), body);
        return start.id();
    }

    private String sendAndCheck (String user) {
        String id = send(user, picture);
        photos.done(user, id);
        return id;
    }

    private Photo record (String id) {
        return mongo.findById(id, Photo.class);
    }

    private Date in (Duration time) {
        return Date.from(clock.now.plus(time));
    }

    private static void assertRefused (String expected, Runnable work) {
        Refusal refusal = assertThrows(Refusal.class, work::run);
        Object reason = refusal.getData().get("reason");
        assertEquals(expected, refusal.getStatus().value() + " " + refusal.getData().get("code") + (reason == null ? "" : " " + reason));
    }

    @Test
    void keepsOnlyTheCleanCopy () {
        Start start = photos.start("anna", picture.length, JPEG);
        assertEquals(600, start.seconds());
        Photo sending = record(start.id());
        assertEquals(State.SENDING, sending.getState());
        assertTrue(sending.getRawKey().matches("user/up/[0-9a-f]{32}") && sending.getKey().matches("user/ph/[0-9a-f]{32}\\.jpg") && sending.getSmallKey().matches("user/ph/[0-9a-f]{32}\\.jpg"));
        assertNull(photos.use("anna", start.id(), in(Duration.ofHours(1))), "not checked yet");

        files.all.put(start.upload().url(), picture);
        Photo photo = photos.done("anna", start.id());
        assertEquals("CHECKED 900x600", photo.getState() + " " + photo.getWidth() + "x" + photo.getHeight());
        assertEquals(FINE, record(start.id()).getFindings());
        assertEquals(Set.of(photo.getKey(), photo.getSmallKey()), files.all.keySet());
        assertEquals(in(Duration.ofHours(24)), photo.getKeepUntil());

        assertEquals(photo, photos.done("anna", start.id()), "safe to repeat");
        assertEquals(1, safety.looks.get(), "and it is paid once");
    }

    @Test
    void onlyTheOwnerCanUseAPhoto () {
        String id = sendAndCheck("anna");
        assertRefused("422 photo unreadable", () -> photos.done("ben", id));
        assertNull(photos.use("ben", id, in(Duration.ofHours(1))));
        assertNotNull(photos.use("anna", id, in(Duration.ofHours(1))));
        assertNull(photos.use("anna", "no-such-photo", in(Duration.ofHours(1))));
    }

    @Test
    void refusesWithAReasonAndSaysTheSameAgain () throws IOException {
        String broken = send("anna", "<html>this is no photo and never was</html>".getBytes());
        String small = send("anna", picture(900, 479));
        String unsafe = send("anna", picture);
        for (int i = 0; i < 2; i++) {
            assertRefused("422 photo unreadable", () -> photos.done("anna", broken));
            assertRefused("422 photo small", () -> photos.done("anna", small));
            safety.findings = new PhotoFindings(Verdict.REFUSED, List.of());
            assertRefused("422 photo unsafe", () -> photos.done("anna", unsafe));
        }
        assertEquals(1, safety.looks.get());
        assertEquals(Set.of(), files.all.keySet(), "nothing is kept of a refused photo");
        assertNull(photos.use("anna", unsafe, in(Duration.ofHours(1))));
    }

    @Test
    void aPhotoThatDidNotArriveCanBeSentAgain () {
        Start start = photos.start("anna", picture.length, JPEG);
        assertRefused("422 photo unreadable", () -> photos.done("anna", start.id()));
        files.all.put(start.upload().url(), picture);
        assertEquals(State.CHECKED, photos.done("anna", start.id()).getState());
    }

    @Test
    void anUnknownAnswerIsNeverStored () {
        String id = send("anna", picture);
        safety.unknownFirst = Integer.MAX_VALUE;
        Instant before = clock.now;
        assertRefused("503 later", () -> photos.done("anna", id));
        long waited = Duration.between(before, clock.now).toSeconds();
        assertTrue(waited >= 5 && waited <= 10, "waited " + waited);
        assertEquals(State.SENDING, record(id).getState());
        assertNull(record(id).getFindings());

        safety.looks.set(0);
        safety.unknownFirst = 2;
        assertEquals(State.CHECKED, photos.done("anna", id).getState());
        assertEquals(3, safety.looks.get());
    }

    @Test
    void aFailingStorageMeansLater () {
        String id = send("anna", picture);
        files.down = true;
        assertRefused("503 later", () -> photos.done("anna", id));
        files.beforePut = () -> files.down = true;
        files.down = false;
        assertRefused("503 later", () -> photos.done("anna", id));
        files.beforePut = () -> {
        };
        files.down = false;
        assertEquals(State.CHECKED, photos.done("anna", id).getState());
    }

    @Test
    void refusesWhatCannotBeAPhoto () {
        for (String type : new String[]{"image/gif", "text/html", "", null}) {
            assertRefused("400 form", () -> photos.start("anna", 1000, type));
        }
        for (int bytes : new int[]{0, -1, 15_000_001, Integer.MAX_VALUE}) {
            assertRefused("400 form", () -> photos.start("anna", bytes, JPEG));
        }
        assertEquals(0, mongo.findAll(Photo.class).size());
    }

    /** Somebody who tries many photos is never sent away: the oldest ones that nobody used make room. */
    @Test
    void onlyTheTenNewestUnusedPhotosStay () throws Exception {
        String used = sendAndCheck("anna");
        assertNotNull(photos.use("anna", used, in(Duration.ofHours(30))));
        String others = sendAndCheck("ben");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            clock.pass(Duration.ofSeconds(1));
            ids.add(sendAndCheck("anna"));
        }
        assertEquals(List.of(State.DELETED, State.DELETED, State.DELETED), ids.subList(0, 3).stream().map(id -> record(id).getState()).toList());
        assertTrue(ids.subList(3, 13).stream().allMatch(id -> record(id).getState() == State.CHECKED));
        assertEquals(State.CHECKED, record(used).getState(), "a job uses it");
        assertEquals(State.CHECKED, record(others).getState());
        assertEquals(2 * 12, files.all.size(), "their files went too");

        List<Callable<Start>> many = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            many.add(() -> photos.start("anna", 1000, JPEG));
        }
        assertEquals(8, run(many), "also when many come at once");
        assertEquals(10, mongo.findAll(Photo.class).stream().filter(photo -> photo.getUserCode().equals("anna") && photo.getState() != State.DELETED
                && !photo.getId().equals(used)).count());
    }

    /** @return how many were not refused */
    private static int run (List<Callable<Start>> calls) throws InterruptedException {
        int fine = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            for (Future<Start> call : pool.invokeAll(calls)) {
                try {
                    call.get();
                    fine++;
                } catch (java.util.concurrent.ExecutionException e) {
                    assertEquals(Refusal.class, e.getCause().getClass(), String.valueOf(e.getCause()));
                }
            }
        }
        return fine;
    }

    @Test
    void fiftyADayAreTheMost () {
        for (int i = 0; i < 50; i++) {
            assertNotNull(photos.start("anna", 1000, JPEG).id());
        }
        photos.deleteAll("anna");
        photos.clean();
        assertRefused("429 tries", () -> photos.start("anna", 1000, JPEG));
        assertEquals(50, mongo.findAll(Photo.class).size(), "a refused one leaves nothing");
        photos.start("ben", 1000, JPEG);
        clock.pass(Duration.ofHours(15));
        assertRefused("429 tries", () -> photos.start("anna", 1000, JPEG));
        clock.pass(Duration.ofHours(1));
        photos.start("anna", 1000, JPEG);
    }

    @Test
    void fifteenADayForAGuestWithoutCredits () {
        mongo.insert(new User().setCode("guest").setGuest(true));
        mongo.insert(new User().setCode("anna"));
        for (int i = 0; i < 15; i++) {
            photos.start("guest", 1000, JPEG);
            photos.start("anna", 1000, JPEG);
        }
        assertRefused("429 tries", () -> photos.start("guest", 1000, JPEG));
        photos.start("anna", 1000, JPEG);
        // All credits are in the item that runs
        when(wallet.balance("guest")).thenReturn(new Balance(0, 200));
        photos.start("guest", 1000, JPEG);
        when(wallet.balance("guest")).thenReturn(new Balance(10, 0));
        photos.start("guest", 1000, JPEG);
    }

    @Test
    void whenTheDayIsFullOnlyGuestsWithoutCreditsWait () {
        mongo.insert(new User().setCode("guest").setGuest(true));
        mongo.insert(new User().setCode("rich").setGuest(true));
        when(wallet.balance("rich")).thenReturn(new Balance(10, 0));
        photos = server(new ImageReader(new Ffmpeg()), safety, 5);
        Logger logger = (Logger) LoggerFactory.getLogger(PhotoServiceImpl.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            List<Integer> said = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                sendAndCheck("guest");
                said.add(logs.list.size());
            }
            assertEquals(List.of(0, 0, 0, 1, 2), said, "at 80 and at 100 percent");
            assertTrue(logs.list.stream().allMatch(event -> event.getFormattedMessage().startsWith("[CRITICAL]")));
            String waits = send("guest", picture);
            assertRefused("503 later", () -> photos.done("guest", waits));
            assertEquals(5, safety.looks.get(), "nothing was paid");
            sendAndCheck("rich");
            sendAndCheck("anna");
            assertEquals(2, logs.list.size());
            clock.pass(Duration.ofHours(16));
            sendAndCheck("guest");
        } finally {
            logger.detachAppender(logs);
        }
    }

    @Test
    void unusedPhotosGoAfterADayAndUsedOnesWhenTheJobSays () {
        String unused = sendAndCheck("anna");
        String used = sendAndCheck("anna");
        String sent = send("anna", picture);
        Photo inJob = photos.use("anna", used, in(Duration.ofHours(30)));
        assertEquals(in(Duration.ofHours(30)), inJob.getKeepUntil());
        assertEquals(in(Duration.ofHours(30)), photos.use("anna", used, in(Duration.ofHours(1))).getKeepUntil(), "never shorter");

        clock.pass(Duration.ofMinutes(61));
        photos.clean();
        assertEquals(State.DELETED, record(sent).getState(), "sent but never finished");
        assertEquals(4, files.all.size());
        clock.pass(Duration.ofHours(23));
        photos.clean();
        assertEquals(State.DELETED, record(unused).getState());
        assertEquals(Set.of(inJob.getKey(), inJob.getSmallKey()), files.all.keySet());
        assertNull(photos.use("anna", unused, in(Duration.ofHours(99))));
        assertNull(record(unused).getFindings(), "what was found out about the faces goes too");

        clock.pass(Duration.ofHours(6));
        assertNull(photos.use("anna", used, in(Duration.ofHours(99))), "too late, also before the cleaner came");
        photos.clean();
        assertEquals(Set.of(), files.all.keySet());
        clock.pass(Duration.ofDays(2));
        photos.clean();
        assertEquals(0, mongo.findAll(Photo.class).size());
    }

    @Test
    void whatCouldNotBeDeletedIsTriedAgain () {
        sendAndCheck("anna");
        sendAndCheck("anna");
        files.down = true;
        photos.deleteAll("anna");
        clock.pass(Duration.ofHours(3));
        photos.clean();
        assertEquals(4, files.all.size());
        assertTrue(mongo.findAll(Photo.class).stream().allMatch(photo -> photo.getState() == State.DELETED && photo.getKey() != null), "the names are still known");
        files.down = false;
        photos.clean();
        assertEquals(0, files.all.size());
    }

    /** The link still works for some minutes, so a phone could send the same file again. */
    @Test
    void aPhotoSentAgainToAnOldLinkGoesToo () {
        for (boolean deleted : new boolean[]{false, true}) {
            Start start = photos.start("anna", picture.length, JPEG);
            files.all.put(start.upload().url(), picture);
            photos.done("anna", start.id());
            if (deleted) {
                photos.deleteUnused("anna");
                photos.clean();
            }
            files.all.put(start.upload().url(), picture);
            clock.pass(Duration.ofHours(2));
            photos.clean();
            assertFalse(files.all.containsKey(start.upload().url()), "deleted: " + deleted);
            assertNull(record(start.id()).getRawKey());
        }
    }

    @Test
    void withdrawingDeletesAllPhotosExceptThoseOfTheRunningJob () {
        String unused = sendAndCheck("anna");
        String usedBefore = sendAndCheck("anna");
        String running = sendAndCheck("anna");
        String other = sendAndCheck("ben");
        for (String id : List.of(usedBefore, running)) {
            photos.use("anna", id, in(Duration.ofMinutes(5)));
        }
        mongo.insert(new Job().setId("anna:1").setUserCode("anna").setStage(Job.Stage.ENDED).setPhotos(Map.of("photo", usedBefore)));
        mongo.insert(new Job().setId("anna:2").setUserCode("anna").setStage(Job.Stage.WAITING).setActive(true).setPhotos(Map.of("photo", running)));
        photos.deleteUnused("anna");
        assertEquals(List.of(State.DELETED, State.DELETED, State.CHECKED, State.CHECKED),
                Stream.of(unused, usedBefore, running, other).map(id -> record(id).getState()).toList());
        assertEquals(4, files.all.size());
        photos.deleteAll("anna");
        Photo left = record(other);
        assertEquals(Set.of(left.getKey(), left.getSmallKey()), files.all.keySet());
    }

    @Test
    void deletesSinglePhotosOfTheirOwner () {
        String one = sendAndCheck("anna");
        String two = sendAndCheck("anna");
        photos.use("anna", one, in(Duration.ofHours(30)));
        photos.delete("ben", List.of(one, two));
        assertEquals(4, files.all.size());
        photos.delete("anna", List.of(one));
        assertEquals(List.of(State.DELETED, State.CHECKED), List.of(record(one).getState(), record(two).getState()));
        assertEquals(2, files.all.size());
    }

    /** The answer is slow, the phone asks again, and that request comes to another server. */
    @Test
    void twoServersCheckTheSamePhoto () {
        String id = send("anna", picture);
        PhotoServiceImpl other = server(new ImageReader(new Ffmpeg()), new Answers(), 20_000);
        files.beforePut = () -> {
            files.beforePut = () -> {
            };
            assertEquals(State.CHECKED, other.done("anna", id).getState());
        };
        Photo photo = photos.done("anna", id);
        assertEquals(State.CHECKED, photo.getState());
        assertEquals(Set.of(photo.getKey(), photo.getSmallKey()), files.all.keySet(), "a good photo keeps its files");
    }

    @Test
    void theOtherServerWasFasterAndDeletedWhatThePhoneSent () {
        String id = send("anna", picture);
        PhotoServiceImpl other = server(new ImageReader(new Ffmpeg()), new Answers(), 20_000);
        files.beforeGet = () -> {
            files.beforeGet = () -> {
            };
            other.done("anna", id);
        };
        assertEquals(State.CHECKED, photos.done("anna", id).getState());
        assertEquals(2, files.all.size());
    }

    /** Otherwise the phone would be told that it did not arrive, and send it again. */
    @Test
    void theOtherServerWasFasterAndRefusedIt () {
        String id = send("anna", picture);
        Answers refuses = new Answers();
        refuses.findings = new PhotoFindings(Verdict.REFUSED, List.of());
        PhotoServiceImpl other = server(new ImageReader(new Ffmpeg()), refuses, 20_000);
        files.beforeGet = () -> {
            files.beforeGet = () -> {
            };
            assertRefused("422 photo unsafe", () -> other.done("anna", id));
        };
        assertRefused("422 photo unsafe", () -> photos.done("anna", id));
    }

    /** Two answers about one photo: then it cannot be used, whoever comes first. */
    @Test
    void aRefusalOfOneServerWins () {
        for (boolean refusedLast : new boolean[]{true, false}) {
            String id = send("anna", picture);
            Answers refuses = new Answers();
            refuses.findings = new PhotoFindings(Verdict.REFUSED, List.of());
            Answers slow = new Answers() {
                @Override
                public PhotoFindings photo (byte[] jpeg) {
                    // The other one is done while we still look
                    PhotoServiceImpl other = server(new ImageReader(new Ffmpeg()), refusedLast ? new Answers() : refuses, 20_000);
                    if (refusedLast) {
                        other.done("anna", id);
                        return refuses.findings;
                    }
                    assertRefused("422 photo unsafe", () -> other.done("anna", id));
                    return FINE;
                }
            };
            assertRefused("422 photo unsafe", () -> server(new ImageReader(new Ffmpeg()), slow, 20_000).done("anna", id));
            assertEquals(State.DELETED, record(id).getState());
            assertNull(photos.use("anna", id, in(Duration.ofHours(1))));
            assertEquals(Set.of(), files.all.keySet());
            assertRefused("422 photo unsafe", () -> photos.done("anna", id));
        }
    }

    /** Otherwise a few photos that take long keep everybody else waiting. */
    @Test
    void oneCheckAtATimeForEachUser () throws Exception {
        AtomicInteger now = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        PhotoServiceImpl slow = server(new ImageReader(new Ffmpeg()), new Answers() {
            @Override
            public PhotoFindings photo (byte[] jpeg) {
                most.accumulateAndGet(now.incrementAndGet(), Math::max);
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                now.decrementAndGet();
                return FINE;
            }
        }, 20_000);
        List<Callable<Photo>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String id = send("anna", picture);
            calls.add(() -> slow.done("anna", id));
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (Future<Photo> call : pool.invokeAll(calls)) {
                assertEquals(State.CHECKED, call.get().getState(), "the others wait for their turn");
            }
        }
        assertEquals(1, most.get());
    }

    @Test
    void aPhotoDeletedDuringItsCheckLeavesNothing () {
        String id = send("anna", picture);
        files.beforePut = () -> {
            files.beforePut = () -> {
            };
            photos.deleteAll("anna");
        };
        assertRefused("422 photo unreadable", () -> photos.done("anna", id));
        assertEquals(Set.of(), files.all.keySet());
        assertEquals(State.DELETED, record(id).getState());
    }

    @Test
    void theSamePhotoIsCheckedOnce () throws Exception {
        String id = send("anna", picture);
        List<Callable<Photo>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> photos.done("anna", id));
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (Future<Photo> call : pool.invokeAll(calls)) {
                assertEquals(State.CHECKED, call.get().getState());
            }
        }
        assertEquals(1, safety.looks.get());
    }

    @Test
    void namesSayNothingAboutTheUser () {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            Photo photo = record(photos.start("anna", 1000, JPEG).id());
            for (String name : List.of(photo.getId(), photo.getRawKey(), photo.getKey(), photo.getSmallKey())) {
                assertTrue(names.add(name));
                assertFalse(name.contains("anna"));
            }
            assertFalse(photo.getKey().contains(photo.getId()));
        }
    }

    private byte[] clip (int seconds) throws Exception {
        return Clips.video(folder, seconds, "0", "-s", "360x640", "-preset", "ultrafast");
    }

    private String sendClip (String user, byte[] body) {
        Start start = photos.start(user, body.length, MP4);
        files.all.put(start.upload().url(), body);
        return start.id();
    }

    @Test
    void keepsACleanClipAndASmallPicture () throws Exception {
        byte[] body = clip(3);
        Start start = photos.start("anna", body.length, MP4);
        assertEquals(MP4, start.upload().headers().get("Content-Type"));
        Photo sending = record(start.id());
        assertTrue(sending.getKey().matches("user/ph/[0-9a-f]{32}\\.mp4") && sending.getSmallKey().matches("user/ph/[0-9a-f]{32}\\.jpg"));
        files.all.put(start.upload().url(), body);
        Photo clip = photos.done("anna", start.id());
        assertEquals("clip CHECKED 360x640", clip.getKind() + " " + clip.getState() + " " + clip.getWidth() + "x" + clip.getHeight());
        assertEquals(3000, clip.getMillis(), 100);
        assertEquals(clip, record(clip.getId()));
        assertEquals(new PhotoFindings(Verdict.FINE, List.of()), clip.getFindings(), "nothing about the faces is kept");
        assertEquals(Set.of(clip.getKey(), clip.getSmallKey()), files.all.keySet());
        assertEquals(Set.of("clip", "image/jpeg", MP4), Set.of(clip.getKind(), files.types.get(clip.getSmallKey()), files.types.get(clip.getKey())));
        int looks = safety.looks.get();
        assertEquals(clip, photos.done("anna", clip.getId()), "safe to repeat");
        assertEquals(looks, safety.looks.get(), "and it is paid once");

        clock.pass(Duration.ofHours(25));
        photos.clean();
        assertEquals(Set.of(), files.all.keySet(), "gone after a day");
        assertNull(record(clip.getId()).getMillis());
    }

    @Test
    void aClipGoesWithItsJobAndWithTheAccount () throws Exception {
        byte[] body = clip(3);
        String one = sendClip("anna", body);
        photos.done("anna", one);
        photos.use("anna", one, in(Duration.ofHours(30)));
        photos.delete("anna", List.of(one));
        assertEquals(Set.of(), files.all.keySet());
        String two = sendClip("anna", body);
        photos.done("anna", two);
        photos.deleteAll("anna");
        assertEquals(Set.of(), files.all.keySet());
    }

    @Test
    void refusesAClipWithItsReasonAndSaysTheSameAgain () throws Exception {
        String broken = sendClip("anna", "this is no video and never was one".getBytes());
        String tooShort = sendClip("anna", clip(2));
        String nobody = sendClip("anna", clip(3));
        String known = sendClip("anna", clip(3));
        for (int i = 0; i < 2; i++) {
            assertRefused("422 photo unreadable", () -> photos.done("anna", broken));
            assertRefused("422 photo short", () -> photos.done("anna", tooShort));
            safety.findings = new PhotoFindings(Verdict.FINE, List.of());
            assertRefused("422 photo nobody", () -> photos.done("anna", nobody));
            safety.findings = FINE;
            safety.people = Verdict.REFUSED;
            assertRefused("422 photo known", () -> photos.done("anna", known));
        }
        assertEquals(6, safety.looks.get(), "each was looked at once");
        assertEquals("This video is too short. It needs at least 3 seconds.", assertThrows(Refusal.class, () -> photos.done("anna", tooShort)).getMessage());
        assertEquals(Set.of(), files.all.keySet());
        assertNull(photos.use("anna", nobody, in(Duration.ofHours(1))));
    }

    @Test
    void withoutACheckerAClipWaitsAndNothingIsStored () throws Exception {
        String id = sendClip("anna", clip(3));
        safety.unknownFirst = Integer.MAX_VALUE;
        assertRefused("503 later", () -> photos.done("anna", id));
        assertEquals(State.SENDING, record(id).getState());
        assertEquals(1, files.all.size(), "only what the phone sent");
        safety.unknownFirst = 0;
        assertEquals(State.CHECKED, photos.done("anna", id).getState());
    }

    /** Each try takes the only place for clips and costs money. */
    @Test
    void aClipThatNeverGetsAnAnswerIsRefusedInTheEnd () throws Exception {
        String id = sendClip("anna", clip(3));
        safety.unknownFirst = Integer.MAX_VALUE;
        for (int i = 0; i < PhotoServiceImpl.MOST_TRIES; i++) {
            assertRefused("503 later", () -> photos.done("anna", id));
        }
        int looks = safety.looks.get();
        for (int i = 0; i < 2; i++) {
            assertRefused("422 photo unreadable", () -> photos.done("anna", id));
        }
        assertEquals(looks, safety.looks.get(), "nothing more was paid");
        assertEquals(Set.of(), files.all.keySet());
    }

    @Test
    void waitingForAPlaceIsNoTry () throws Exception {
        ClipCheck clips = mock(ClipCheck.class);
        photos = new PhotoServiceImpl(mongo, files, new ImageReader(new Ffmpeg()), clips, safety, wallet, new Codes(mongo), 20_000, clock, millis -> { });
        String id = sendClip("anna", new byte[100]);
        when(clips.look(any())).thenThrow(new Busy(false));
        for (int i = 0; i < 10; i++) {
            assertRefused("503 later", () -> photos.done("anna", id));
        }
        assertEquals(State.SENDING + " 0", record(id).getState() + " " + record(id).getTries());
    }

    /** What tests cost is limited in money, see EffectTests. */
    @Test
    void theTestsOfTheAdminPageAreNotCounted () {
        for (int i = 0; i < 60; i++) {
            photos.start(EffectTests.USER, 1000, i < 20 ? MP4 : JPEG);
        }
    }

    @Test
    void tenClipsADayAndThreeForAGuestWithoutCredits () {
        mongo.insert(new User().setCode("guest").setGuest(true));
        for (int i = 0; i < 10; i++) {
            photos.start("anna", 1000, MP4);
        }
        Refusal refusal = assertThrows(Refusal.class, () -> photos.start("anna", 1000, MP4));
        assertEquals("tries You added many videos today. Please try again tomorrow.", refusal.getData().get("code") + " " + refusal.getMessage());
        for (int i = 0; i < 40; i++) {
            photos.start("anna", 1000, JPEG);
        }
        assertRefused("429 tries", () -> photos.start("anna", 1000, JPEG));
        assertEquals(50, mongo.findAll(Photo.class).size(), "a clip counts as one photo");
        for (int i = 0; i < 3; i++) {
            photos.start("guest", 1000, MP4);
        }
        assertRefused("429 tries", () -> photos.start("guest", 1000, MP4));
        photos.start("guest", 1000, JPEG);
        assertRefused("400 form", () -> photos.start("ben", 15_000_001, MP4));
        assertRefused("400 form", () -> photos.start("ben", 1000, "video/quicktime"));
    }

    @Test
    void aClipCountsAsTenChecksOfTheDay () throws Exception {
        mongo.insert(new User().setCode("guest").setGuest(true));
        photos = server(new ImageReader(new Ffmpeg()), safety, 10);
        Logger logger = (Logger) LoggerFactory.getLogger(PhotoServiceImpl.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            photos.done("guest", sendClip("guest", clip(3)));
            assertEquals(2, logs.list.size(), "80 and 100 percent were passed at once");
            String waits = send("guest", picture);
            assertRefused("503 later", () -> photos.done("guest", waits));
            assertEquals(2, logs.list.size());
        } finally {
            logger.detachAppender(logs);
        }
    }

    /** It takes long, and other people wait with their photos. */
    @Test
    void aClipDoesNotTakeTheRoomOfPhotos () throws Exception {
        byte[] body = clip(3);
        String clip = sendClip("anna", body);
        List<State> meanwhile = new ArrayList<>();
        files.beforePut = () -> {
            files.beforePut = () -> {
            };
            for (int i = 0; i < 7; i++) {
                meanwhile.add(record(sendAndCheck("user" + i)).getState());
            }
        };
        photos.done("anna", clip);
        assertEquals(7, meanwhile.stream().filter(State.CHECKED::equals).count());
    }

    @Test
    void wellKnownPeopleArePaidOnce () {
        Photo one = photos.done("anna", send("anna", picture));
        safety.people = Verdict.UNKNOWN;
        assertEquals(Verdict.UNKNOWN, photos.people(one));
        assertNull(record(one.getId()).getKnown(), "no answer is not kept");
        safety.people = Verdict.REFUSED;
        assertEquals(Verdict.REFUSED, photos.people(one));
        safety.people = Verdict.FINE;
        assertEquals(Verdict.REFUSED, photos.people(record(one.getId())));
        assertEquals(2, safety.asked.get());
        Photo two = photos.done("anna", send("anna", picture));
        assertEquals(List.of(Verdict.FINE, Verdict.FINE), List.of(photos.people(two), photos.people(record(two.getId()))));
        assertEquals(3, safety.asked.get());
        photos.deleteAll("anna");
        assertNull(record(two.getId()).getKnown());
    }
}
