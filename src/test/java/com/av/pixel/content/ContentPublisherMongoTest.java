package com.av.pixel.content;

import com.av.pixel.content.ContentPublisher.Published;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.StorePage.Pack;
import com.av.pixel.content.store.FolderContentStore;
import com.av.pixel.exception.Error;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.offers.OfferSettings;
import com.av.pixel.offers.OfferSettings.Pair;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.PackHistory;
import com.av.pixel.payments.Packs;
import com.av.pixel.request.v2.OfferRequest;
import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ContentPublisherMongoTest {

    private static final String BLUR = "L6PZfSi_.AyE_3t7t7R**0o#DgR4";

    @TempDir
    private Path folder;
    private MongoClient client;
    private MongoTemplate mongo;
    private WeakStore store;
    private ContentDrafts drafts;
    private final DeviceCheck phones = mock(DeviceCheck.class);
    private MediaService media;
    private ContentPublisher serverOne;
    private ContentPublisher serverTwo;

    /** A folder that can fail like a network. */
    private static class WeakStore extends FolderContentStore {
        volatile String failsFor;

        WeakStore (Path root) {
            super(root);
        }

        @Override
        public void put (String key, byte[] body, String type, boolean forever) {
            if (failsFor != null && key.contains(failsFor)) {
                throw new IllegalStateException("storage is down");
            }
            super.put(key, body, type, forever);
        }
    }

    @BeforeEach
    void setUp () throws IOException {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        store = new WeakStore(folder);
        AdminLog log = new AdminLog(mongo);
        drafts = new ContentDrafts(mongo, log);
        media = new MediaService(new ContentConfig(ContentConfig.TEST, store), mongo, log, mock(PrivateFiles.class));
        serverOne = server(ContentConfig.TEST);
        serverTwo = server(ContentConfig.TEST);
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

    /** Looks at the preview and presses Publish. */
    private static Published publish (ContentPublisher server, String note) {
        return server.publish(server.preview().drafts(), note);
    }

    private static Published back (ContentPublisher server, Integer to) {
        return server.goBack(server.state().getLive(), to);
    }

    private ContentPublisher server (String channel) {
        return new ContentPublisher(new ContentConfig(channel, store), drafts, mongo, new AdminLog(mongo), phones,
                Clock.fixed(Instant.parse("2027-01-10T12:00:00Z"), ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    @Test
    void publishThenOnePressToGoBack () throws Exception {
        assertEquals(1, publish(serverOne, "first").version());
        JsonNode first = manifest();
        price(50);
        Published second = publish(serverTwo, "dearer");
        assertEquals(List.of("One: 45 credits becomes 50"), second.changes());
        assertNotEquals(first.get("files").get("catalog"), manifest().get("files").get("catalog"));
        assertEquals(first.get("files").get("home"), manifest().get("files").get("home"), "an unchanged file keeps its name");
        assertEquals(50, credits());

        Published back = back(serverOne, null);
        assertEquals(1, back.version());
        assertTrue(back.onPhones());
        assertEquals(first.get("files"), manifest().get("files"));
        assertTrue(manifest().get("serial").asLong() > second.serial(), "a phone must see that this is newer");
        assertEquals(45, credits());
        // The server itself also uses the old price again
        assertEquals(45, new LiveContent(serverTwo).effect("one").orElseThrow().effect().getCredits());
        // The forgotten draft is announced before it could go out again
        assertEquals(List.of("One: 45 credits becomes 50"), serverOne.preview().changes());
        assertThrows(Error.class, () -> back(serverOne, null), "nothing is older than version 1");
    }

    @Test
    void goesBackStepByStepAndToAChosenVersion () throws Exception {
        for (int price = 45; price <= 49; price++) {
            price(price);
            publish(serverOne, "");
        }
        assertEquals(4, back(serverOne, null).version());
        assertEquals(2, back(serverOne, 2).version());
        assertThrows(Error.class, () -> back(serverOne, 99));
        assertThrows(Error.class, () -> back(serverOne, 2), "it is live already");
        assertEquals(4, back(serverOne, 4).version(), "forward again, because it was live before");
        assertEquals(2, back(serverOne, null).version());
        assertEquals(1, back(serverOne, null).version());
        assertEquals(6, publish(serverOne, "").version());
        assertEquals(1, back(serverOne, null).version());
        assertEquals(45, credits());
    }

    @Test
    void whatIsWrongDoesNotReachPhones () throws Exception {
        publish(serverOne, "");
        JsonNode before = manifest();
        price(10);
        Error refused = assertThrows(Error.class, () -> publish(serverOne, ""));
        assertTrue(refused.getMessage().contains("Effect one: only") && refused.getMessage().contains("is left at 10 credits"));
        assertEquals(before, manifest());
        price(45);
        assertFalse(publish(serverOne, "").changed(), "nothing changed, so there is no new version");
        assertEquals(1, serverOne.versions().size());
    }

    @Test
    void switchesWorkAtOnceAndSurviveGoingBack () throws Exception {
        LiveContent live = new LiveContent(serverTwo);
        publish(serverOne, "");
        price(50);
        publish(serverOne, "");
        serverOne.turn("effects", "two", false);
        assertEquals("[\"two\"]", manifest().get("off").toString());
        assertTrue(live.effect("two").isEmpty());
        back(serverOne, null);
        assertEquals("[\"two\"]", manifest().get("off").toString());
        serverOne.turn("effects", "two", true);
        assertTrue(live.effect("two").isPresent());

        serverOne.turn("models", "mover", false);
        assertEquals("[\"four\"]", manifest().get("off").toString());
        assertEquals("[\"mover\"]", manifest().get("offModels").toString());
        assertThrows(Error.class, () -> serverOne.turn("effects", "gone", false));
    }

    @Test
    void aModelForOwnIdeas () throws Exception {
        ObjectNode json = Fixture.with(Fixture.json(), "/models/0/ready", "true");
        drafts.save(json);
        LiveContent live = new LiveContent(serverTwo);
        String shown = json.at("/models/0/id").asText();
        assertTrue(live.model(shown).isEmpty(), "nothing is live yet");
        publish(serverOne, "");
        assertEquals(1, live.model(shown).orElseThrow().version());
        assertEquals(shown, live.model(shown).orElseThrow().model().getId());
        assertTrue(live.model("nobody").isEmpty());
        serverOne.turn("models", shown, false);
        assertTrue(live.model(shown).isEmpty());
        serverOne.turn("models", shown, true);
        assertTrue(live.model(shown).isPresent());

        drafts.save(Fixture.with(json, "/models/0/shown", "false"));
        publish(serverOne, "");
        assertTrue(live.model(shown).isEmpty(), "only for effects");
    }

    @Test
    void changedLinksAndAdsAreNamed () throws Exception {
        publish(serverOne, "");
        ObjectNode json = Fixture.with(Fixture.json(), "/store/links/help", "\"https://example.com/more\"");
        drafts.save(json);
        assertEquals(List.of("The links to our pages changed"), serverOne.preview().changes());
        drafts.save(Fixture.with(json, "/store/ads/home", "false"));
        assertEquals(List.of("The links to our pages changed", "Where phones show ads changed"), serverOne.preview().changes());
        drafts.save(Fixture.with(json, "/store/title", "\"More credits\""));
        assertTrue(serverOne.preview().changes().contains("What phones show of the packs or models changed"));
    }

    @Test
    void theBackupTakesOverWhenAModelIsOff () throws Exception {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/1/recipe/backup", "[{\"model\":\"second-painter\",\"tier\":\"normal\",\"prompt\":\"x\",\"images\":[\"photo\"]}]");
        ObjectNode second = json.at("/models/0").deepCopy();
        json.withArray("models").add(second.put("id", "second-painter"));
        drafts.save(json);
        publish(serverOne, "");
        serverOne.turn("models", "painter", false);
        assertEquals("[\"one\",\"three\"]", manifest().get("off").toString());
        assertEquals("second-painter", new LiveContent(serverOne).effect("two").orElseThrow().steps().getFirst().getModel());
    }

    @Test
    void manyPressesAtOnceGiveOneVersion () throws Exception {
        List<Callable<Published>> presses = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ContentPublisher server = i % 2 == 0 ? serverOne : serverTwo;
            presses.add(() -> publish(server, ""));
        }
        List<Published> done = run(presses);
        assertEquals(1, done.stream().filter(Published::changed).count());
        assertEquals(serverOne.state().getLive(), manifest().get("version").asInt());

        for (int price = 50; price < 54; price++) {
            price(price);
            publish(serverOne, "");
        }
        int from = serverOne.state().getLive();
        List<Callable<Published>> backs = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            backs.add(() -> serverTwo.goBack(from, null));
        }
        assertEquals(1, run(backs).size(), "a double press must not go back two versions");
        assertThrows(Error.class, () -> serverOne.goBack(from, null), "nor a second press a moment later");
        assertEquals(52, credits());
    }

    @Test
    void switchesPressedTogetherAllCount () throws Exception {
        publish(serverOne, "");
        List<Callable<Published>> presses = new ArrayList<>();
        for (String effect : List.of("one", "two", "three", "four")) {
            presses.add(() -> serverOne.turn("effects", effect, false));
            presses.add(() -> serverTwo.turn("models", "mover", false));
        }
        assertEquals(8, run(presses).size());
        assertEquals("[\"four\",\"one\",\"three\",\"two\"]", manifest().get("off").toString());
        assertEquals(serverOne.state().getSerial(), manifest().get("serial").asLong());
    }

    @Test
    void aFailingStorageNeverLeavesPhonesWithHalfAVersion () throws Exception {
        publish(serverOne, "");
        JsonNode before = manifest();
        price(50);
        store.failsFor = "catalog-";
        assertThrows(IllegalStateException.class, () -> publish(serverOne, ""));
        assertEquals(before, manifest());
        assertEquals(1, serverOne.state().getLive());

        store.failsFor = "manifest";
        assertFalse(publish(serverOne, "").onPhones());
        assertEquals(before, manifest());
        store.failsFor = null;
        serverTwo.repair();
        assertEquals(50, credits());

        Files.writeString(folder.resolve("public/content-test/ios/1/manifest.json"), "broken");
        serverTwo.repair();
        assertEquals(50, credits());
    }

    @Test
    void goingBackBringsLostFilesBack () throws Exception {
        publish(serverOne, "");
        Path file = folder.resolve("public").resolve(manifest().get("files").get("catalog").asText());
        price(50);
        publish(serverOne, "");
        Files.delete(file);
        back(serverOne, null);
        assertEquals(45, credits());
    }

    @Test
    void theLiveChannelRefusesUntestedEffectsAndIsSeparate () throws Exception {
        publish(serverOne, "");
        ContentPublisher real = server(ContentConfig.LIVE);
        assertThrows(Error.class, () -> publish(real, ""));
        assertFalse(Files.exists(folder.resolve("public/content")));
        for (String effect : List.of("one", "two", "three", "four")) {
            drafts.approve(effect, new LiveContent(serverOne).effect(effect).orElseThrow().recipe());
        }
        assertEquals(1, publish(real, "").version());
        // Saving the same recipe keeps the approval, another prompt does not. Nobody can send the mark along.
        drafts.save(Fixture.json());
        assertTrue(real.preview().errors().isEmpty());
        drafts.save(Fixture.with(Fixture.json(), "/effects/1/recipe/steps/0/prompt", "\"other\""));
        assertEquals(1, real.preview().errors().size());
    }

    @Test
    void onlyTheRecipeThatWasSeenCanBeApproved () {
        publish(serverOne, "");
        String seen = new LiveContent(serverOne).effect("two").orElseThrow().recipe();
        drafts.save(Fixture.with(Fixture.json(), "/effects/1/recipe/steps/0/prompt", "\"nobody has seen this\""));
        assertThrows(Error.class, () -> drafts.approve("two", seen));
        drafts.save(Fixture.with(Fixture.json(), "/models/0/shapes/0/label", "\"Other words\""));
        drafts.approve("two", seen);
    }

    @Test
    void publishSendsOnlyWhatWasLookedAt () throws Exception {
        String seen = serverOne.preview().drafts();
        price(50);
        assertThrows(Error.class, () -> serverOne.publish(seen, ""));
        assertEquals(0, serverOne.state().getLive());
        publish(serverOne, "");
        assertEquals(50, credits());
    }

    @Test
    void aNewDanceClipWaitsForPublishAndGoesBackToo () throws Exception {
        media.save("ref/dance", Fixture.file("fast.mp4"), null, null);
        ObjectNode json = Fixture.with(Fixture.json(), "/models/1/clipField", "\"video_url\"");
        drafts.save(Fixture.with(json, "/effects/3/recipe/steps/0/clip", "\"ref/dance\""));
        publish(serverOne, "");
        LiveContent live = new LiveContent(serverTwo);
        String first = live.effect("four").orElseThrow().clips().get("ref/dance");
        media.save("ref/dance", Fixture.file("five-seconds.mp4"), null, null);
        assertEquals(first, live.effect("four").orElseThrow().clips().get("ref/dance"));
        assertEquals(List.of("Four: its prompt, steps or dance clip changed"), serverOne.preview().changes());
        publish(serverOne, "");
        assertNotEquals(first, live.effect("four").orElseThrow().clips().get("ref/dance"));
        back(serverOne, null);
        assertEquals(first, live.effect("four").orElseThrow().clips().get("ref/dance"));
    }

    /** The clip comes from the phone, so there is no file of ours to look for. */
    @Test
    void anEffectWithAClipOfTheUser () throws Exception {
        drafts.save(Fixture.withClip());
        assertEquals(List.of(), serverOne.preview().errors());
        publish(serverOne, "");
        LiveContent.LiveEffect four = new LiveContent(serverTwo).effect("four").orElseThrow();
        assertEquals("moves", four.steps().getFirst().getClip());
        assertEquals(Map.of(), four.clips());
        assertEquals(four.recipe(), new DraftContent(drafts).effect("four").orElseThrow().recipe(), "it can be tested before it is live");
        assertEquals(List.of(), serverOne.preview().changes());
        media.save("ref/dance", Fixture.file("fast.mp4"), null, null);
        ObjectNode ours = Fixture.with(Fixture.withClip(), "/effects/3/recipe/steps/0/clip", "\"ref/dance\"");
        drafts.save(Fixture.with(ours, "/effects/3/form/2", "null"));
        assertTrue(serverOne.preview().changes().contains("Four: its prompt, steps or dance clip changed"), serverOne.preview().changes()::toString);
    }

    /** One effect with everything new: it can be published, and phones get what they need and no more. */
    @Test
    void everythingThatCameLaterIsInTheFiles () throws Exception {
        ObjectNode json = Fixture.with(Fixture.withClip(), "/home/seasons", "[{\"id\":\"winter\",\"name\":\"Winter\",\"windows\":["
                + "{\"from\":\"2027-01-01T00:00\",\"to\":\"2027-03-01T00:00\"},{\"from\":\"2027-06-01T00:00\",\"to\":\"2027-08-01T00:00\",\"countries\":[\"AU\"]}]}]");
        Fixture.with(json, "/effects/3/form/1/options/0/seconds", "5");
        Fixture.with(json, "/effects/3/form/1/options/1/seconds", "5");
        Fixture.with(json, "/effects/3/checks", "[\"strict\"]");
        Fixture.with(json, "/effects/0/still", "true");
        Fixture.with(json, "/home/sections/2/data/items/-", "\"four\"");
        Fixture.with(json, "/home/sections/-", "{\"id\":\"britain\",\"type\":\"latest\",\"data\":{\"title\":\"Yours\"},\"show\":{\"countries\":[\"GB\"]}}");
        drafts.save(json);
        publish(serverOne, "");
        assertFalse(catalog().path("four").has("season"));
        assertEquals(List.of(), serverOne.preview().changes());

        drafts.save(Fixture.with(Fixture.with(json, "/effects/3/season", "\"winter\""), "/home/sections/3/data/items/-", "\"one\""));
        assertTrue(serverOne.preview().changes().contains("Four: the season when it is shown changed"), serverOne.preview().changes()::toString);
        publish(serverOne, "");
        JsonNode four = catalog().path("four");
        assertEquals("[{\"from\":\"2027-01-01T00:00\",\"to\":\"2027-03-01T00:00\"},{\"from\":\"2027-06-01T00:00\",\"to\":\"2027-08-01T00:00\",\"countries\":[\"AU\"]}]",
                four.path("season").toString());
        assertEquals(5, four.at("/form/1/options/0/seconds").asInt());
        assertTrue(four.at("/form/3/optional").isBoolean() && !four.at("/form/3/optional").asBoolean(), "a missing one would be an ordinary switch");
        assertTrue(catalog().at("/one/still").asBoolean());
        assertFalse(catalog().path("two").has("still"));
        assertFalse(catalog().toString().contains("checks") || catalog().toString().contains("strict"));
        assertEquals("[\"GB\"]", ContentJson.read(serverOne.version(serverOne.state().getLive()).getFiles().get("home").getJson()).at("/sections/5/show/countries").toString());
    }

    private JsonNode catalog () {
        return ContentJson.read(serverOne.version(serverOne.state().getLive()).getFiles().get("catalog").getJson()).path("effects");
    }

    @Test
    void newMusicWaitsForPublishAndGoesBackToo () throws Exception {
        media.save("ref/dance", Fixture.file("fast.mp4"), null, null);
        ObjectNode json = Fixture.with(Fixture.with(Fixture.json(), "/models/1/clipField", "\"video_url\""), "/effects/3/recipe/steps/0/clip", "\"ref/dance\"");
        drafts.save(json);
        publish(serverOne, "");
        drafts.save(Fixture.with(json, "/effects/3/recipe/music", "\"ref/music/beat\""));
        assertTrue(new DraftContent(drafts).effect("four").isEmpty(), "its music is not there");
        assertFalse(serverOne.preview().errors().isEmpty());
        assertEquals("This file has no sound. Music must be an MP4 with sound",
                assertThrows(Error.class, () -> media.save("ref/music/beat", Fixture.file("fast.mp4"), null, null)).getMessage());
        media.save("ref/music/beat", Fixture.file("music-440.mp4"), null, null);
        assertEquals(List.of("Four: its music changed"), serverOne.preview().changes());
        publish(serverOne, "");
        LiveContent live = new LiveContent(serverTwo);
        String first = live.effect("four").orElseThrow().clips().get("ref/music/beat");
        media.save("ref/music/beat", Fixture.file("music-660.mp4"), null, null);
        assertEquals(List.of("Four: its music changed"), serverOne.preview().changes());
        assertEquals(first, live.effect("four").orElseThrow().clips().get("ref/music/beat"));
        publish(serverOne, "");
        assertNotEquals(first, live.effect("four").orElseThrow().clips().get("ref/music/beat"));
        back(serverOne, null);
        assertEquals(first, live.effect("four").orElseThrow().clips().get("ref/music/beat"));
    }

    /** Phones get the same files, but the server works in another way. */
    @Test
    void onlyTheChecksOfAnEffectChanged () throws Exception {
        publish(serverOne, "");
        JsonNode before = manifest().get("files");
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/checks", "[\"strict\"]"));
        assertEquals(List.of("One: its checks changed"), serverOne.preview().changes());
        publish(serverOne, "");
        assertEquals(before, manifest().get("files"));
        assertEquals(List.of("strict"), new LiveContent(serverTwo).effect("one").orElseThrow().effect().getChecks());
        assertEquals(List.of(), serverOne.preview().changes());
    }

    @Test
    void correctingAnyFieldOfAModelCanBePublished () {
        publish(serverOne, "");
        for (String field : List.of("photoField", "endField", "resultField")) {
            drafts.save(Fixture.with(Fixture.json(), "/models/0/" + field, "\"corrected\""));
            assertEquals(List.of("Model Painter: it changed"), publish(serverOne, "").changes(), field);
        }
        drafts.save(Fixture.with(Fixture.with(Fixture.json(), "/effects/0/credits", "50"), "/effects/0/title", "\"Uno\""));
        assertTrue(serverOne.preview().changes().size() >= 3, "a new title is not hidden behind a new price: " + serverOne.preview().changes());
    }

    @Test
    void anEffectThatWasSwitchedOffStaysOffAfterItIsTakenOut () throws Exception {
        publish(serverOne, "");
        serverOne.turn("effects", "two", false);
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/1/ready", "false");
        Fixture.with(json, "/home/sections/2/data/items", "[\"one\",\"four\"]");
        drafts.save(Fixture.with(json, "/home/sections/4/data/items", "[\"three\",\"one\"]"));
        publish(serverOne, "");
        assertEquals("[\"two\"]", manifest().get("off").toString());

        // Not live any more, but the way back is open, or it would stay in the list for good
        assertThrows(Error.class, () -> serverOne.turn("effects", "two", false));
        serverOne.turn("effects", "two", true);
        assertEquals("[]", manifest().get("off").toString());
        assertThrows(Error.class, () -> serverOne.turn("effects", "two", true));
    }

    @Test
    void theChangesNameFestivalsAndGroups () {
        publish(serverOne, "");
        ObjectNode json = Fixture.with(Fixture.json(), "/campaigns/0/ready", "true");
        String name = json.at("/campaigns/0/name").asText();
        drafts.save(json);
        assertTrue(serverOne.preview().changes().contains("Festival " + name + ": new"), serverOne.preview().changes().toString());
        publish(serverOne, "");
        drafts.save(Fixture.with(json, "/campaigns/0/look/animation", "\"snow\""));
        assertEquals(List.of("Festival " + name + ": its days or its look changed"), serverOne.preview().changes());
        // Its sections go where it goes, so they need no line of their own
        drafts.save(Fixture.with(Fixture.with(json, "/campaigns/0/look/animation", "null"), "/campaigns/0/look/animation", "\"none\""));
        publish(serverOne, "");
        drafts.save(Fixture.with(json, "/campaigns/0/countries", "[\"GB\",\"IE\"]"));
        assertEquals(List.of("Festival " + name + ": it is now shown in GB, IE"), serverOne.preview().changes());
        publish(serverOne, "");
        drafts.save(Fixture.with(json, "/campaigns/0/countries", "null"));
        assertEquals(List.of("Festival " + name + ": it is now shown in all countries"), serverOne.preview().changes());
        drafts.save(Fixture.with(json, "/campaigns/0/sections/0/show", "{\"who\":[\"new\"]}"));
        String section = json.at("/campaigns/0/sections/0/id").asText();
        assertTrue(serverOne.preview().changes().contains("Home: section " + section + ": when, where or to whom it is shown changed"), serverOne.preview().changes().toString());
        drafts.save(Fixture.with(json, "/campaigns/0/ready", "false"));
        assertTrue(serverOne.preview().changes().contains("Festival " + name + ": gone"), serverOne.preview().changes().toString());
        drafts.save(Fixture.with(json, "/campaigns/0/ready", "true"));
        publish(serverOne, "");

        String group = json.at("/effects/0/group").asText();
        json.withArray("effects").forEach(effect -> {
            if (group.equals(effect.path("group").asText())) {
                ((ObjectNode) effect).put("group", "Renamed");
            }
        });
        for (int i = 0; i < json.at("/home/groups").size(); i++) {
            if (group.equals(json.at("/home/groups/" + i).asText())) {
                Fixture.with(json, "/home/groups/" + i, "\"Renamed\"");
            }
        }
        long count = json.withArray("effects").findValuesAsText("group").stream().filter("Renamed"::equals).count();
        drafts.save(json);
        assertEquals(List.of("Now in the group Renamed: " + count + " effects", "Home: the groups changed: Renamed is new, " + group + " is gone"),
                serverOne.preview().changes());
    }

    private void withAFreePicture () {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/1/free", "true");
        ObjectNode cheap = json.at("/models/0").deepCopy();
        ((ObjectNode) cheap.at("/tiers/0")).put("costMicros", 10000);
        json.withArray("models").add(cheap.put("id", "cheap"));
        drafts.save(Fixture.with(json, "/effects/1/recipe/free", "[{\"model\":\"cheap\",\"tier\":\"normal\",\"prompt\":\"x\",\"images\":[\"photo\"]}]"));
        publish(serverOne, "");
    }

    @Test
    void theFreePictureStopsWhenItsModelIsOff () throws Exception {
        when(phones.isOn()).thenReturn(true);
        withAFreePicture();
        assertEquals("[]", manifest().get("offFree").toString());
        assertTrue(serverOne.offersFree());
        LiveContent live = new LiveContent(serverOne);
        assertEquals(1, live.effect("two").orElseThrow().free().size());
        serverOne.turn("models", "cheap", false);
        assertEquals("[\"two\"]", manifest().get("offFree").toString());
        assertEquals("[]", manifest().get("off").toString());
        assertEquals(0, live.effect("two").orElseThrow().free().size());
        assertFalse(serverOne.offersFree());
        serverOne.turn("models", "cheap", true);
        assertTrue(serverOne.offersFree());
        serverOne.turn("effects", "two", false);
        assertFalse(serverOne.offersFree());
    }

    @Test
    void nobodyIsOfferedAFreePictureWhileItIsOff () throws Exception {
        assertFalse(serverOne.offersFree(), "nothing is live");
        withAFreePicture();
        assertEquals("[\"two\"]", manifest().get("offFree").toString());
        assertFalse(serverOne.offersFree());
        // Switched on with a restart: the manifest follows by itself
        when(phones.isOn()).thenReturn(true);
        serverTwo.repair();
        assertEquals("[]", manifest().get("offFree").toString());
        assertTrue(serverTwo.offersFree());
    }

    @Test
    void theFreePictureSwitchedOffForEverybody () throws Exception {
        when(phones.isOn()).thenReturn(true);
        withAFreePicture();
        LiveContent live = new LiveContent(serverTwo);
        serverOne.turn("free", false);
        assertEquals("[\"two\"]", manifest().get("offFree").toString());
        assertEquals("[]", manifest().get("off").toString(), "for credits it can still be made");
        assertFalse(serverTwo.offersFree());
        assertEquals(0, live.effect("two").orElseThrow().free().size());
        serverTwo.turn("free", true);
        assertEquals("[]", manifest().get("offFree").toString());
        assertTrue(serverOne.offersFree());
        assertEquals(1, live.effect("two").orElseThrow().free().size());
    }

    @Test
    void makingCanBeSwitchedOffAlsoBeforeTheFirstPublish () throws Exception {
        assertFalse(new LiveContent(serverOne).isMakingOff());
        ContentState state = serverOne.turn("making", false);
        assertTrue(state.isOffMaking());
        assertTrue(new LiveContent(serverTwo).isMakingOff());
        assertFalse(Files.exists(folder.resolve("public/content-test/ios/1/manifest.json")), "nothing is live");
        assertEquals(1, publish(serverOne, "").version());
        assertTrue(serverOne.state().isOffMaking(), "a Publish switches nothing on");
        price(50);
        publish(serverOne, "");
        back(serverOne, null);
        assertTrue(serverOne.state().isOffMaking());

        long serial = serverOne.state().getSerial();
        assertFalse(serverOne.turn("making", true).isOffMaking());
        assertEquals(serial + 1, manifest().get("serial").asLong());
        assertThrows(Error.class, () -> serverOne.turn("everything", false));
        assertThrows(Error.class, () -> new ContentPublisher(new ContentConfig(ContentConfig.TEST, null), drafts, mongo, new AdminLog(mongo), phones).turn("ads", false));
        assertEquals(List.of("switch off test making", "switch on test making"), mongo.findAll(AdminLogEntry.class).stream()
                .filter(line -> line.getAction().startsWith("switch")).map(line -> line.getAction() + " " + line.getDetail()).toList());
    }

    /** The credits page as a phone reads it, after it checked the file against its name. */
    private JsonNode creditsPage () throws IOException {
        String key = manifest().get("files").get("store").asText();
        byte[] body = Files.readAllBytes(folder.resolve("public").resolve(key));
        assertTrue(key.endsWith("-" + ContentJson.hash(body) + ".json"));
        return ContentJson.read(new String(body));
    }

    @Test
    void withoutAdsPhonesGetAnotherCreditsPage () throws Exception {
        publish(serverOne, "");
        JsonNode files = manifest().get("files"), page = creditsPage();
        assertTrue(page.has("ads"));

        store.failsFor = "/store-";
        assertTrue(serverOne.turn("ads", false).isOffAds());
        assertEquals(files, manifest().get("files"), "never a name without its file");
        store.failsFor = null;
        serverTwo.repair();
        assertEquals(((ObjectNode) page.deepCopy()).without("ads"), creditsPage(), "all else is the same");
        assertEquals(files.get("home"), manifest().get("files").get("home"));
        assertEquals(files.get("catalog"), manifest().get("files").get("catalog"));

        // Another Publish and going back do not bring them back
        price(50);
        publish(serverOne, "");
        assertFalse(creditsPage().has("ads"));
        back(serverTwo, null);
        assertFalse(creditsPage().has("ads"));
        assertTrue(serverOne.preview().changes().stream().noneMatch(change -> change.toLowerCase().contains("ads")), "a switch is no change of the content");
        serverTwo.turn("ads", true);
        assertEquals(files, manifest().get("files"));
    }

    /** Phones only hear of it while it is off. */
    @Test
    void theOkSheetCanBeSwitchedOff () throws Exception {
        assertTrue(serverOne.turn("consent", false).isOffConsent());
        publish(serverOne, "");
        JsonNode off = manifest();
        assertTrue(off.get("offConsent").isBoolean() && off.get("offConsent").asBoolean());
        price(50);
        publish(serverOne, "");
        back(serverTwo, null);
        assertTrue(manifest().get("offConsent").asBoolean(), "it stays off after a Publish and after going back");

        long serial = manifest().get("serial").asLong();
        assertFalse(serverTwo.turn("consent", true).isOffConsent());
        assertFalse(manifest().has("offConsent"));
        assertEquals(serial + 1, manifest().get("serial").asLong());
        assertEquals(off.get("files"), manifest().get("files"));
    }

    private static Integer packCredits (MongoTemplate mongo, String productId) {
        return new Packs(mongo).credits(productId);
    }

    private void packs (String first, int credits) {
        drafts.save(Fixture.with(Fixture.with(Fixture.json(), "/store/packs/0/productId", "\"" + first + "\""), "/store/packs/0/credits", String.valueOf(credits)));
    }

    @Test
    void aPackThatLeftThePageStillCounts () {
        assertNull(packCredits(mongo, "p7"));
        packs("p7", 150);
        assertNull(packCredits(mongo, "p7"), "a draft is no promise");
        publish(serverOne, "");
        packs("p8", 160);
        publish(serverOne, "");
        assertEquals(List.of(150, 160, 140), List.of(packCredits(mongo, "p7"), packCredits(mongo, "p8"), packCredits(mongo, "p1")));

        // The old table cannot change what a published pack gives, but still answers for the others
        mongo.getCollection("packages").insertMany(List.of(new Document("packageId", "p7").append("credits", 9).append("deleted", false),
                new Document("packageId", "gone").append("credits", 9).append("deleted", true),
                new Document("packageId", "empty").append("deleted", false)));
        assertEquals(150, packCredits(mongo, "p7"));
        assertNull(packCredits(mongo, "gone"));
        assertNull(packCredits(mongo, "empty"));
        assertNull(packCredits(mongo, null));
    }

    @Test
    void aPublishedPackNeverChangesItsCredits () {
        packs("p7", 150);
        publish(serverOne, "");
        packs("p8", 160);
        publish(serverOne, "");
        packs("p7", 151);
        assertTrue(serverOne.preview().errors().getFirst().contains("the page promises 151 credits, but the server gives 150"), serverOne.preview().errors()::toString);
        assertThrows(Error.class, () -> publish(serverOne, ""));
        assertEquals(150, packCredits(mongo, "p7"));
    }

    @Test
    void whatTheLiveCreditsPageSells () {
        assertEquals(List.of(), serverOne.livePacks());
        packs("p7", 150);
        assertEquals(List.of(), serverOne.livePacks(), "a draft sells nothing");
        publish(serverOne, "");
        packs("p8", 160);
        assertEquals("p7", serverOne.livePacks().getFirst().getProductId());
        assertEquals(150, serverOne.livePacks().getFirst().getCredits());
        assertEquals(drafts.read().store().getPacks().size(), serverOne.livePacks().size());
        assertTrue(serverOne.livePacks().stream().allMatch(pack -> pack.getUsdCents() > 0));
    }

    /** A cheap offer pack would make every effect too cheap for the 60% rule, if it counted there. */
    @Test
    void offerPacksDoNotCountForThePricesOfEffects () {
        publish(serverOne, "");
        Map<String, Integer> margins = serverOne.preview().margins();
        OfferDesk desk = new OfferDesk(mongo, serverOne, new Packs(mongo), new AdminLog(mongo));
        Pack normal = serverOne.livePacks().getFirst();
        desk.save(new OfferRequest().setPairs(List.of(new Pair(normal.getProductId(), "cheap", normal.getUsdCents() - 1))));
        mongo.updateFirst(new Query(), Update.update("pairs.0.usdCents", 1), OfferSettings.class);
        assertEquals(normal.getCredits(), packCredits(mongo, "cheap"));
        assertEquals(margins, serverOne.preview().margins());
        price(50);
        assertTrue(publish(serverOne, "").changed());
    }

    /** Somebody else publishes the pack with another number after we looked at the drafts. */
    @Test
    void ofTwoNumbersForOnePackOnlyOneGetsLive () {
        packs("p7", 150);
        ContentDrafts slow = new ContentDrafts(mongo, new AdminLog(mongo)) {
            @Override
            public Content read () {
                Content content = super.read();
                mongo.save(new PackHistory().setId("p7").setCredits(151));
                return content;
            }
        };
        ContentPublisher server = new ContentPublisher(new ContentConfig(ContentConfig.TEST, store), slow, mongo, new AdminLog(mongo), phones);
        String seen = drafts.read().fingerprint();
        assertTrue(assertThrows(Error.class, () -> server.publish(seen, "")).getMessage().contains("gives 151 credits for ever"));
        assertEquals(0, server.state().getLive());
    }

    @Test
    void aPictureThatIsNotInTheStorageStopsThePublish () throws Exception {
        String poster = ContentJson.read(serverOne.preview().files().get("catalog")).at("/effects/one/media/poster").asText();
        Files.delete(folder.resolve("public").resolve(poster));
        Error refused = assertThrows(Error.class, () -> publish(serverOne, ""));
        assertTrue(refused.getMessage().contains(poster), refused.getMessage());
        assertEquals(0, serverOne.state().getLive());
    }

    @Test
    void nothingIsSavedWhenOnePartIsWrong () {
        price(50);
        for (String wrong : List.of("{\"effects\":[{\"id\":\"one\",\"credits\":60},{\"id\":\"Bad Id\"}]}", "{\"effects\":[{\"id\":\"one\",\"credits\":60}],\"pages\":[]}",
                "{\"effects\":[{\"id\":\"one\",\"credits\":60}],\"home\":{\"title\":\"x\"}}", "{\"effects\":[{\"id\":\"one\",\"recipe\":{\"texts\":{\"$where\":{}}}}]}",
                "{\"effects\":[{\"id\":\"one\",\"recipe\":{\"steps\":[{\"settings\":{\"a.b\":1}}]}}]}", "[]", "{}")) {
            assertThrows(Error.class, () -> drafts.save(ContentJson.read(wrong)), wrong);
        }
        assertEquals(50, mongo.findById("one", Effect.class).getCredits());
        assertEquals(5, mongo.findById(HomeLayout.HOME, HomeLayout.class).getSections().size());
    }

    @Test
    void refusesMediaThatWouldMakeTheAppSlowOrIsNotMedia () throws Exception {
        assertRefused("fast start", "fx/one/loop", Fixture.file("slow-start.mp4"), null);
        assertRefused("longer than 3 seconds", "fx/one/loop", Fixture.file("five-seconds.mp4"), null);
        assertRefused("blurred version", "fx/one/poster", Fixture.file("small.webp"), null);
        assertRefused("WebP picture or an MP4", "fx/one/poster", "<html>".repeat(20).getBytes(), BLUR);
        assertRefused("WebP picture or an MP4", "fx/one/poster", new byte[0], BLUR);
        assertRefused("must look like", "../../etc/passwd", Fixture.file("small.webp"), BLUR);
        assertRefused("must look like", "fx/one/../two", Fixture.file("small.webp"), BLUR);
        byte[] heavy = java.util.Arrays.copyOf(Fixture.file("small.webp"), 90 * 1024);
        assertRefused("the most is 80 KB", "fx/one/poster", heavy, BLUR);
        byte[] cut = java.util.Arrays.copyOf(Fixture.file("fast.mp4"), 600);
        assertRefused("WebP picture or an MP4", "fx/one/loop", cut, null);

        var clip = media.save("fx/one/loop", Fixture.file("fast.mp4"), null, null);
        assertEquals("90x160 1000", clip.getWidth() + "x" + clip.getHeight() + " " + clip.getMillis());
        media.save("ref/dance/happy", Fixture.file("fast.mp4"), null, null);
        assertFalse(Files.exists(folder.resolve("public/private")), "private clips are not where the CDN reads");
        try (var files = Files.walk(folder.resolve("private"))) {
            assertEquals(1, files.filter(Files::isRegularFile).count());
        }
    }

    private void assertRefused (String expected, String name, byte[] body, String blur) {
        Error error = assertThrows(Error.class, () -> media.save(name, body, blur, null));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    private void price (int credits) {
        drafts.save(Fixture.with(Fixture.json(), "/effects/0/credits", String.valueOf(credits)));
    }

    private JsonNode manifest () throws IOException {
        return ContentJson.read(Files.readString(folder.resolve("public/content-test/ios/1/manifest.json")));
    }

    /** What a phone would show, after it checked the file against its name. */
    private int credits () throws IOException {
        String key = manifest().get("files").get("catalog").asText();
        byte[] body = Files.readAllBytes(folder.resolve("public").resolve(key));
        assertTrue(key.endsWith("-" + ContentJson.hash(body) + ".json"));
        return ContentJson.read(new String(body)).at("/effects/one/credits").asInt();
    }

    /** @return the answers of those that were not refused */
    private static <T> List<T> run (List<Callable<T>> calls) throws InterruptedException {
        List<T> done = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            for (Future<T> call : pool.invokeAll(calls)) {
                try {
                    done.add(call.get());
                } catch (java.util.concurrent.ExecutionException e) {
                    assertEquals(Error.class, e.getCause().getClass(), String.valueOf(e.getCause()));
                }
            }
        }
        return done;
    }
}
