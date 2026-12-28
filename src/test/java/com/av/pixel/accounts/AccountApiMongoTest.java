package com.av.pixel.accounts;

import com.av.pixel.accounts.CreditList.Page;
import com.av.pixel.accounts.CreditList.Row;
import com.av.pixel.accounts.Leaving.Table;
import com.av.pixel.accounts.SignInBench.Guest;
import com.av.pixel.accounts.SignInBench.Server;
import com.av.pixel.auth.Interceptor;
import com.av.pixel.auth.LoginCodeLimiter;
import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.controller.v2.AccountController;
import com.av.pixel.controller.v2.SessionController;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.helper.UserHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.repository.LoginCodeRepository;
import com.av.pixel.request.SignInRequest;
import com.av.pixel.service.NotificationService;
import com.av.pixel.service.impl.UserServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.FindIterable;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The addresses as the app calls them. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class AccountApiMongoTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SignInBench bench;
    private Server server;
    private CreditList list;
    private AccountView view;
    private MockMvc web;

    private record Answer (int status, JsonNode body) {
        JsonNode data () {
            return body.path("data");
        }
    }

    @BeforeEach
    void setUp () {
        bench = new SignInBench();
        server = bench.server;
        list = new CreditList(bench.mongo, server.codes);
        view = new AccountView(server.users);
        web = MockMvcBuilders.standaloneSetup(signedIn(new AccountController(server.signIn, view, list, server.leaving)),
                signedIn(new SessionController(server.guests, server.tokens))).setControllerAdvice(new ExceptionResolver()).build();
    }

    private <T> T signedIn (T controller) {
        AspectJProxyFactory proxy = new AspectJProxyFactory(controller);
        proxy.setProxyTargetClass(true);
        proxy.addAspect(new Interceptor(server.tokens, server.users));
        return proxy.getProxy();
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private Answer call (MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse answer = web.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        return new Answer(answer.getStatus(), JSON.readTree(answer.getContentAsString(StandardCharsets.UTF_8)));
    }

    private static MockHttpServletRequestBuilder signIn (String person) {
        return post("/api/v2/account/sign-in").content("{\"provider\":\"APPLE\",\"idToken\":\"" + person + "\",\"nonce\":\"n\",\"firstName\":\"Anna\"}");
    }

    @Test
    void signInJoinAndDelete () throws Exception {
        bench.account("A1", bench.person("anna", Provider.APPLE, "anna@example.com"), 5);
        Guest guest = bench.guest(50);
        Answer in = call(signIn("anna").header("token", guest.token()));
        assertEquals(200, in.status());
        assertTrue(in.data().get("joined").asBoolean());
        assertEquals(55, in.data().at("/me/credits").asInt());
        String token = in.data().get("token").asText();
        assertEquals(JSON.readTree("{\"name\":\"Anna\",\"email\":\"a•••@example.com\",\"provider\":\"APPLE\",\"guest\":false}"),
                call(get("/api/v2/account").header("token", token)).data());

        for (String content : List.of("{}", "{\"confirm\":false}")) {
            Answer unsure = call(post("/api/v2/account/delete").header("token", token).content(content));
            assertEquals(List.of(400, "form"), List.of(unsure.status(), unsure.data().get("code").asText()));
        }
        assertTrue(server.codes.isOpen("A1"));
        Answer deleted = call(post("/api/v2/account/delete").header("token", token).content("{\"confirm\":true,\"appleCode\":\"c\"}"));
        assertEquals(200, deleted.status());
        assertTrue(deleted.data().isObject() && !deleted.data().isEmpty(), "the app takes an answer without data for a broken one");
        verify(bench.apple).exchange("c");
        assertEquals(401, call(get("/api/v2/account").header("token", token)).status());
        assertEquals(401, call(post("/api/v2/account/delete").header("token", token).content("{\"confirm\":true}")).status());
        assertEquals(0, call(signIn("anna")).data().at("/me/credits").asInt());
    }

    @Test
    void anEndedGuestIsIgnoredAndEveryNoHasItsCode () throws Exception {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 5);
        assertEquals(List.of(200, 200), List.of(call(signIn("anna")).status(), call(signIn("anna").header("token", "wrong")).status()));
        Guest guest = bench.guest(1);
        bench.mongo.insert(new Job().setId("j").setUserCode(guest.code()).setActive(true));
        Answer running = call(signIn("anna").header("token", guest.token()));
        assertEquals(List.of(409, "running", "Something is still being made. You can sign in when it's finished."),
                List.of(running.status(), running.data().get("code").asText(), running.body().get("displayMessage").asText()));
        Answer form = call(post("/api/v2/account/sign-in").content("{}"));
        assertEquals(List.of(400, "form"), List.of(form.status(), form.data().get("code").asText()));
    }

    @Test
    void aWrongProofAndAnOutageAreNotTheSame () {
        IdentityVerifier verifier = mock(IdentityVerifier.class);
        SignIn signIn = new SignIn(verifier, server.identities, server.guests, server.join, server.users, bench.mongo, server.credits, server.tokens,
                server.meView, bench.otherParts.getBeanProvider(MeJob.class));
        bench.person("anna", Provider.APPLE, null);
        for (var no : List.of(List.of(HttpStatus.FORBIDDEN, "403 proof"), List.of(HttpStatus.SERVICE_UNAVAILABLE, "503 later"))) {
            when(verifier.verifyApple(any(), eq("n"))).thenAnswer(call -> {
                throw new Error((HttpStatus) no.getFirst(), "text");
            });
            Refusal refusal = assertThrows(Refusal.class, () -> signIn.signIn(bench.request("anna"), null));
            assertEquals(no.getLast(), refusal.getStatus().value() + " " + refusal.getData().get("code"));
        }
        assertTrue(bench.mongo.findAll(User.class).isEmpty());
    }

    @Test
    void signingOutEndsOnlyThisSession () throws Exception {
        bench.money.user("A1", 1);
        String phone = server.tokens.registerToken("A1").getAccessToken(), tablet = server.tokens.registerToken("A1").getAccessToken();
        Answer out = call(delete("/api/v2/session").header("token", phone));
        assertEquals(200, out.status());
        assertFalse(out.data().isEmpty());
        assertEquals(List.of(false, true), List.of(bench.isSignedIn(phone), bench.isSignedIn(tablet)));
        assertEquals(401, call(delete("/api/v2/session").header("token", phone)).status());
        assertEquals(401, call(delete("/api/v2/session")).status());
    }

    @Test
    void theAccountShowsLittle () {
        Guest guest = bench.guest(0);
        assertEquals(new AccountView.Account(null, null, null, true), view.of(guest.code()));
        bench.money.users.save(new User().setCode("O1").setFirstName("Creator").setGoogleSubject("g").setEmail("b@example.com"));
        assertEquals(new AccountView.Account(null, "b•••@example.com", Provider.GOOGLE, false), view.of("O1"));
        bench.money.users.save(new User().setCode("O2").setFirstName("Ben").setLastName("Smith").setAppleSubject("a"));
        assertEquals(new AccountView.Account("Ben Smith", null, Provider.APPLE, false), view.of("O2"));
        for (String odd : new String[]{null, "", "no-at", "@example.com"}) {
            assertNull(AccountView.hidden(odd));
        }
        assertEquals("\uD83D\uDE00•••@x.com", AccountView.hidden("\uD83D\uDE00a@x.com"));
    }

    // ---- What came in and went out

    private ObjectId row (String user, OrderTypeEnum type, int credits, long at, String order) {
        Transactions row = new Transactions().setUserCode(user).setOrderType(type).setStatus(OrderStatusEnum.SUCCESS).setCreditsInvolved(credits).setOrderId(order);
        row.setCreated(new Date(at));
        return bench.mongo.insert(row).getId();
    }

    @Test
    void theListSaysWhatHappened () throws Exception {
        bench.account("A1", bench.person("anna", Provider.APPLE, null), 0);
        Guest guest = bench.guest(0);
        row(guest.code(), OrderTypeEnum.GIFT, 7, 1000, null);
        row("A1", OrderTypeEnum.PURCHASE_CREDIT, 500, 2000, "order");
        row("A1", OrderTypeEnum.AD_CREDIT, 5, 3000, null);
        row("A1", OrderTypeEnum.VIDEO_JOB, 200, 4000, "A1:a");
        row("A1", OrderTypeEnum.IMAGE_GENERATION, 10, 5000, "old");
        row("A1", OrderTypeEnum.PRIVACY_UNLOCK, 3, 6000, null);
        row("B1", OrderTypeEnum.GIFT, 9, 7000, null);
        row("A1", OrderTypeEnum.GIFT, 0, 7000, null);
        ObjectId failed = row("A1", OrderTypeEnum.PURCHASE_CREDIT, 900, 6500, null);
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(failed)), Update.update("status", OrderStatusEnum.ERROR), Transactions.class);
        bench.mongo.insert(new Job().setId("A1:a").setUserCode("A1").setTitle("Beach dance"));
        String token = server.signIn("anna", guest.token()).token();
        Page page = list.page("A1", null);
        List<Row> old = page.rows().stream().filter(row -> row.at() <= 7000).toList();
        assertEquals(List.of(new Row(6000, -3, "made", null), new Row(5000, -10, "made", null), new Row(4000, -200, "made", "Beach dance"),
                new Row(3000, 5, "ad", null), new Row(2000, 500, "purchase", null), new Row(1000, 7, "gift", null)), old);
        assertEquals(old.size(), page.rows().size(), "the join is no row of its own");
        assertNull(page.next());
        JsonNode json = call(get("/api/v2/account/credits").header("token", token)).data();
        assertFalse(json.has("next"));
        assertEquals(JSON.readTree("{\"at\":6000,\"credits\":-3,\"what\":\"made\"}"), json.at("/rows/0"));
    }

    @Test
    void pagesLoseNothingAndRepeatNothing () throws Exception {
        bench.money.user("A1", 0);
        String token = server.tokens.registerToken("A1").getAccessToken();
        // Many in the same millisecond, so only the id tells them apart
        for (int i = 1; i <= 75; i++) {
            row("A1", OrderTypeEnum.GIFT, i, 1000 + i / 20, null);
        }
        List<Integer> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String next = null;
        do {
            JsonNode page = call(get("/api/v2/account/credits" + (next == null ? "" : "?before=" + next)).header("token", token)).data();
            page.get("rows").forEach(row -> seen.add(row.get("credits").asInt()));
            sizes.add(page.get("rows").size());
            next = page.has("next") ? page.get("next").asText() : null;
        } while (next != null);
        assertEquals(List.of(30, 30, 15), sizes);
        assertEquals(75, seen.stream().distinct().count());
        assertEquals(seen.stream().sorted(Comparator.reverseOrder()).toList(), seen);
    }

    @Test
    void aFullLastPageHasNoNext () {
        for (int i = 0; i < CreditList.PAGE; i++) {
            row("A1", OrderTypeEnum.GIFT, 1, i, null);
        }
        assertNull(list.page("A1", null).next());
    }

    @Test
    void aPlaceInTheListThatWeDidNotGiveIsRefused () throws Exception {
        bench.money.user("A1", 0);
        String token = server.tokens.registerToken("A1").getAccessToken();
        for (String cursor : List.of("", "x", "***", text("1:2"), text("99999999999999999999:" + "a".repeat(24)), text("{$gt:1}:" + "a".repeat(24)))) {
            Answer no = call(get("/api/v2/account/credits").param("before", cursor).header("token", token));
            assertEquals(List.of(400, "form"), List.of(no.status(), no.data().path("code").asText()), cursor);
        }
    }

    private static String text (String cursor) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(cursor.getBytes(StandardCharsets.UTF_8));
    }

    // ---- The old apps

    private UserServiceImpl old (IdentityVerifier verifier) {
        UserHelper helper = mock(UserHelper.class);
        when(helper.getEncodedPassword()).thenReturn("x");
        when(verifier.verifyGoogleAccessToken(any())).thenAnswer(call -> bench.people.get(call.<String>getArgument(0)));
        return new UserServiceImpl(server.users, mock(LoginCodeRepository.class), helper, new SequenceGeneratorService(bench.mongo), server.credits,
                server.tokens, mock(NotificationService.class), verifier, server.identities, mock(LoginCodeLimiter.class));
    }

    private static SignInRequest oldRequest (String person) {
        SignInRequest request = new SignInRequest();
        request.setAuthToken(person);
        return request;
    }

    @Test
    void theOldAppSignsStrangersOutToo () {
        UserServiceImpl old = old(mock(IdentityVerifier.class));
        bench.money.users.save(new User().setCode("A1").setEmail("anna@example.com"));
        String stranger = server.tokens.registerToken("A1").getAccessToken();
        bench.person("anna", Provider.GOOGLE, "anna@example.com");
        String anna = old.signIn(oldRequest("anna")).getUserToken().getAccessToken();
        assertEquals("A1", server.tokens.getUserFromToken(anna).getCode());
        assertFalse(bench.isSignedIn(stranger));
        old.signIn(oldRequest("anna"));
        assertTrue(bench.isSignedIn(anna));

        bench.person("ben", Provider.GOOGLE, "anna@example.com");
        assertEquals(403, assertThrows(Error.class, () -> old.signIn(oldRequest("ben"))).getHttpStatus().value());
    }

    @Test
    void firstCreditsComeOnlyOnce () {
        UserServiceImpl old = old(mock(IdentityVerifier.class));
        bench.person("anna", Provider.GOOGLE, "anna@example.com");
        String first = server.tokens.getUserFromToken(old.signIn(oldRequest("anna")).getUserToken().getAccessToken()).getCode();
        assertEquals(MoneyBench.FIRST, bench.credits(first));
        server.leaving.start(first, null);
        String second = server.tokens.getUserFromToken(old.signIn(oldRequest("anna")).getUserToken().getAccessToken()).getCode();
        assertNotEquals(first, second);
        assertEquals(0, bench.credits(second));
        assertTrue(bench.user(second).getNoGift());
    }

    @Test
    void theDatabaseHasItsIndexes () {
        assertTrue(index(User.class, "sweepAt_1").isSparse());
        assertEquals("userCode", index(UserToken.class, "userCode_1").getIndexFields().getFirst().getKey());
        assertEquals(Sort.Direction.DESC, index(Transactions.class, "userCode_1_created_-1").getIndexFields().getLast().getDirection());
        for (Table table : Leaving.DELETED) {
            assertUsesAnIndex(table.name(), Query.query(Criteria.where(table.field()).is("P1")));
        }
        assertUsesAnIndex("like_generation_map", Query.query(Criteria.where("userCode").is("P1")));
        assertUsesAnIndex("users", Query.query(Criteria.where("email").is("Anna@example.com").and("guest").ne(true)).collation(Identities.ANY_CASE));
        assertEquals(Duration.ofDays(365), index(LeftIdentity.class, "at_expires").getExpireAfter().orElseThrow());
    }

    private void assertUsesAnIndex (String table, Query query) {
        FindIterable<Document> found = bench.mongo.getCollection(table).find(query.getQueryObject());
        query.getCollation().ifPresent(collation -> found.collation(collation.toMongoCollation()));
        String how = found.explain().get("queryPlanner", Document.class).get("winningPlan").toString();
        assertTrue(how.contains("IXSCAN") && !how.contains("COLLSCAN"), () -> table + ": " + how);
    }

    private IndexInfo index (Class<?> type, String name) {
        return bench.mongo.indexOps(type).getIndexInfo().stream().filter(index -> index.getName().equals(name)).findFirst().orElseThrow();
    }
}
