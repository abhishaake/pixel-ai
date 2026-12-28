package com.av.pixel.content;

import com.av.pixel.content.ContentDrafts.Restored;
import com.av.pixel.content.ContentOverview.Checked;
import com.av.pixel.content.ContentOverview.EffectState;
import com.av.pixel.content.ContentOverview.ModelState;
import com.av.pixel.content.ContentOverview.Overview;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.store.FolderContentStore;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.payments.DeviceCheck;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** What the admin page shows of the drafts, and bringing them back to a version. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ContentRestoreMongoTest {

    private static final String BLUR = "L6PZfSi_.AyE_3t7t7R**0o#DgR4";
    private static final Clock NOW = Clock.fixed(Instant.parse("2027-01-10T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private ContentDrafts drafts;
    private MediaService media;
    private ContentPublisher publisher;
    private ContentOverview overview;

    @BeforeEach
    void setUp () throws IOException {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        ContentConfig config = new ContentConfig(ContentConfig.TEST, new FolderContentStore(folder));
        AdminLog log = new AdminLog(mongo);
        drafts = new ContentDrafts(mongo, log);
        media = new MediaService(config, mongo, log, mock(PrivateFiles.class));
        publisher = new ContentPublisher(config, drafts, mongo, log, mock(DeviceCheck.class), NOW);
        overview = new ContentOverview(config, drafts, publisher, NOW);
        for (String effect : List.of("one", "two", "three", "four")) {
            for (String name : List.of("poster", "large")) {
                media.save("fx/" + effect + "/" + name, Fixture.file("small.webp"), BLUR, 20);
            }
        }
        media.save("fx/four/loop", Fixture.file("fast.mp4"), null, null);
        media.save("fx/four/full", Fixture.file("fast.mp4"), null, null);
        drafts.save(Fixture.json());
        mongo.getCollection("packages").insertMany(List.of(new Document("packageId", "p1").append("credits", 140).append("deleted", false),
                new Document("packageId", "p2").append("credits", 5200).append("deleted", false)));
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    private int publish () {
        return publisher.publish(publisher.preview().drafts(), "").version();
    }

    private Restored restore (int version) {
        return publisher.restoreDrafts(version, publisher.preview().drafts());
    }

    private Effect effect (String id) {
        return mongo.findById(id, Effect.class);
    }

    private MediaAsset media (String name) {
        return mongo.findById(name, MediaAsset.class);
    }

    @Test
    void theWholeStoryOfAnUnwantedFestival () throws Exception {
        assertEquals(1, publish());
        String before = publisher.preview().files().toString();
        // Everything that can change in one evening
        ObjectNode json = Fixture.with(Fixture.json(), "/campaigns/0/ready", "true");
        Fixture.with(json, "/effects/0/title", "\"Valentine\"");
        Fixture.with(json, "/models/0/line", "\"Other words\"");
        Fixture.with(json, "/home/sections/2/data/title", "\"For you two\"");
        Fixture.with(json, "/store/title", "\"With love\"");
        ObjectNode card = json.at("/effects/1").deepCopy();
        json.withArray("effects").add(card.put("id", "card").put("title", "Card"));
        ObjectNode model = json.at("/models/0").deepCopy();
        json.withArray("models").add(model.put("id", "third").put("name", "Third"));
        drafts.save(json);
        for (String name : List.of("poster", "large")) {
            media.save("fx/card/" + name, Fixture.file("small.webp"), BLUR, null);
        }
        drafts.save(ContentJson.read("{\"effects\":[{\"id\":\"idea\",\"title\":\"Not finished\"}],\"campaigns\":[{\"id\":\"easter\",\"name\":\"Easter\"}]}"));
        assertEquals(2, publish());
        publisher.goBack(2, null);
        assertFalse(publisher.preview().changes().isEmpty(), "the next Publish would bring it back");

        Restored restored = restore(1);
        assertEquals(List.of("Effect one", "Effect card", "Model painter", "Model third", "Home", "Festival party", "Credits page"), restored.changed());
        assertEquals(List.of(), publisher.preview().changes());
        assertEquals(before, publisher.preview().files().toString());
        assertEquals("One", effect("one").getTitle());
        assertEquals(restored.updated(), effect("one").getUpdated());
        assertFalse(effect("card").isReady(), "it is kept as a draft");
        assertEquals("Card", effect("card").getTitle());
        assertFalse(mongo.findById("third", AiModel.class).isReady());
        assertFalse(mongo.findById("party", Campaign.class).isReady(), "as it was then");
        assertEquals("Not finished", effect("idea").getTitle());
        assertEquals("Easter", mongo.findById("easter", Campaign.class).getName());

        Restored again = restore(1);
        assertEquals(List.of(), again.changed());
        assertNull(again.updated());
        // And forward again, now with the festival
        assertTrue(restore(2).changed().contains("Festival party"));
        assertTrue(mongo.findById("party", Campaign.class).isReady() && effect("card").isReady());
        assertEquals("put drafts back", mongo.findOne(Query.query(Criteria.where("action").is("put drafts back")), AdminLogEntry.class).getAction());
    }

    @Test
    void picturesAndClipsComeBackToo () throws Exception {
        ObjectNode json = Fixture.with(Fixture.json(), "/models/1/clipField", "\"video_url\"");
        drafts.save(Fixture.with(json, "/effects/3/recipe/steps/0/clip", "\"ref/dance\""));
        MediaAsset clip = media.save("ref/dance", Fixture.file("fast.mp4"), null, null);
        media.save("pic/unused", Fixture.file("small.webp"), BLUR, null);
        drafts.save(ContentJson.read("{\"effects\":[{\"id\":\"idea\",\"title\":\"x\"}]}"));
        media.save("fx/idea/poster", Fixture.file("small.webp"), BLUR, 10);
        publish();
        String key = media("fx/one/poster").getKey();

        media.save("ref/dance", Fixture.file("five-seconds.mp4"), null, null);
        media.focus("fx/one/poster", 77);
        media.focus("fx/idea/poster", 50);
        media.focus("pic/unused", 50);
        // The picture became a video
        media.save("fx/two/loop", Fixture.file("fast.mp4"), null, null);
        media.save("fx/two/before", Fixture.file("small.webp"), BLUR, null);
        media.forget("fx/four/loop");
        assertEquals(Set.of("Effect one", "Effect two", "Effect four", "Clip ref/dance"), new HashSet<>(restore(1).changed()));
        assertEquals(clip.getKey(), media("ref/dance").getKey());
        assertEquals(key + " 20", media("fx/one/poster").getKey() + " " + media("fx/one/poster").getFocus());
        assertNull(media("fx/two/loop"));
        assertNull(media("fx/two/before"));
        assertEquals(MediaProbe.MP4, media("fx/four/loop").getType());
        assertEquals(50, media("fx/idea/poster").getFocus(), "a draft that was not ready stays as it is");
        assertEquals(50, media("pic/unused").getFocus());
        assertEquals(List.of(), publisher.preview().changes());
    }

    @Test
    void nobodyLosesSomethingNewer () {
        publish();
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/title", "\"Uno\""));
        String seen = publisher.preview().drafts();
        drafts.save(ContentJson.read("{\"home\":" + ContentJson.write(mongo.findById(HomeLayout.HOME, HomeLayout.class).setGroups(List.of("B", "A"))) + "}"));
        assertEquals(HttpStatus.CONFLICT, assertThrows(Error.class, () -> publisher.restoreDrafts(1, seen)).getHttpStatus());
        assertEquals("Uno", effect("one").getTitle());

        // Also a model that is not ready, because its draft of now is written over too
        drafts.save(ContentJson.read("{\"models\":[" + ContentJson.write(mongo.findById("mover", AiModel.class).setReady(false)) + "]}"));
        String withDraft = publisher.preview().drafts();
        drafts.save(ContentJson.read("{\"models\":[" + ContentJson.write(mongo.findById("mover", AiModel.class).setLine("Newer words")) + "]}"));
        assertEquals(HttpStatus.CONFLICT, assertThrows(Error.class, () -> publisher.restoreDrafts(1, withDraft)).getHttpStatus());
        assertEquals("Newer words", mongo.findById("mover", AiModel.class).getLine());

        // At the very same moment
        ContentDrafts slow = new ContentDrafts(mongo, new AdminLog(mongo)) {
            @Override
            public Content read () {
                Content content = super.read();
                mongo.updateFirst(Query.query(Criteria.where("_id").is(HomeLayout.HOME)), Update.update("updated", new Date(5)), HomeLayout.class);
                return content;
            }
        };
        ContentVersion version = mongo.findById("test-1", ContentVersion.class);
        String now = drafts.read().fingerprint();
        assertEquals("changed", assertThrows(Refusal.class, () -> slow.restore(version, now)).getData().get("code"));
        assertEquals("Uno", effect("one").getTitle(), "none of them was written");
    }

    @Test
    void theApprovalFitsTheRecipeThatCameBack () {
        String first = overview.check("effects", "one").recipe();
        publish();
        // Approved only after the Publish, so the version does not know it
        drafts.approve("one", first);
        drafts.approve("two", overview.check("effects", "two").recipe());
        publisher.publish(publisher.preview().drafts(), "");
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/title", "\"Uno\""));
        restore(1);
        assertTrue(overview.check("effects", "one").tested());

        ObjectNode other = Fixture.with(Fixture.json(), "/effects/0/recipe/steps/0/prompt", "\"other {{style}}\"");
        drafts.save(other);
        assertFalse(overview.check("effects", "one").tested());
        publish();
        drafts.approve("one", overview.check("effects", "one").recipe());
        restore(1);
        assertFalse(overview.check("effects", "one").tested(), "the version was never approved, and the new approval is for another recipe");
        assertTrue(overview.check("effects", "two").tested());
    }

    @Test
    void oldVersionsDoNotKnowTheirDrafts () {
        publish();
        mongo.updateFirst(Query.query(Criteria.where("_id").is("test-1")), new Update().unset("home").unset("store").unset("campaigns").unset("media"), ContentVersion.class);
        assertEquals(HttpStatus.CONFLICT, assertThrows(Error.class, () -> restore(1)).getHttpStatus());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(Error.class, () -> restore(7)).getHttpStatus());
    }

    @Test
    void aVersionKeepsItsDraftsOnlyForThis () {
        publish();
        ContentVersion whole = mongo.findById("test-1", ContentVersion.class);
        assertEquals(5, whole.getHome().getSections().size());
        assertEquals("Get credits", whole.getStore().getTitle());
        assertFalse(whole.getCampaigns().get("party").isReady());
        assertEquals(10, whole.getMedia().size());
        for (ContentVersion light : List.of(publisher.versions().getFirst(), publisher.version(1))) {
            assertNull(light.getHome());
            assertNull(light.getStore());
            assertNull(light.getCampaigns());
            assertNull(light.getMedia());
        }
    }

    @Test
    void aNewFocusIsSomethingNewToPublish () {
        publish();
        String seen = publisher.preview().drafts();
        media.focus("fx/one/poster", 70);
        assertNotEquals(seen, publisher.preview().drafts());
        assertEquals(HttpStatus.CONFLICT, assertThrows(Error.class, () -> publisher.publish(seen, "")).getHttpStatus());
        assertEquals(List.of("One: its text, form, price options or media changed"), publisher.preview().changes());
        for (Integer wrong : new Integer[]{null, -1, 101}) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> media.focus("fx/one/poster", wrong)).getHttpStatus());
        }
        for (String wrong : new String[]{null, "fx/gone/poster", "fx/four/loop"}) {
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(Error.class, () -> media.focus(wrong, 5)).getHttpStatus());
        }
    }

    @Test
    void thePreviewSaysWhereAProblemIs () {
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/title", "\"\""));
        List<Problem> problems = publisher.preview().problems();
        assertEquals(new Problem(true, "Effect one", "the title must have 1 to 28 characters"), problems.stream().filter(Problem::error).findFirst().orElseThrow());
        assertEquals(publisher.preview().errors().size() + publisher.preview().warnings().size(), problems.size());
        assertTrue(publisher.preview().files().isEmpty() && publisher.preview().changes().isEmpty());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, assertThrows(Error.class, this::publish).getHttpStatus());
        drafts.save(Fixture.json());
        assertTrue(publisher.preview().problems().stream().noneMatch(Problem::error) && publisher.preview().problems().size() == 4, "nothing is tested yet");
    }

    @Test
    void theListsShowWhatIsLiveAndWhatIsNot () throws Exception {
        Overview nothing = overview.overview();
        assertEquals(0, nothing.live());
        assertEquals(new EffectState(true, false, false, false, false, List.of(new ContentCheck.Price(null, 45, 50000, 62))), nothing.effects().get("one"));
        publish();
        assertTrue(overview.overview().effects().values().stream().allMatch(effect -> effect.live() && !effect.changed()));
        assertTrue(overview.overview().models().values().stream().allMatch(new ModelState(true, false, false)::equals));

        ObjectNode json = Fixture.with(Fixture.json(), "/effects/0/recipe/steps/0/prompt", "\"other {{style}}\"");
        Fixture.with(json, "/effects/1/ready", "false");
        Fixture.with(json, "/models/0/line", "\"Other\"");
        json.withArray("effects").add(ContentJson.read("{\"id\":\"new-one\",\"title\":\"New\"}"));
        json.withArray("models").add(ContentJson.read("{\"id\":\"new-model\"}"));
        drafts.save(json);
        media.focus("fx/three/poster", 1);
        publisher.turn("effects", "four", false);
        publisher.turn("models", "mover", false);
        drafts.approve("three", overview.check("effects", "three").recipe());
        Overview now = overview.overview();
        assertEquals(1, now.live());
        assertTrue(now.effects().get("one").changed());
        assertTrue(now.effects().get("two").changed() && !now.effects().get("two").ready(), "the next Publish takes it away");
        assertTrue(now.effects().get("three").changed() && now.effects().get("three").tested());
        assertTrue(!now.effects().get("four").changed() && now.effects().get("four").off());
        EffectState draft = now.effects().get("new-one");
        assertEquals(new EffectState(false, false, false, false, false, List.of()), draft);
        assertEquals(new ModelState(true, true, false), now.models().get("painter"));
        assertEquals(new ModelState(true, false, true), now.models().get("mover"));
        assertEquals(new ModelState(false, false, false), now.models().get("new-model"));

        drafts.save(Fixture.with(Fixture.json(), "/effects/0/order", "7"));
        assertTrue(overview.overview().effects().get("one").changed(), "only the order");
        media.forget("fx/one/poster");
        assertTrue(overview.overview().effects().get("one").changed());

        // What is live without a draft can only be switched off when the page knows it
        assertEquals(Map.of(), overview.overview().withoutDraft().get("effects"));
        drafts.remove("effects", "two");
        drafts.remove("models", "mover");
        assertEquals(Map.of("effects", Map.of("two", "Two"), "models", Map.of("mover", "Mover")), overview.overview().withoutDraft());
    }

    @Test
    void oneDraftIsChecked () {
        drafts.save(ContentJson.read("{\"effects\":[{\"id\":\"new-one\",\"title\":\"New\"}],\"models\":[{\"id\":\"soon\",\"tiers\":[{\"id\":\"a\",\"costMicros\":50000,\"credits\":45}]}]}"));
        Checked checked = overview.check("effects", "new-one");
        assertTrue(checked.problems().contains(new Problem(true, "Effect new-one", "it has no recipe")), checked.toString());
        assertNull(checked.recipe());
        assertEquals(List.of(), checked.prices());
        Checked model = overview.check("models", "soon");
        assertTrue(model.problems().stream().allMatch(problem -> problem.where().equals("Model soon")));
        assertEquals(List.of(new ContentCheck.Price("a", 45, 50000, 0)), model.prices().stream().map(price -> new ContentCheck.Price(price.option(), price.credits(), price.costMicros(), 0)).toList());
        assertEquals(List.of(), overview.check("campaigns", "party").problems());
        assertEquals(List.of(), overview.check("home", null).problems());
        assertEquals(List.of(), overview.check("store", null).problems());

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(Error.class, () -> overview.check("effects", "gone")).getHttpStatus());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> overview.check("media", "x")).getHttpStatus());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(Error.class, () -> overview.check("effects", null)).getHttpStatus());

        // The fingerprint of the page is the one that an approval is compared with
        drafts.approve("one", overview.check("effects", "one").recipe());
        assertTrue(overview.check("effects", "one").tested());
        mongo.remove(new Query(), HomeLayout.class);
        assertEquals(List.of(new Problem(true, "Home", "it is empty")), overview.check("home", null).problems());
    }

    @Test
    void anEffectCanBeTriedBeforeItIsPublished () throws Exception {
        DraftContent tests = new DraftContent(drafts);
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/ready", "false"));
        LiveEffect one = tests.effect("one").orElseThrow();
        assertEquals(overview.check("effects", "one").recipe(), one.recipe());
        assertEquals("0 1 0", one.version() + " " + one.steps().size() + " " + one.free().size());
        assertTrue(tests.effect("gone").isEmpty());

        ObjectNode json = Fixture.with(Fixture.json(), "/models/1/clipField", "\"video_url\"");
        drafts.save(Fixture.with(json, "/effects/3/recipe/steps/0/clip", "\"ref/dance\""));
        assertTrue(tests.effect("four").isEmpty(), "its clip is not there");
        MediaAsset clip = media.save("ref/dance", Fixture.file("fast.mp4"), null, null);
        assertEquals(clip.getKey(), tests.effect("four").orElseThrow().clips().get("ref/dance"));
        drafts.save(Fixture.with(json, "/models/1/ready", "false"));
        assertTrue(tests.effect("four").isEmpty(), "nothing can use a model that is not ready");
    }
}
