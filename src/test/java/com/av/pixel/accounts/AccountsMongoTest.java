package com.av.pixel.accounts;

import com.av.pixel.auth.Interceptor;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentState;
import com.av.pixel.controller.v2.AdminController;
import com.av.pixel.controller.v2.CreditAdminController;
import com.av.pixel.controller.v2.MeController;
import com.av.pixel.controller.v2.PurchaseController;
import com.av.pixel.controller.v2.SessionController;
import com.av.pixel.credits.Gifts;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.UserToken;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.offers.Offer;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.ApplePurchases;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.service.impl.UserTokenServiceImpl;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** The addresses as the app calls them. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class AccountsMongoTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private MoneyBench bench;
    private MeView meView;
    private Consent consent;
    private StoppedUsers stopped;
    private UserTokenServiceImpl tokens;
    private final FreePictures freePictures = mock(FreePictures.class);
    private final Offers offers = mock(Offers.class);
    private final PhotoService photos = mock(PhotoService.class);
    private final ContentPublisher content = mock(ContentPublisher.class);
    private final ContentState switches = new ContentState();
    private final DefaultListableBeanFactory otherParts = new DefaultListableBeanFactory();
    private MockMvc web;

    private record Answer (int status, JsonNode body) {
        JsonNode data () {
            return body.path("data");
        }
    }

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        meView = new MeView(bench.users, bench.mongo, bench.wallet, new Codes(bench.mongo), freePictures, offers);
        tokens = new UserTokenServiceImpl(bench.repositories.getRepository(UserTokenRepository.class), bench.users, bench.mongo);
        consent = new Consent(bench.mongo, otherParts.getBeanProvider(PhotoService.class), content, 2);
        when(content.state()).thenReturn(switches);
        Gifts gifts = new Gifts(bench.mongo, bench.users, bench.userCredits, bench.history, bench.wallet, new Codes(bench.mongo));
        stopped = new StoppedUsers(bench.mongo, bench.users, new Codes(bench.mongo), new AdminLog(bench.mongo));
        web = MockMvcBuilders.standaloneSetup(
                        signedIn(new SessionController(guests(3, 5), tokens)),
                        new AdminController(tokens),
                        signedIn(new MeController(meView, otherParts.getBeanProvider(MeJob.class), consent, offers)),
                        signedIn(new PurchaseController(mock(ApplePurchases.class), meView, code -> null, offers)),
                        new CreditAdminController(gifts, new People(bench.users, meView, new Codes(bench.mongo), stopped), stopped))
                .setControllerAdvice(new ExceptionResolver()).build();
    }

    private Guests guests (int perIpv4, int total) {
        return new Guests(new SessionLimit(bench.mongo, perIpv4, List.of(2, 3, 4), total, bench.clock), new SequenceGeneratorService(bench.mongo),
                bench.users, tokens, meView);
    }

    private <T> T signedIn (T controller) {
        AspectJProxyFactory proxy = new AspectJProxyFactory(controller);
        proxy.setProxyTargetClass(true);
        proxy.addAspect(new Interceptor(tokens, bench.users));
        return proxy.getProxy();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    @Test
    void aGuestStartsWithNothingAndCanComeBack () throws Exception {
        Answer start = call(post("/api/v2/session").content("{}"));
        assertEquals(200, start.status());
        String storeId = MeView.storeId(bench.mongo.findAll(User.class).getFirst().getCode());
        assertEquals(JSON.readTree("""
                {"credits":0,"held":0,"freePictures":0,"who":"new","consent":0,"guest":true,"storeId":"%s"}""".formatted(storeId)), start.data().get("me"));
        String token = start.data().get("token").asText();
        assertTrue(token.length() >= 40);
        assertEquals(start.data().get("me"), call(get("/api/v2/me").header("token", token)).data());

        assertEquals(true, bench.mongo.findAll(User.class).getFirst().getGuest());
        assertEquals(0, bench.mongo.findAll(UserCredit.class).getFirst().getAvailable());
        assertNull(bench.mongo.findAll(UserToken.class).getFirst().getAccessToken());
    }

    @Test
    void nobodyElseGetsAnAnswer () throws Exception {
        bench.user("P1", 100);
        for (MockHttpServletRequestBuilder request : List.of(get("/api/v2/me?code=P1"), delete("/api/v2/me/consent?code=P1"),
                put("/api/v2/me/consent?code=P1").content("{\"version\":2}"), get("/api/v2/me").header("token", "wrong"))) {
            assertEquals(401, call(request).status());
        }
        assertNull(bench.mongo.findAll(User.class).getFirst().getConsentVersion());
    }

    @Test
    void peopleOfTheOldAppsUseTheSameAddress () throws Exception {
        String token = token(bench.user("P1", 705));
        bench.wallet.hold("P1", "P1:a", 240);
        Answer me = call(get("/api/v2/me").header("token", token));
        assertEquals(List.of(465, 240), List.of(me.data().get("credits").asInt(), me.data().get("held").asInt()));
        assertFalse(me.data().get("guest").asBoolean());
    }

    @Test
    void saysWhoSomebodyIs () {
        bench.user("P1", 500);
        bench.mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.AD_CREDIT).setStatus(OrderStatusEnum.SUCCESS));
        bench.mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.GIFT).setStatus(OrderStatusEnum.SUCCESS));
        bench.mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.ERROR));
        bench.mongo.insert(new Transactions().setUserCode("P2").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.SUCCESS));
        bench.wallet.hold("P1", "P1:a", 10);
        bench.wallet.giveBack("P1", "P1:a", 10);
        assertEquals("new", meView.of("P1").who());
        bench.wallet.hold("P1", "P1:b", 10);
        bench.wallet.take("P1", "P1:b");
        assertEquals("unpaid", meView.of("P1").who());
        bench.mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.SUCCESS));
        assertEquals("paid", meView.of("P1").who());
    }

    /** Guests keep their own rows after they joined an account. */
    @Test
    void whatAJoinedGuestDidCountsForTheAccount () {
        for (String code : List.of("P1", "G1", "G2")) {
            bench.user(code, 5);
        }
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("P1")), Update.update("joined", List.of("G1", "G2")), User.class);
        assertEquals("new", meView.of("P1").who());
        bench.wallet.hold("G1", "G1:a", 5);
        bench.wallet.take("G1", "G1:a");
        assertEquals("unpaid", meView.of("P1").who());
        bench.mongo.insert(new Transactions().setUserCode("G2").setOrderType(OrderTypeEnum.PURCHASE_CREDIT).setStatus(OrderStatusEnum.SUCCESS));
        assertEquals("paid", meView.of("P1").who());
    }

    /** Apple's part of the app silently drops what is no UUID, and Apple keeps it for ever. */
    @Test
    void theStoreIdNeverChanges () {
        assertEquals("6f0969c7-6f22-352c-87b1-8329d759774b", MeView.storeId("P1"));
        assertNotEquals(MeView.storeId("P1"), MeView.storeId("P2"));
        when(freePictures.left("P1")).thenReturn(1);
        bench.user("P1", 5);
        assertEquals(MeView.storeId("P1"), meView.of("P1").storeId());
        assertEquals(1, meView.of("P1").freePictures());
        assertEquals(MeView.storeId("P1"), meView.of("P1").with("a job").storeId());
    }

    @Test
    void onlyAnOpeningCanGiveAnOffer () throws Exception {
        String token = token(bench.user("P1", 5));
        when(offers.shown(List.of("P1"))).thenReturn(new Offer("a1", "cheap", "normal", 1050, 1_000, 5, true, null));
        for (String other : List.of("", "?opened=", "?opened=false", "?opened=1")) {
            assertEquals(200, call(get("/api/v2/me" + other).header("token", token)).status());
        }
        verify(offers, never()).opened(any());
        Answer me = call(get("/api/v2/me?opened=true").header("token", token));
        verify(offers).opened("P1");
        assertEquals(JSON.readTree("{\"id\":\"a1\",\"productId\":\"cheap\",\"instead\":\"normal\",\"credits\":1050,\"until\":1000,\"left\":5,\"seen\":true}"),
                me.data().get("offer"));
        assertEquals(401, call(get("/api/v2/me?opened=true")).status());
    }

    @Test
    void anOfferThatFailsDoesNotStopTheAnswer () throws Exception {
        String token = token(bench.user("P1", 5));
        doThrow(new IllegalStateException("down")).when(offers).opened(any());
        when(offers.shown(any())).thenThrow(new IllegalStateException("down"));
        Answer me = call(get("/api/v2/me?opened=true").header("token", token));
        assertEquals(List.of(200, 5), List.of(me.status(), me.data().get("credits").asInt()));
        assertFalse(me.data().has("offer"));
    }

    @Test
    void theCardWasSeenOrClosed () throws Exception {
        String token = token(bench.user("P1", 5));
        Answer me = call(post("/api/v2/me/offer").header("token", token).content("{\"id\":\"a1\",\"seen\":true}"));
        assertEquals(List.of(200, 5), List.of(me.status(), me.data().get("credits").asInt()));
        verify(offers).seen("P1", "a1", true, false);
        call(post("/api/v2/me/offer").header("token", token).content("{\"id\":\"a1\",\"seen\":false,\"hidden\":true,\"more\":1}"));
        verify(offers).seen("P1", "a1", false, true);
        assertEquals(400, call(post("/api/v2/me/offer").header("token", token).content("{\"seen\":\"maybe\"}")).status());
        assertEquals(400, call(post("/api/v2/me/offer").header("token", token).content("nonsense")).status());
        assertEquals(401, call(post("/api/v2/me/offer").content("{}")).status());
        verify(offers, times(2)).seen(any(), any(), anyBoolean(), anyBoolean());
    }

    @Test
    void aPurchaseThatWasNotFinished () throws Exception {
        String token = token(bench.user("P1", 5));
        String path = "/api/v2/purchases/unfinished";
        for (String body : List.of("{\"productId\":\"p\",\"ago\":7}", "{\"productId\":\"p\"}", "{}", "{\"ago\":-99999999999999999999999}")) {
            Answer answer = call(post(path).header("token", token).content(body));
            assertEquals(200, answer.status(), body);
            assertTrue(answer.data().isEmpty(), body);
        }
        verify(offers).unfinished("P1", "p", 7.0);
        verify(offers).unfinished("P1", "p", null);
        verify(offers).unfinished("P1", null, null);
        for (String body : List.of("{\"productId\":\"p\",\"ago\":\"long\"}", "nonsense", "")) {
            assertEquals(400, call(post(path).header("token", token).content(body)).status(), body);
        }
        assertEquals(401, call(post(path).content("{\"productId\":\"p\"}")).status());
        verify(offers, times(4)).unfinished(any(), any(), any());
    }

    @Test
    void theJobComesFromTheJobPart () throws Exception {
        String token = token(bench.user("P1", 1));
        assertFalse(call(get("/api/v2/me").header("token", token)).data().has("job"));
        otherParts.registerSingleton("meJob", (MeJob) code -> code.equals("P1") ? Map.of("id", "a") : null);
        assertEquals("a", call(get("/api/v2/me").header("token", token)).data().at("/job/id").asText());
        assertFalse(call(get("/api/v2/me").header("token", token(bench.user("P2", 1)))).data().has("job"));
    }

    @Test
    void theConsentIsForTheTextOfToday () throws Exception {
        String token = token(bench.user("P1", 1));
        assertEquals("consent", code(() -> consent.require("P1")));

        Answer old = call(put("/api/v2/me/consent").header("token", token).content("{\"version\":1}"));
        assertEquals(403, old.status());
        assertEquals(JSON.readTree("{\"code\":\"consent\",\"version\":2}"), old.data());
        assertEquals("form", call(put("/api/v2/me/consent").header("token", token).content("{}")).data().get("code").asText());
        assertEquals("consent", code(() -> consent.require("P1")));

        assertEquals(2, call(put("/api/v2/me/consent").header("token", token).content("{\"version\":2}")).data().get("consent").asInt());
        assertDoesNotThrow(() -> consent.require("P1"));
        User agreed = bench.users.findByCodeAndDeletedFalse("P1");
        assertNotNull(agreed.getConsentAt());
        call(put("/api/v2/me/consent").header("token", token).content("{\"version\":2}"));
        assertEquals(agreed.getConsentAt(), bench.users.findByCodeAndDeletedFalse("P1").getConsentAt());

        bench.mongo.updateFirst(new Query(), Update.update("consentVersion", 1), User.class);
        assertEquals("consent", code(() -> consent.require("P1")));
    }

    @Test
    void takingTheConsentBackDeletesUnusedPhotos () throws Exception {
        String token = token(bench.user("P1", 1));
        consent.give("P1", 2);
        otherParts.registerSingleton("photos", photos);
        assertEquals(0, call(delete("/api/v2/me/consent").header("token", token)).data().get("consent").asInt());
        verify(photos).deleteUnused("P1");
        assertEquals("consent", code(() -> consent.require("P1")));

        // Also taken back when the photos cannot be deleted right now. The app then asks again.
        consent.give("P1", 2);
        doThrow(new IllegalStateException()).when(photos).deleteUnused("P1");
        assertEquals(500, call(delete("/api/v2/me/consent").header("token", token)).status());
        assertEquals("consent", code(() -> consent.require("P1")));
    }

    /** The switch counts at once, and nothing is written as if somebody had agreed. */
    @Test
    void withTheSheetSwitchedOffNobodyIsAskedExceptWhoSaidStop () throws Exception {
        String token = token(bench.user("P1", 1));
        assertFalse(consent.has("P1"));
        switches.setOffConsent(true);
        assertDoesNotThrow(() -> consent.require("P1"));
        User skipped = bench.users.findByCodeAndDeletedFalse("P1");
        assertNull(skipped.getConsentVersion());
        assertNull(skipped.getConsentAt());
        assertNull(skipped.getConsentStopped());
        JsonNode me = call(get("/api/v2/me").header("token", token)).data();
        assertEquals("0 false", me.get("consent").asInt() + " " + me.has("stopped"));
        assertFalse(consent.has("P2"), "there is nobody with this code");
        switches.setOffConsent(false);
        assertEquals("consent", code(() -> consent.require("P1")));

        // Whoever agreed to an older text need not be asked either
        switches.setOffConsent(true);
        bench.mongo.updateFirst(new Query(), Update.update("consentVersion", 1), User.class);
        assertTrue(consent.has("P1"));
        bench.mongo.updateFirst(new Query(), Update.update("deleted", true), User.class);
        assertFalse(consent.has("P1"));
    }

    @Test
    void whoSaidStopIsAskedAgainWhateverTheSwitchSays () throws Exception {
        String token = token(bench.user("P1", 1));
        consent.give("P1", 2);
        for (boolean isOff : List.of(false, true)) {
            switches.setOffConsent(isOff);
            JsonNode stop = call(delete("/api/v2/me/consent").header("token", token)).data();
            assertEquals("0 true", stop.get("consent").asInt() + " " + stop.get("stopped").asBoolean());
            assertEquals(stop, call(get("/api/v2/me").header("token", token)).data());
            assertEquals("consent", code(() -> consent.require("P1")));
            User stopped = bench.users.findByCodeAndDeletedFalse("P1");
            assertNotNull(stopped.getConsentStopped());
            assertNull(stopped.getConsentAt());

            JsonNode again = call(put("/api/v2/me/consent").header("token", token).content("{\"version\":2}")).data();
            assertEquals("2 false", again.get("consent").asInt() + " " + again.has("stopped"));
            assertNull(bench.users.findByCodeAndDeletedFalse("P1").getConsentStopped());
            assertTrue(consent.has("P1"));
        }
        // Also somebody who was never asked can say it
        String other = token(bench.user("P2", 1));
        assertTrue(consent.has("P2"));
        call(delete("/api/v2/me/consent").header("token", other));
        assertFalse(consent.has("P2"));
        assertTrue(consent.has("P1"));
    }

    @Test
    void oneAddressCannotMakeEndlessGuests () throws Exception {
        for (int i = 0; i < 3; i++) {
            assertEquals(200, startFrom("203.0.113.9", "1.1.1." + i).status());
        }
        Answer refused = startFrom("203.0.113.9", "1.1.1.9");
        assertEquals(429, refused.status());
        assertEquals("tries", refused.data().get("code").asText());
        assertTrue(refused.body().get("displayMessage").asText().endsWith("in an hour."), "the app puts its own sentence behind it");
        assertEquals(3, bench.mongo.findAll(User.class).size());

        bench.clock.move(Duration.ofHours(1));
        assertEquals(200, startFrom("203.0.113.9").status());
    }

    /** Somebody at home often owns a /56, a company a /48. */
    @Test
    void neighbouringIpv6NetworksCountTogetherToo () throws Exception {
        assertEquals(List.of(200, 200, 429), List.of(startFrom("2001:db8:1:201::1").status(), startFrom("2001:db8:1:201::2").status(),
                startFrom("2001:db8:1:201::3").status()));
        assertEquals(List.of(200, 429), List.of(startFrom("2001:db8:1:202::1").status(), startFrom("2001:db8:1:203::1").status()));
        assertEquals(List.of(200, 429), List.of(startFrom("2001:db8:1:301::1").status(), startFrom("2001:db8:1:401::1").status()));
        assertEquals(200, startFrom("2001:db8:2:201::1").status());
    }

    @Test
    void manyGuestsAreReportedButNobodyIsRefused () throws Exception {
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger log = (Logger) LoggerFactory.getLogger(SessionLimit.class);
        log.addAppender(lines);
        try {
            for (int i = 0; i < 8; i++) {
                assertEquals(200, startFrom("203.0.113." + i).status());
            }
        } finally {
            log.detachAppender(lines);
        }
        assertEquals(List.of("[CRITICAL] More than 5 new guests in one hour"), lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    /** A guest cannot sign in again, so a session that is used must not end after a year. */
    @Test
    void aSessionThatIsUsedGoesOn () throws Exception {
        String token = token(bench.user("P1", 1));
        long year = validity();
        setValidity(year - Duration.ofHours(23).toMillis());
        call(get("/api/v2/me").header("token", token));
        assertEquals(year - Duration.ofHours(23).toMillis(), validity(), "written at most once a day");

        setValidity(System.currentTimeMillis() + 60_000);
        assertEquals(200, call(get("/api/v2/me").header("token", token)).status());
        assertTrue(validity() >= year);

        setValidity(System.currentTimeMillis() - 1);
        assertEquals(401, call(get("/api/v2/me").header("token", token)).status());
    }

    private long validity () {
        return bench.mongo.findAll(UserToken.class).getFirst().getValidity();
    }

    private void setValidity (long validity) {
        bench.mongo.updateFirst(new Query(), Update.update("validity", validity), UserToken.class);
    }

    @Test
    void signingEverybodyOutLeavesGuestsAlone () throws Exception {
        String guest = startFrom("203.0.113.9").data().get("token").asText();
        String first = token(bench.user("S1", 1)), second = token("S1");
        assertEquals(2, call(post("/api/v2/admin/sign-out-everyone")).data().asInt());
        assertEquals(List.of(401, 401, 200), statuses(first, second, guest));
        assertEquals(1, call(post("/api/v2/admin/sign-out-everyone?guests=true")).data().asInt());
        assertEquals(List.of(401), statuses(guest));
    }

    /** Used in an emergency, so one odd old record must not stop it halfway. */
    @Test
    void aSessionWithoutAUserEndsToo () throws Exception {
        bench.mongo.insert(new UserToken().setAccessToken("old").setAuthToken("google"));
        String token = token(bench.user("S1", 1));
        assertEquals(2, call(post("/api/v2/admin/sign-out-everyone?guests=true")).data().asInt());
        assertEquals(List.of(401), statuses(token));
        assertTrue(bench.mongo.findAll(UserToken.class).stream().allMatch(session -> session.isExpired() && session.getAuthToken() == null));
    }

    private List<Integer> statuses (String... tokens) throws Exception {
        List<Integer> statuses = new ArrayList<>();
        for (String token : tokens) {
            statuses.add(call(get("/api/v2/me").header("token", token)).status());
        }
        return statuses;
    }

    @Test
    void twoServersCountTogether () throws Exception {
        SessionLimit one = new SessionLimit(bench.mongo, 20, List.of(1, 1, 1), 1000, bench.clock), two = new SessionLimit(bench.mongo, 20, List.of(1, 1, 1), 1000, bench.clock);
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            SessionLimit server = i % 2 == 0 ? one : two;
            calls.add(() -> {
                try {
                    server.count("203.0.113.9");
                    return true;
                } catch (Refusal e) {
                    return false;
                }
            });
        }
        assertEquals(20, atOnce(calls).stream().filter(Boolean::booleanValue).count());
        // The address itself is not kept
        assertTrue(bench.mongo.findAll(SessionCount.class).stream().noneMatch(count -> count.getId().contains("203.0.113")));
    }

    @Test
    void weCanGiveCredits () throws Exception {
        bench.user("P1", 10);
        Answer given = call(post("/api/v2/admin/users/P1/credits").content("{\"id\":\"a\",\"credits\":50,\"reason\":\"sorry\"}"));
        assertEquals(60, given.data().get("credits").asInt());
    }

    @Test
    void whomWeGiveCreditsTo () throws Exception {
        bench.user("P1", 10);
        JsonNode person = call(get("/api/v2/admin/users/P1")).data();
        List<String> names = new ArrayList<>();
        person.fieldNames().forEachRemaining(names::add);
        assertEquals("[code, credits, guest, held, since, stopped, who]", names.stream().sorted().toList().toString(), "no name and no email");
        assertEquals("P1 10 0", person.get("code").asText() + " " + person.get("credits").asInt() + " " + person.get("held").asInt());
        assertEquals(404, call(get("/api/v2/admin/users/P999")).status());
    }

    @Test
    void whoIsStoppedCannotMakeAnythingNew () throws Exception {
        bench.user("P1", 10);
        bench.user("P2", 10);
        assertDoesNotThrow(() -> stopped.require("P1"));
        Answer stop = call(post("/api/v2/admin/users/P1/stop?on=true&reason=  photos of others "));
        assertEquals("200 photos of others", stop.status() + " " + stop.data().at("/stopped/reason").asText());
        Refusal refusal = assertThrows(Refusal.class, () -> stopped.require("P1"));
        assertEquals("403 {code=stopped} You can't make new things with this account. Write to us if you think this is a mistake.",
                refusal.getStatus().value() + " " + refusal.getData() + " " + refusal.getMessage());
        assertDoesNotThrow(() -> stopped.require("P2"));
        assertEquals("photos of others", call(get("/api/v2/admin/users/P1")).data().at("/stopped/reason").asText());

        Answer free = call(post("/api/v2/admin/users/P1/stop?on=false"));
        assertTrue(free.data().path("stopped").isNull() || free.data().path("stopped").isMissingNode());
        assertDoesNotThrow(() -> stopped.require("P1"));
        call(post("/api/v2/admin/users/P1/stop?on=false"));
        // As the page does it, so that the reason is in no log of addresses
        Answer quiet = call(post("/api/v2/admin/users/P2/stop?on=true").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" spam \"}"));
        assertEquals("200 spam", quiet.status() + " " + quiet.data().at("/stopped/reason").asText());
        assertEquals(400, call(post("/api/v2/admin/users/P2/stop?on=true").contentType(MediaType.APPLICATION_JSON).content("{}")).status());
        assertEquals(List.of("stop user P1: photos of others", "allow user P1", "stop user P2: spam"),
                bench.mongo.findAll(AdminLogEntry.class).stream().map(line -> line.getAction() + " " + line.getDetail()).toList());
    }

    @Test
    void stoppingNeedsAReasonAndSomebodyWhoIsThere () throws Exception {
        bench.user("P1", 10);
        for (String query : List.of("on=true", "on=true&reason= ", "on=true&reason=" + "a".repeat(201), "")) {
            assertEquals(400, call(post("/api/v2/admin/users/P1/stop?" + query)).status(), query);
        }
        assertEquals(404, call(post("/api/v2/admin/users/P999/stop?on=true&reason=a")).status());
        assertDoesNotThrow(() -> stopped.require("P1"));
        assertEquals(List.of(), bench.mongo.findAll(AdminLogEntry.class));
    }

    /** Signing in does not make somebody free, and neither the code of the guest nor the one of the account is a way around it. */
    @Test
    void aGuestStaysStoppedAfterSigningIn () {
        for (String code : List.of("P1", "G1", "G2")) {
            bench.user(code, 5);
        }
        stopped.change("G1", true, "a");
        assertDoesNotThrow(() -> stopped.require("P1"));
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is("P1")), Update.update("joined", List.of("G1", "G2")), User.class);
        bench.mongo.updateMulti(Query.query(Criteria.where("code").in("G1", "G2")), Update.update("joinedTo", "P1"), User.class);
        for (String code : List.of("P1", "G1", "G2")) {
            assertEquals("stopped", code(() -> stopped.require(code)));
        }
        stopped.change("P1", false, null);
        for (String code : List.of("P1", "G1", "G2")) {
            assertDoesNotThrow(() -> stopped.require(code));
        }
    }

    private Answer startFrom (String... forwarded) throws Exception {
        // The last one is what the proxy saw
        List<String> entries = new ArrayList<>(List.of(forwarded));
        entries.add(entries.removeFirst());
        return call(post("/api/v2/session").header("X-Forwarded-For", String.join(", ", entries)));
    }

    private String token (String userCode) {
        return tokens.registerToken(userCode).getAccessToken();
    }

    private static String code (Runnable action) {
        return (String) assertThrows(Refusal.class, action::run).getData().get("code");
    }

    private Answer call (MockHttpServletRequestBuilder request) throws Exception {
        var response = web.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString()));
    }
}
