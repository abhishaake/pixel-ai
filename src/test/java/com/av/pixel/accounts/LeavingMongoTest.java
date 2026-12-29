package com.av.pixel.accounts;

import com.av.pixel.accounts.Leaving.Table;
import com.av.pixel.accounts.SignInBench.Guest;
import com.av.pixel.accounts.SignInBench.Server;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.NotificationHistory;
import com.av.pixel.dao.PromptImage;
import com.av.pixel.dao.User;
import com.av.pixel.dto.NotificationDTO;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.jobs.Job;
import com.av.pixel.offers.Offer;
import com.av.pixel.offers.OfferBench;
import com.av.pixel.photos.Photo;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.util.ReflectionUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import static com.av.pixel.accounts.SignInBench.stops;
import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class LeavingMongoTest {

    private static final String EMAIL = "secret-anna@example.com";
    private static final String NAME = "Secretanna";
    private static final String WORDS = "SECRET-WORDS";

    private SignInBench bench;
    private Server server;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp () {
        bench = new SignInBench();
        server = bench.server;
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).addAppender(logs);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger("com.av.pixel")).detachAppender(logs);
        bench.close();
    }

    /** An account with something in every table, and somebody else who has the same. */
    private String full (String code) {
        bench.account(code, bench.person("p-" + code, Provider.APPLE, "x" + code + EMAIL), 40);
        bench.mongo.updateFirst(user(code), Update.update("firstName", NAME).set("lastName", NAME).set("phone", "secret-1").set("imageUrl", "secret-2")
                .set("consentVersion", 1).set("consentAt", new Date()).set("consentStopped", new Date()), User.class);
        things(code);
        return code;
    }

    private void things (String code) {
        for (Table table : Leaving.DELETED) {
            raw(table.name(), new Document(table.field(), code).append("text", WORDS));
        }
        for (String kept : Leaving.KEPT) {
            if (!kept.equals("user_credit")) {
                raw(kept, new Document("userCode", code));
            }
        }
        bench.mongo.insert(new Job().setId(code + ":a").setUserCode(code).setPhoneId("a").setStage(Job.Stage.ENDED).setOutcome(Job.Outcome.DONE)
                .setTitle(WORDS).setRequest(WORDS).setClips(Map.of("a", WORDS)).setPhotos(Map.of("photo", "ph-" + code)).setResultKey("user/" + code + "/v"));
        for (String photo : List.of("ph-", "free-")) {
            bench.mongo.insert(new Photo().setId(photo + code).setUserCode(code).setState(Photo.State.CHECKED).setKey("user/" + photo + code)
                    .setSmallKey("user/small-" + photo + code).setCreated(new Date()));
        }
    }

    private void raw (String table, Document row) {
        bench.mongo.getCollection(table).insertOne(row.append("deleted", false));
    }

    private static Query user (String code) {
        return Query.query(Criteria.where("code").is(code));
    }

    /** Tables with a row that has this text */
    private List<String> tablesWith (String text) {
        return bench.mongo.getCollectionNames().stream()
                .filter(name -> bench.mongo.getCollection(name).find().into(new ArrayList<>()).stream().anyMatch(row -> row.toJson().contains(text)))
                .sorted().toList();
    }

    private void pass (Duration time) {
        bench.money.clock.move(time);
        server.leaving.sweep();
    }

    private long critical () {
        return List.copyOf(logs.list).stream().filter(line -> line.getFormattedMessage().contains("[CRITICAL]")).count();
    }

    private void isGone (String code) {
        for (Table table : Leaving.DELETED) {
            assertEquals(0, bench.mongo.getCollection(table.name()).countDocuments(new Document(table.field(), code)), table.name());
        }
        Job job = bench.mongo.findById(code + ":a", Job.class);
        assertNotNull(job.getDeleted());
        assertNull(job.getResultKey());
        assertNull(job.getTitle());
        for (String file : List.of("user/" + code + "/v", "user/ph-" + code, "user/small-ph-" + code, "user/free-" + code)) {
            verify(bench.files, atLeastOnce()).delete(file);
        }
        verify(bench.oldItems, atLeastOnce()).deleteAll(code);
    }

    // ---- The first step

    @Test
    void theFirstStepClosesTheAccountForGood () {
        full("A1");
        String phone = server.tokens.registerToken("A1").getAccessToken(), tablet = server.tokens.registerToken("A1").getAccessToken();
        server.leaving.start("A1", null);
        User user = bench.user("A1");
        assertTrue(user.isDeleted());
        assertNotNull(user.getLeaving());
        for (Object gone : new Object[]{user.getAppleSubject(), user.getGoogleSubject(), user.getEmail(), user.getPhone(), user.getImageUrl(),
                user.getProvider(), user.getConsentVersion(), user.getConsentAt(), user.getConsentStopped()}) {
            assertNull(gone);
        }
        assertFalse(bench.isSignedIn(phone) || bench.isSignedIn(tablet));
        verify(bench.oldItems).hideAll("A1");
        verify(bench.apple, never()).exchange(any());
        assertTrue(tablesWith(EMAIL).isEmpty(), "the email is not even in left_identities: " + tablesWith(EMAIL));
        assertTrue(tablesWith("id-p-A1").isEmpty(), "and the identity only as a fingerprint");
    }

    @Test
    void aRepeatedRequestChangesNothing () throws Exception {
        full("A1");
        Callable<Object> delete = () -> {
            server.leaving.start("A1", null);
            return true;
        };
        // Either it is the first, or it finds the account closed
        atOnce(List.of(() -> quietly(delete), () -> quietly(delete), () -> quietly(delete)));
        Date leaving = bench.user("A1").getLeaving();
        bench.money.clock.move(Duration.ofMinutes(1));
        server.leaving.start("A1", null);
        assertEquals(leaving, bench.user("A1").getLeaving());
        assertThrows(AuthenticationException.class, () -> server.leaving.start("nobody", null));
    }

    private static Object quietly (Callable<Object> call) throws Exception {
        try {
            return call.call();
        } catch (AuthenticationException e) {
            return false;
        }
    }

    // ---- What goes and what stays

    @Test
    void everythingOfThePersonGoesAndNothingOfOthers () {
        full("A1");
        full("B1");
        List<String> before = tablesWith("\"B1\"");
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        isGone("A1");
        List<String> may = new ArrayList<>(Leaving.KEPT);
        may.addAll(List.of("users", "gen_jobs", "photos"));
        assertTrue(may.containsAll(tablesWith("\"A1\"")), "still in " + tablesWith("\"A1\""));
        for (String kept : Leaving.KEPT) {
            assertEquals(1, bench.mongo.getCollection(kept).countDocuments(new Document("userCode", "A1")), kept);
        }
        assertEquals(before, tablesWith("\"B1\""));
        assertNotNull(bench.mongo.findById("B1:a", Job.class).getTitle());
        assertEquals(Photo.State.CHECKED, bench.mongo.findById("free-B1", Photo.class).getState());
        bench.mongo.remove(user("B1"), User.class);

        assertEquals(List.of("users"), tablesWith(NAME), "until the last pass, which may still need it");
        pass(Duration.ofHours(1));
        pass(Duration.ofHours(24));
        assertTrue(tablesWith(NAME).isEmpty());
        assertNotNull(bench.user("A1").getLeft());
        assertNull(bench.user("A1").getSweepAt());
        assertEquals(0, critical());
    }

    @Test
    void theNameLeavesTheNotificationsOfOthers () {
        full("A1");
        bench.money.user("B1", 1);
        Generations liked = bench.mongo.insert(new Generations().setUserCode("B1").setImages(List.of(new PromptImage().setThumbnail("https://us.test/1.jpg"))));
        Generations mine = bench.mongo.insert(new Generations().setUserCode("A1"));
        raw("like_generation_map", new Document("generationId", liked.getId().toHexString()).append("userCode", "A1"));
        raw("like_generation_map", new Document("generationId", mine.getId().toHexString()).append("userCode", "B1"));
        raw("image_flags", new Document("genId", mine.getId().toHexString()).append("userCode", "B1"));
        List<String> texts = List.of(NAME + " liked https://us.test/1.jpg", "Ben liked https://us.test/1.jpg", NAME + " wrote https://us.test/2.jpg");
        for (String owner : List.of("B1", "C1")) {
            bench.mongo.insert(new NotificationHistory().setUserCode(owner).setNotifications(texts.stream().map(NotificationDTO::new).toList()));
        }
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        Map<String, List<String>> left = Map.of("B1", texts.subList(1, 3), "C1", texts);
        left.forEach((owner, expected) -> assertEquals(expected, bench.mongo.findOne(Query.query(Criteria.where("userCode").is(owner)), NotificationHistory.class)
                .getNotifications().stream().map(NotificationDTO::getContent).toList()));
        assertEquals(0, bench.mongo.getCollection("like_generation_map").countDocuments());
        assertEquals(0, bench.mongo.getCollection("image_flags").countDocuments());
    }

    @Test
    void theGuestsThatJoinedGoToo () {
        full("A1");
        Guest guest = bench.guest(50);
        things(guest.code());
        server.signIn("p-A1", guest.token());
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        isGone("A1");
        isGone(guest.code());
        assertTrue(bench.user(guest.code()).isDeleted());
        verify(bench.oldItems, atLeastOnce()).hideAll(guest.code());
        pass(Duration.ofHours(1));
        pass(Duration.ofHours(24));
        assertNotNull(bench.user(guest.code()).getLeft());
        assertNull(bench.user(guest.code()).getFirstName());
    }

    @Test
    void aGuestCanDeleteEverything () {
        Guest guest = bench.guest(50);
        things(guest.code());
        server.leaving.start(guest.code(), null);
        assertFalse(bench.isSignedIn(guest.token()));
        pass(Duration.ZERO);
        isGone(guest.code());
        assertTrue(bench.mongo.findAll(LeftIdentity.class).isEmpty());
    }

    // ---- When

    @Test
    void itLooksOftenInTheFirstHourAndOnceMoreADayLater () {
        full("A1");
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        verify(bench.oldItems, times(1)).deleteAll("A1");
        pass(Duration.ofMinutes(4));
        verify(bench.oldItems, times(1)).deleteAll("A1");
        for (int i = 0; i < 12; i++) {
            pass(Duration.ofMinutes(5));
        }
        verify(bench.oldItems, times(13)).deleteAll("A1");
        // Something that came in late
        lateRow("A1");
        pass(Duration.ofHours(23));
        verify(bench.oldItems, times(13)).deleteAll("A1");
        assertNull(bench.user("A1").getLeft());
        pass(Duration.ofHours(1));
        verify(bench.oldItems, times(14)).deleteAll("A1");
        assertEquals(0, bench.mongo.getCollection("notification_history").countDocuments(new Document("userCode", "A1")));
        assertNotNull(bench.user("A1").getLeft());
        pass(Duration.ofDays(2));
        verify(bench.oldItems, times(14)).deleteAll("A1");
    }

    private void lateRow (String code) {
        raw("notification_history", new Document("userCode", code));
    }

    @Test
    void whatIsStillMadeEndsFirst () {
        full("A1");
        bench.mongo.updateFirst(new Query(), Update.update("stage", Job.Stage.WAITING).set("active", true), Job.class);
        server.leaving.start("A1", null);
        pass(Duration.ofHours(2));
        assertNull(bench.mongo.findById("A1:a", Job.class).getDeleted());
        assertEquals(Photo.State.CHECKED, bench.mongo.findById("ph-A1", Photo.class).getState());
        assertEquals(Photo.State.DELETED, bench.mongo.findById("free-A1", Photo.class).getState());
        bench.mongo.updateFirst(new Query(), Update.update("stage", Job.Stage.ENDED).unset("active"), Job.class);
        pass(Duration.ofMinutes(6));
        isGone("A1");
    }

    @Test
    void onePartThatFailsDoesNotStopTheOthersAndIsReportedAfterADay () {
        full("A1");
        when(bench.oldItems.deleteAll(anyString())).thenThrow(new IllegalStateException("down"));
        doThrow(new IllegalStateException("down")).when(bench.oldItems).hideAll(anyString());
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        assertTrue(tablesWith(WORDS).isEmpty());
        pass(Duration.ofHours(23));
        assertEquals(0, critical());
        pass(Duration.ofHours(1));
        assertEquals(1, critical());
        pass(Duration.ofHours(5));
        assertNull(bench.user("A1").getLeft(), "it is not over");
        doReturn(true).when(bench.oldItems).deleteAll(anyString());
        doNothing().when(bench.oldItems).hideAll(anyString());
        pass(Duration.ofMinutes(6));
        assertNotNull(bench.user("A1").getLeft());
        assertTrue(logs.list.stream().noneMatch(line -> line.getFormattedMessage().contains(NAME) || line.getFormattedMessage().contains(EMAIL)));
    }

    // ---- The server stops, and two servers

    @Test
    void itCanStopAnywhereWhenItBegins () {
        int step = 0;
        int begun = 0;
        for (boolean isStopped = true; isStopped; ) {
            String code = full("A" + ++step);
            String token = server.tokens.registerToken(code).getAccessToken();
            Server weak = bench.new Server(step);
            stops(() -> weak.leaving.start(code, null));
            isStopped = weak.isStopped;
            if (bench.user(code).getLeaving() == null) {
                assertTrue(bench.isSignedIn(token), "nothing happened, so the app can ask again");
                server.leaving.start(code, null);
            } else {
                begun++;
                assertTrue(bench.user(code).isDeleted());
            }
            pass(Duration.ofMinutes(6));
            assertFalse(bench.isSignedIn(token), "stopped before step " + step);
            isGone(code);
            assertTrue(server.identities.hasLeft(bench.people.get("p-" + code)));
        }
        assertTrue(begun > 3 && step > begun, begun + " of " + step);
    }

    @Test
    void theSweepCanStopAnywhere () {
        int step = 0;
        for (boolean isStopped = true; isStopped; ) {
            String code = full("A" + ++step);
            Guest guest = bench.guest(5);
            things(guest.code());
            server.signIn("p-" + code, guest.token());
            server.leaving.start(code, null);
            Server weak = bench.new Server(step);
            stops(weak.leaving::sweep);
            isStopped = weak.isStopped;
            pass(Duration.ofMinutes(6));
            isGone(code);
            isGone(guest.code());
            pass(Duration.ofHours(1));
            pass(Duration.ofHours(24));
            assertNotNull(bench.user(code).getLeft(), "stopped before step " + step);
        }
        assertTrue(step > 40, "only " + step + " steps");
    }

    @Test
    void theLastPassCanStopAnywhere () {
        int step = 0;
        for (boolean isStopped = true; isStopped; ) {
            String code = full("A" + ++step);
            server.leaving.start(code, null);
            pass(Duration.ZERO);
            pass(Duration.ofHours(1));
            bench.money.clock.move(Duration.ofHours(24));
            lateRow(code);
            Server weak = bench.new Server(step);
            stops(weak.leaving::sweep);
            isStopped = weak.isStopped;
            pass(Duration.ofMinutes(6));
            assertNotNull(bench.user(code).getLeft(), "stopped before step " + step);
            assertNull(bench.user(code).getFirstName());
            assertEquals(0, bench.mongo.getCollection("notification_history").countDocuments(new Document("userCode", code)));
        }
        assertTrue(step > 20, "only " + step + " steps");
    }

    @Test
    void twoServersShareTheWork () throws Exception {
        for (int i = 0; i < 10; i++) {
            full("A" + i);
            server.leaving.start("A" + i, null);
        }
        Server other = bench.new Server(-1);
        atOnce(List.<Callable<Object>>of(() -> sweep(server), () -> sweep(other), () -> sweep(server)));
        for (int i = 0; i < 10; i++) {
            verify(bench.oldItems, times(1)).deleteAll("A" + i);
            isGone("A" + i);
        }
    }

    private static Object sweep (Server server) {
        server.leaving.sweep();
        return true;
    }

    // ---- Sign in with Apple

    @Test
    void appleIsToldUntilItWorks () {
        full("A1");
        when(bench.apple.exchange("code")).thenReturn("refresh");
        when(bench.apple.revoke("refresh")).thenReturn(false);
        server.leaving.start("A1", "code");
        assertEquals("refresh", bench.user("A1").getAppleRefresh());
        assertFalse(bench.user("A1").toString().contains("refresh"), "it must not get into a log");
        pass(Duration.ofHours(2));
        when(bench.apple.revoke("refresh")).thenReturn(true);
        pass(Duration.ofMinutes(6));
        assertNull(bench.user("A1").getAppleRefresh());
        verify(bench.apple, times(1)).exchange("code");
        pass(Duration.ofHours(24));
        verify(bench.apple, times(3)).revoke("refresh");
        assertNotNull(bench.user("A1").getLeft());
    }

    @Test
    void anAppleOutageDoesNotStopTheDeletion () {
        full("A1");
        when(bench.apple.exchange("code")).thenThrow(new IllegalStateException("down"));
        server.leaving.start("A1", "code");
        pass(Duration.ZERO);
        isGone("A1");
    }

    // ---- Special offers

    /** What is kept about somebody who left is the same as before there were offers, and enough to give no second one. */
    @Test
    void whoComesBackGetsNoNewOffer () {
        when(bench.content.livePacks()).thenReturn(OfferBench.packs());
        bench.mongo.save(OfferBench.settings().setOn(true));
        String anna = full("A1");
        bench.mongo.remove(new Query(), "offer_people");
        // The transactions that full() made have no kind, so they are no purchases
        assertNotNull(offer(server, anna));
        server.leaving.start(anna, null);
        pass(Duration.ZERO);
        assertEquals(0, bench.mongo.getCollection("offer_people").countDocuments());
        assertEquals(Set.of("_id", "at", "_class"), bench.mongo.getCollection("left_identities").find().first().keySet());

        String again = bench.user(server.signIn("p-A1", null).me());
        assertNull(offer(server, again), "the same Apple ID");
        server.leaving.start(again, null);
        pass(Duration.ZERO);
        Guest guest = bench.guest(0);
        assertNotNull(offer(server, guest.code()), "we do not know yet who it is");
        again = bench.user(server.signIn("p-A1", guest.token()).me());
        assertEquals(guest.code(), again, "the guest became the account");
        assertNull(server.offers.shown(server.codes.of(again)));
        bench.person("p-B1", Provider.APPLE, "b@example.com");
        assertNotNull(offer(server, bench.user(server.signIn("p-B1", null).me())), "somebody else");
        pass(Duration.ofDays(90));
        assertNotNull(offer(server, again));
    }

    private static Offer offer (Server server, String code) {
        server.offers.unfinished(code, OfferBench.BIG, 7200.0);
        server.offers.opened(code);
        return server.offers.shown(server.codes.of(code));
    }

    // ---- Every table

    /** We promised the friend credits. That holds, but nothing says any more who brought him. */
    @Test
    void theFriendOfSomebodyWhoLeftKeepsHisPlace () {
        full("A1");
        raw("friends", new Document("_id", "B1").append("userCode", "B1").append("inviter", "A1").append("state", "bought"));
        raw("friends", new Document("_id", "A1").append("userCode", "A1").append("inviter", "C1").append("state", "bought"));
        server.leaving.start("A1", null);
        pass(Duration.ZERO);
        assertEquals(List.of(new Document("_id", "B1").append("userCode", "B1").append("state", "bought").append("deleted", false)),
                bench.mongo.getCollection("friends").find().into(new ArrayList<>()));
    }

    /** Somebody who adds a table with user data has to say here whether it goes with the account. */
    @Test
    void everyTableWithAUserIsDecided () throws Exception {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(org.springframework.data.mongodb.core.mapping.Document.class));
        TreeSet<String> missing = new TreeSet<>();
        int found = 0;
        for (var bean : scan.findCandidateComponents("com.av.pixel")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            String table = AnnotatedElementUtils.findMergedAnnotation(type, org.springframework.data.mongodb.core.mapping.Document.class).collection();
            for (String field : List.of("userCode", "userId", "blockedUserCode")) {
                if (ReflectionUtils.findField(type, field) != null) {
                    found++;
                    if (!Leaving.DELETED.contains(new Table(table, field)) && !Leaving.DELETED_BY_PARTS.contains(table) && !Leaving.KEPT.contains(table)) {
                        missing.add(table + "." + field);
                    }
                }
            }
        }
        assertTrue(found > 12, "only " + found);
        assertTrue(missing.isEmpty(), "Neither deleted nor kept: " + missing);
    }
}
