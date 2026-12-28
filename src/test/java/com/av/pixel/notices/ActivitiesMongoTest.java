package com.av.pixel.notices;

import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.notices.NoticeBench.Parts;
import com.av.pixel.notices.NoticeBench.Reply;
import com.av.pixel.notices.NoticeBench.Request;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static com.av.pixel.notices.NoticeBench.phone;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Progress on the lock screen. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ActivitiesMongoTest {

    /** Where the app may be. The first one that is there counts */
    private static final List<Path> SWIFT = List.of(Path.of("../notices-app/ios/Runner/MakingAttributes.swift"),
            Path.of("../PixelAI-8/ios/Runner/MakingAttributes.swift"), Path.of("../../plans/step7-proof/PixelProgress/MakingAttributes.swift"));

    private NoticeBench bench;
    private Parts server;
    private Job job;

    @BeforeEach
    void setUp () {
        bench = new NoticeBench();
        server = bench.server;
        // A guest without any phone that allows messages. The progress hangs on the item alone
        bench.user("G1");
        bench.mongo.updateFirst(new Query(), Update.update("guest", true), com.av.pixel.dao.User.class);
        job = bench.mongo.insert(new Job().setId("G1:a").setUserCode("G1").setPhoneId("a").setTitle("T").setKind("video").setStage(Stage.READY)
                .setCreated(Date.from(bench.clock.instant())));
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private void now (Stage stage, Outcome outcome) {
        Update change = Update.update("stage", stage).set("outcome", outcome).set("attempts", List.of(new Attempt()));
        bench.mongo.updateFirst(Query.query(Criteria.where("_id").is(job.getId())), change, Job.class);
    }

    private boolean keep (String token) {
        return server.activities.keep(new JobStore(bench.mongo).find(job.getId()), phone(token), false);
    }

    /** What the servers do in ten seconds */
    private void pass () {
        for (int i = 0; i < 10; i++) {
            server.turn();
            bench.clock.move(Duration.ofSeconds(1));
        }
    }

    private List<String> shown () {
        return bench.apple.progress().stream().map(request -> {
            JsonNode aps = request.body().path("aps");
            return aps.path("event").asText() + " " + aps.at("/content-state/step").asInt() + " " + aps.at("/content-state/state").asText();
        }).toList();
    }

    private Activity kept () {
        return bench.mongo.findById(job.getId(), Activity.class);
    }

    @Test
    void eachStepOnceAndThenTheEnd () throws IOException {
        assertTrue(keep("lock"));
        for (Stage stage : List.of(Stage.READY, Stage.SENDING, Stage.WAITING, Stage.COLLECTING, Stage.STORING)) {
            if (stage != Stage.READY) {
                now(stage, null);
                bench.mongo.updateFirst(new Query(), Update.update("normal", List.of(new org.bson.Document("model", "m"))), Job.class);
            }
            pass();
        }
        now(Stage.ENDED, Outcome.DONE);
        pass();
        pass();
        assertEquals(List.of("update 0 making", "update 1 making", "update 2 making", "end 2 ready"), shown());
        assertNull(kept());

        Request update = bench.apple.progress().getFirst(), end = bench.apple.progress().getLast();
        assertEquals("our.app.push-type.liveactivity liveactivity 5", update.header("apns-topic") + " " + update.header("apns-push-type") + " " + update.header("apns-priority"));
        assertEquals("10", end.header("apns-priority"));
        JsonNode aps = update.body().path("aps");
        assertEquals(Set.of("timestamp", "event", "content-state", "stale-date"), names(aps));
        assertEquals(job.getCreated().getTime() / 1000 + 1800, aps.path("stale-date").asLong());
        assertEquals(aps.path("timestamp").asLong() + 600, Long.parseLong(update.header("apns-expiration")));
        aps = end.body().path("aps");
        assertEquals(Set.of("timestamp", "event", "content-state", "dismissal-date"), names(aps));
        assertEquals(aps.path("timestamp").asLong() + 600, aps.path("dismissal-date").asLong());
        assertEquals(1, end.body().size());
        assertEquals(swiftNames(), names(aps.path("content-state")));
        assertFalse(update.text().contains("G1"));
    }

    private static Set<String> names (JsonNode json) {
        Set<String> names = new TreeSet<>();
        json.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** The names in the part of the app that reads them */
    private static Set<String> swiftNames () throws IOException {
        for (Path file : SWIFT) {
            if (Files.exists(file)) {
                Matcher state = Pattern.compile("struct ContentState[^{]*\\{(.*?)}", Pattern.DOTALL).matcher(Files.readString(file));
                assertTrue(state.find(), file.toString());
                Matcher name = Pattern.compile("var (\\w+):").matcher(state.group(1));
                return new TreeSet<>(name.results().map(found -> found.group(1)).toList());
            }
        }
        return Set.of("step", "state");
    }

    @Test
    void twoServersSayItOnce () throws Exception {
        List<Job> jobs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Job one = bench.mongo.insert(new Job().setId("G1:" + i).setUserCode("G1").setPhoneId("" + i).setStage(Stage.READY).setCreated(new Date(bench.clock.millis())));
            server.activities.keep(one, phone("lock" + i), false);
            jobs.add(one);
        }
        Parts other = bench.server();
        Callable<Object> first = () -> look(server), second = () -> look(other);
        atOnce(List.of(first, second));
        assertEquals(20, bench.apple.got.size());
        bench.mongo.updateMulti(new Query(), Update.update("stage", Stage.ENDED).set("outcome", Outcome.FAILED), Job.class);
        atOnce(List.of(first, second));
        assertEquals(20, shown().stream().filter("end 0 failed"::equals).count());
        assertEquals(40, bench.apple.got.size());
        assertEquals(0, bench.mongo.findAll(Activity.class).size());
        assertEquals(20, jobs.size());
    }

    private static Object look (Parts server) {
        server.activities.look();
        return true;
    }

    @Test
    void theLastAddressWins () {
        keep("first");
        pass();
        keep("second");
        keep("second");
        pass();
        assertEquals(List.of(phone("first"), phone("second")), bench.apple.progress().stream().map(Request::phone).toList(), "it gets everything once more");
        now(Stage.ENDED, Outcome.REFUSED);
        pass();
        assertEquals("end 1 failed", shown().getLast());
        assertEquals(phone("second"), bench.apple.progress().getLast().phone());
        assertEquals(3, bench.apple.progress().size());
    }

    @Test
    void aRefusedAddressIsForgottenButNotThePhone () {
        bench.signedIn("G1", "phone");
        for (Reply reply : List.of(Reply.no(400, "BadDeviceToken"), Reply.no(410, "Unregistered"), Reply.no(400, "BadExpirationDate"))) {
            keep("lock");
            bench.apple.answers = request -> reply;
            pass();
            assertNull(kept(), reply.toString());
        }
        assertEquals(3, bench.apple.got.size());
        assertNotNull(bench.mongo.findById(phone("phone"), Device.class));
    }

    @Test
    void aLostUpdateIsNotRepeatedButTheEndIs () {
        keep("lock");
        bench.apple.answers = request -> Reply.no(503, "ServiceUnavailable");
        pass();
        assertEquals(1, bench.apple.got.size());
        now(Stage.ENDED, Outcome.DONE);
        pass();
        assertEquals(2, bench.apple.got.size());
        assertNotNull(kept());
        bench.apple.answers = request -> Reply.OK;
        for (int i = 0; i < 4; i++) {
            pass();
        }
        assertEquals(List.of("update 0 making", "end 2 ready", "end 2 ready"), shown());
        assertNull(kept());

        // Nobody waits for ever
        now(Stage.READY, null);
        keep("lock");
        now(Stage.ENDED, Outcome.DONE);
        bench.apple.answers = request -> null;
        bench.clock.move(Duration.ofMinutes(90));
        pass();
        assertNull(kept());
    }

    @Test
    void aWrongKeyForgetsNothing () {
        keep("lock");
        bench.apple.answers = request -> Reply.no(403, "InvalidProviderToken");
        pass();
        assertNotNull(kept());
    }

    @Test
    void whenNothingIsKept () {
        assertFalse(server.activities.keep(null, phone("lock"), false), "it has ended");
        Parts without = new Parts(bench.mongo, new JobStore(bench.mongo), NoticeBench.withoutKey(), bench.clock);
        assertFalse(without.activities.keep(job, phone("lock"), false));
        assertNull(kept());
        for (String wrong : Stream.of("", "g".repeat(64), "a".repeat(401)).toList()) {
            assertThrows(Refusal.class, () -> server.activities.keep(job, wrong, false));
        }
        assertThrows(Refusal.class, () -> server.activities.keep(job, null, false));
        assertTrue(server.activities.keep(job, "a".repeat(320), true));
        assertTrue(kept().isSandbox());
        assertFalse(kept().toString().contains("aaaa"));
    }

    /** The item was deleted or never paid. */
    @Test
    void anItemThatIsNotThereEndsIt () {
        keep("lock");
        pass();
        bench.mongo.remove(new Query(), Job.class);
        pass();
        assertEquals(List.of("update 0 making", "end 0 failed"), shown());
        assertNull(kept());
    }
}
