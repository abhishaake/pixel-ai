package com.av.pixel.content;

import com.av.pixel.content.ContentDrafts.Place;
import com.av.pixel.content.ContentDrafts.Saved;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two people, or a person and a script, at the same drafts. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ContentDraftsMongoTest {

    private MongoClient client;
    private MongoTemplate mongo;
    private ContentDrafts drafts;

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        drafts = new ContentDrafts(mongo, new AdminLog(mongo));
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    private static JsonNode json (String text) {
        return ContentJson.read(text.replace('\'', '"'));
    }

    private static String effect (String id, String title, Date updated) {
        return "{'id':'" + id + "','title':'" + title + "'" + (updated == null ? "" : ",'updated':" + updated.getTime()) + "}";
    }

    private Saved page (String parts) {
        return drafts.save(json(parts), false);
    }

    private Refusal refused (String code, String parts) {
        Refusal refusal = assertThrows(Refusal.class, () -> page(parts));
        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals(code, refusal.getData().get("code"));
        return refusal;
    }

    private Effect effect (String id) {
        return mongo.findById(id, Effect.class);
    }

    @Test
    void savesOnlyWhatWasNotChangedMeanwhile () {
        Saved first = page("{'effects':[" + effect("b", "B", null) + "," + effect("a", "A", null) + "],'home':{'groups':['X']}}");
        assertEquals(List.of(new Place("effects", "a"), new Place("effects", "b"), new Place("home", "home")), first.saved());
        assertEquals(first.updated(), effect("a").getUpdated());

        Saved second = page("{'effects':[" + effect("a", "A2", first.updated()) + "]}");
        assertTrue(second.updated().after(first.updated()));

        Refusal late = refused("changed", "{'effects':[" + effect("b", "B2", first.updated()) + "," + effect("a", "A3", first.updated()) + "]}");
        assertEquals("effects a " + second.updated(), late.getData().get("part") + " " + late.getData().get("id") + " " + late.getData().get("updated"));
        assertEquals("A2 B", effect("a").getTitle() + " " + effect("b").getTitle(), "none of them was saved");

        assertEquals("home", refused("there", "{'home':{'groups':[]}}").getData().get("id"));
        refused("there", "{'effects':[" + effect("a", "x", null) + "]}");
        page("{'home':{'groups':['Y'],'updated':" + first.updated().getTime() + "}}");
        assertEquals(List.of("Y"), mongo.findById(HomeLayout.HOME, HomeLayout.class).getGroups());

        drafts.remove("effects", "b");
        Refusal gone = refused("changed", "{'effects':[" + effect("b", "B2", first.updated()) + "]}");
        assertTrue(gone.getData().containsKey("updated"));
        assertNull(gone.getData().get("updated"));
        assertNull(effect("b"));
    }

    @Test
    void aScriptMayWriteOverEverything () {
        page("{'effects':[" + effect("a", "A", null) + "]}");
        drafts.save(json("{'effects':[" + effect("a", "By a script", null) + "]}"));
        assertEquals("By a script", effect("a").getTitle());
        // When it says what it read, it is asked like everybody else
        Date old = new Date(effect("a").getUpdated().getTime() - 1);
        assertThrows(Refusal.class, () -> drafts.save(json("{'effects':[" + effect("a", "x", old) + "]}")));
    }

    /** Two servers never have the same time. */
    @Test
    void theNewTimeIsAlwaysLater () {
        Date ahead = new Date(System.currentTimeMillis() + 60_000);
        page("{'effects':[" + effect("a", "A", null) + "," + effect("b", "B", null) + "]}");
        mongo.updateFirst(Query.query(Criteria.where("_id").is("a")), Update.update("updated", ahead), Effect.class);
        Saved saved = page("{'effects':[" + effect("a", "A2", ahead) + "," + effect("b", "B2", effect("b").getUpdated()) + "]}");
        assertEquals(new Date(ahead.getTime() + 1), saved.updated());
        assertEquals(saved.updated(), effect("a").getUpdated());
        assertEquals(saved.updated(), effect("b").getUpdated());
    }

    @Test
    void ofTwoAtTheSameMomentOneGetsThrough () throws Exception {
        Date time = page("{'effects':[" + effect("a", "0", null) + "," + effect("b", "0", null) + "],'campaigns':[{'id':'c','name':'0'}]}").updated();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (int round = 1; round <= 20; round++) {
                List<Callable<Date>> calls = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    String name = round + "-" + i;
                    // Some send the records in another order, and some only one of them
                    String effects = i % 3 == 0 ? effect("b", name, time) + "," + effect("a", name, time) : i % 3 == 1 ? effect("a", name, time) + "," + effect("b", name, time)
                            : effect("b", name, time);
                    String parts = "{'effects':[" + effects + "],'campaigns':[{'id':'c','name':'" + name + "','updated':" + time.getTime() + "}]}";
                    calls.add(() -> page(parts).updated());
                }
                List<Date> times = new ArrayList<>();
                for (Future<Date> answer : threads.invokeAll(calls)) {
                    try {
                        times.add(answer.get());
                    } catch (java.util.concurrent.ExecutionException e) {
                        assertEquals("changed", ((Refusal) e.getCause()).getData().get("code"));
                    }
                }
                assertTrue(times.size() <= 1, "saved " + times.size() + " times");
                // What belongs together was saved together, and nothing of the others is left
                String name = mongo.findById("c", Campaign.class).getName();
                assertEquals(name, effect("b").getTitle());
                Date now = effect("b").getUpdated();
                assertEquals(now, mongo.findById("c", Campaign.class).getUpdated());
                assertEquals(times.isEmpty() ? time : times.getFirst(), now);
                assertEquals(effect("a").getUpdated().equals(now) ? name : "0", effect("a").getTitle());
                assertTrue(List.of(time, now).contains(effect("a").getUpdated()));
                time = page("{'effects':[" + effect("a", "0", effect("a").getUpdated()) + "," + effect("b", "0", effect("b").getUpdated())
                        + "],'campaigns':[{'id':'c','name':'0','updated':" + now.getTime() + "}]}").updated();
            }
        }
    }

    @Test
    void manyScriptsAtOnceWriteAllOrNothing () throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String name = "s" + i;
            calls.add(() -> {
                try {
                    drafts.save(json("{'effects':[" + effect("a", name, null) + "," + effect("b", name, null) + "]}"));
                    return true;
                } catch (Error e) {
                    return false;
                }
            });
        }
        int saved = 0;
        try (ExecutorService threads = Executors.newFixedThreadPool(6)) {
            for (Future<Boolean> answer : threads.invokeAll(calls)) {
                saved += answer.get() ? 1 : 0;
            }
        }
        assertTrue(saved > 0);
        assertEquals(effect("a").getTitle(), effect("b").getTitle());
        assertEquals(effect("a").getUpdated(), effect("b").getUpdated());
    }

    @Test
    void anApprovalWhileSomebodyTypesIsKept () throws Exception {
        drafts.save(Fixture.json());
        String recipe = ContentCheck.fingerprint(effect("one"), drafts.read());
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 40; round++) {
                mongo.updateFirst(Query.query(Criteria.where("_id").is("one")), new Update().unset("testedRecipe").unset("testedAt"), Effect.class);
                ObjectNode typed = (ObjectNode) ContentJson.read(ContentJson.write(effect("one")));
                typed.put("title", "Round " + round).put("testedRecipe", "from outside");
                Future<?> typing = threads.submit(() -> drafts.save(json("{'effects':[" + typed + "]}"), false));
                threads.submit(() -> drafts.approve("one", recipe)).get();
                typing.get();
                assertEquals("Round " + round + " " + recipe, effect("one").getTitle() + " " + effect("one").getTestedRecipe());
            }
        }
    }

    @Test
    void aCopyHasEverythingButTheApproval () {
        ObjectNode content = Fixture.json();
        Fixture.with(content, "/effects/3/form/-", "{\"type\":\"styles\",\"v\":1,\"key\":\"look\",\"label\":\"Look\",\"options\":["
                + "{\"id\":\"a\",\"label\":\"A\",\"picture\":\"fx/four/look-a\"},{\"id\":\"b\",\"label\":\"B\",\"picture\":\"pic/shared\"}]}");
        drafts.save(content);
        mongo.updateFirst(Query.query(Criteria.where("_id").is("four")), new Update().set("testedRecipe", "x").set("testedAt", new Date()), Effect.class);
        for (String name : List.of("fx/four/poster", "fx/four/loop", "fx/four/look-a", "fx/four-more/poster", "fx/new-one/before")) {
            mongo.save(new MediaAsset().setId(name).setKey("media/" + name + "-1.webp").setFocus(30).setBlur("b"));
        }
        Effect original = effect("four");
        int last = mongo.find(Query.query(Criteria.where("group").is(original.getGroup())), Effect.class).stream().mapToInt(Effect::getOrder).max().orElseThrow();

        Effect copy = drafts.copy("four", "new-one", " New One ");
        assertEquals(effect("new-one"), copy);
        assertEquals("New One", copy.getTitle());
        assertFalse(copy.isReady());
        assertNull(copy.getTestedRecipe());
        assertNull(copy.getTestedAt());
        assertEquals(last + 10, copy.getOrder());
        assertEquals(List.of("fx/new-one/look-a", "pic/shared"), copy.getForm().getLast().getOptions().stream().map(option -> option.getPicture()).toList());
        copy.getForm().getLast().getOptions().getFirst().setPicture("fx/four/look-a");
        assertEquals(original, copy.setId("four").setTitle(original.getTitle()).setReady(original.isReady()).setOrder(original.getOrder())
                .setTestedRecipe(original.getTestedRecipe()).setTestedAt(original.getTestedAt()).setUpdated(original.getUpdated()), "all the rest is the same");
        assertEquals(original, effect("four"));

        assertEquals("media/fx/four/loop-1.webp", mongo.findById("fx/new-one/loop", MediaAsset.class).getKey(), "the same file");
        assertEquals(30, mongo.findById("fx/new-one/poster", MediaAsset.class).getFocus());
        assertEquals(new TreeSet<>(Set.of("fx/new-one/loop", "fx/new-one/look-a", "fx/new-one/poster")),
                new TreeSet<>(mongo.find(Query.query(Criteria.where("_id").regex("^fx/new-one/")), MediaAsset.class).stream().map(MediaAsset::getId).toList()),
                "nothing is left of an older effect with this id");
        assertEquals(7, mongo.findAll(MediaAsset.class).size());
    }

    @Test
    void aCopyNeedsANewId () {
        drafts.save(Fixture.json());
        Refusal there = assertThrows(Refusal.class, () -> drafts.copy("one", "two", "Two"));
        assertEquals("there effects two", there.getData().get("code") + " " + there.getData().get("part") + " " + there.getData().get("id"));
        assertThrows(Refusal.class, () -> drafts.copy("one", "one", "One"));
        assertEquals("Two", effect("two").getTitle());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(Error.class, () -> drafts.copy("nothing", "new", "New")).getHttpStatus());
        for (String id : new String[]{null, "", "New", "a/b", "a--b", "../x", "a".repeat(41)}) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> drafts.copy("one", id, "New")).getHttpStatus(), id);
        }
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> drafts.copy("one", "new", " ")).getHttpStatus());
        assertEquals(4, mongo.findAll(Effect.class).size());
    }
}
