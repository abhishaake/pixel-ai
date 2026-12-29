package com.av.pixel.jobs;

import com.av.pixel.dao.User;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Bench.Server;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.library.ItemPage;
import com.av.pixel.request.v2.StartJobRequest;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Library, and what somebody made as a guest before signing in. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class JobListMongoTest {

    private static final String GUEST = "P7";

    private Bench bench;
    private Server server;
    private JobService service;

    @BeforeEach
    void setUp () {
        bench = new Bench();
        server = bench.server();
        service = server.service;
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private Job add (String userCode, Outcome outcome, Duration ago) {
        String phoneId = UUID.randomUUID().toString();
        Date at = Date.from(bench.clock.now.minus(ago));
        Job job = new Job().setId(JobStore.key(userCode, phoneId)).setUserCode(userCode).setPhoneId(phoneId).setStage(outcome == null ? Stage.WAITING : Stage.ENDED)
                .setOutcome(outcome).setEffect("one").setKind("video").setTitle("One").setCredits(200).setCreated(at).setEnded(outcome == null ? null : at)
                .setResultKey("user/re/a.mp4").setPosterKey("user/re/a.jpg").setPhotos(Map.of("photo", "p1")).setPath(Job.Path.NORMAL);
        return bench.mongo.insert(job);
    }

    /** What S1 writes when a guest signs in. */
    private void join () {
        bench.mongo.insert(new User().setCode(GUEST));
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(GUEST)), Update.update("joinedTo", Bench.USER), User.class);
        bench.mongo.updateFirst(Query.query(Criteria.where("code").is(Bench.USER)), Update.update("joined", List.of(GUEST)), User.class);
    }

    private List<Object> ids (ItemPage page) {
        return page.items().stream().map(item -> item.get("id")).toList();
    }

    @Test
    void whatIsInTheList () {
        Job running = add(Bench.USER, null, Duration.ZERO);
        Job done = add(Bench.USER, Outcome.DONE, Duration.ofDays(300));
        Job refused = add(Bench.USER, Outcome.REFUSED, Duration.ofDays(6));
        add(Bench.USER, Outcome.FAILED, Duration.ofDays(8));
        add(Bench.USER, Outcome.UNPAID, Duration.ofHours(1));
        bench.mongo.save(add(Bench.USER, Outcome.DONE, Duration.ofHours(2)).setDeleted(new Date()));
        add("P2", Outcome.DONE, Duration.ofHours(1));
        ItemPage page = service.list(Bench.USER, null, null);
        assertEquals(List.of(running.getPhoneId(), refused.getPhoneId(), done.getPhoneId()), ids(page));
        assertNull(page.next());

        Map<String, Object> last = page.items().getLast();
        assertFalse(last.containsKey("photos"));
        assertEquals(List.of("poster", "width", "height", "expires"), List.copyOf(((Map<?, ?>) last.get("result")).keySet()));
        assertEquals("https://files.test/user/re/a.jpg", ((Map<?, ?>) last.get("result")).get("poster"));

        bench.mongo.save(done.setKind("image"));
        assertEquals(List.of(done.getPhoneId()), ids(service.list(Bench.USER, "image", null)));
        assertEquals(2, service.list(Bench.USER, "video", null).items().size());
    }

    @Test
    void pagesNeitherRepeatNorLoseAnything () {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            // Five at each moment, so the time alone does not say where a page ends
            all.add(add(i % 3 == 0 ? GUEST : Bench.USER, Outcome.DONE, Duration.ofMinutes(i / 5)).getPhoneId());
        }
        join();
        List<Object> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String next = null;
        do {
            ItemPage page = service.list(Bench.USER, null, next);
            seen.addAll(ids(page));
            sizes.add(page.items().size());
            next = page.next();
            // A new one at the top moves nothing
            add(Bench.USER, Outcome.DONE, Duration.ZERO.minusMinutes(1));
        } while (next != null);
        assertEquals(List.of(24, 24, 12), sizes);
        assertEquals(60, seen.size());
        assertTrue(seen.containsAll(all));
        List<Long> times = seen.stream().map(id -> all.indexOf(id) / 5L).toList();
        List<Long> sorted = new ArrayList<>(times);
        Collections.sort(sorted);
        assertEquals(sorted, times, "newest first");
    }

    @Test
    void aPageThatIsFullIsTheLastOne () {
        for (int i = 0; i < 24; i++) {
            add(Bench.USER, Outcome.DONE, Duration.ofMinutes(i));
        }
        assertNull(service.list(Bench.USER, null, null).next());
    }

    @Test
    void aStrangeCursorIsRefusedAndShowsNobodyElse () {
        Job other = add("P2", Outcome.DONE, Duration.ofHours(1));
        String changed = new JobCursor(new Date(Long.MAX_VALUE / 100_000), other.getId()).text();
        assertEquals(List.of(), service.list(Bench.USER, null, changed).items());
        String id = other.getId();
        for (String text : List.of("", "x", "****", encode("12"), encode("x " + id), encode("12 " + id + " "), encode("9999999999999999 " + id), encode("{\"$gt\":1}"))) {
            Refusal refusal = assertThrows(Refusal.class, () -> service.list(Bench.USER, null, text), text);
            assertEquals("form", refusal.getData().get("code"));
        }
        assertEquals("form", assertThrows(Refusal.class, () -> service.list(Bench.USER, "sound", null)).getData().get("code"));
    }

    private static String encode (String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** The answer got lost, the guest signed in, and the app asks again. */
    @Test
    void aWishOfAGuestIsNotMadeTwice () {
        bench.mongo.insert(new User().setCode(GUEST));
        Bench.consent(bench.mongo, bench.photos, bench.publisher).give(GUEST, 1);
        StartJobRequest request = Bench.request("one");
        service.start(GUEST, request);
        Job job = bench.finish(server, JobStore.key(GUEST, request.getId()));
        bench.mongo.remove(Query.query(Criteria.where("code").is(GUEST)), User.class);
        join();
        assertEquals(request.getId(), ((Map<?, ?>) service.current(Bench.USER)).get("id"), "nobody has looked at it yet");
        assertFalse(service.start(Bench.USER, request).isNew());
        assertEquals(1, bench.engine.requests.size());
        assertEquals(1000, bench.wallet.balance(Bench.USER).credits());

        assertEquals("done", service.read(Bench.USER, request.getId()).get("state"));
        service.seen(Bench.USER, request.getId());
        assertNull(service.current(Bench.USER));
        service.delete(Bench.USER, request.getId());
        assertTrue(bench.job(job.getId()).getDeleted() != null);
        assertEquals("missing", assertThrows(Refusal.class, () -> service.read(Bench.USER, request.getId())).getData().get("code"));
        assertEquals(List.of(), service.list(Bench.USER, null, null).items());
    }

    @Test
    void whatAGuestCouldNotPayBeginsNewUnderTheAccount () {
        bench.mongo.insert(new User().setCode(GUEST));
        Bench.consent(bench.mongo, bench.photos, bench.publisher).give(GUEST, 1);
        bench.wallet.free.put(GUEST, 0);
        StartJobRequest request = Bench.request("one");
        assertThrows(Refusal.class, () -> service.start(GUEST, request));
        bench.mongo.remove(Query.query(Criteria.where("code").is(GUEST)), User.class);
        join();
        Refusal unpaid = assertThrows(Refusal.class, () -> service.read(Bench.USER, request.getId()));
        assertEquals(1000, unpaid.getData().get("credits"), "the credits of the account count");
        assertTrue(service.start(Bench.USER, request).isNew());
        assertEquals(800, bench.wallet.balance(Bench.USER).credits());
        assertEquals("done", bench.finish(server, JobStore.key(Bench.USER, request.getId())) == null ? null : service.read(Bench.USER, request.getId()).get("state"));
        assertEquals(Outcome.UNPAID, bench.job(JobStore.key(GUEST, request.getId())).getOutcome(), "it stays as it was");
    }

    @Test
    void theIndexIsUsed () {
        server.store.prepare();
        Document plan = bench.mongo.getCollection("gen_jobs").find(new Document("userCode", new Document("$in", List.of("P1", "P2"))))
                .sort(new Document("created", -1).append("_id", -1)).explain().get("queryPlanner", Document.class).get("winningPlan", Document.class);
        assertTrue(plan.toJson().contains("\"user_created\"") && !plan.toJson().contains("\"SORT\""), "the database need not sort");
    }
}
