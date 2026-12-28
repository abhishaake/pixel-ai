package com.av.pixel.library;

import com.av.pixel.accounts.Codes;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.ImageFlag;
import com.av.pixel.dao.LikeGenerationMap;
import com.av.pixel.dao.NotificationHistory;
import com.av.pixel.dao.PromptImage;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dao.VideoEffectJob;
import com.av.pixel.dto.NotificationDTO;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.enums.VideoEffectJobStatusEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.service.S3Service;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;

import static com.av.pixel.credits.MoneyBench.atOnce;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class OldItemsMongoTest {

    private static final String BUCKET = "https://old.s3.test/";
    private static final String REFUSED = "image_not_safe_logo.jpeg";

    private MongoClient client;
    private MongoTemplate mongo;
    private OldItems items;
    private final TreeSet<String> files = new TreeSet<>();
    /** This one cannot be deleted right now */
    private String stuck;

    @BeforeEach
    void setUp () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        S3Service s3 = mock(S3Service.class);
        when(s3.getPublicUrl(anyString())).thenAnswer(call -> BUCKET + call.getArgument(0));
        when(s3.listFiles(anyString())).thenAnswer(call -> files.stream().filter(key -> key.startsWith(call.getArgument(0))).toList());
        doAnswer(call -> {
            synchronized (files) {
                if (call.getArgument(0).equals(stuck)) {
                    throw new IllegalStateException("storage is away");
                }
                files.remove(call.<String>getArgument(0));
                return null;
            }
        }).when(s3).deleteFile(anyString());
        items = new OldItems(mongo, s3, new Codes(mongo));
        new LibraryIndexes(mongo).create();
        files.add(REFUSED);
    }

    @AfterEach
    void tearDown () {
        mongo.getDb().drop();
        client.close();
    }

    private String file (String key) {
        files.add(key);
        return BUCKET + key;
    }

    private PromptImage image (int number, String key) {
        return new PromptImage().setImageId(number).setUrl(file(key + ".png")).setThumbnail(file(key + "_thumbnail.png")).setSafeImage(true);
    }

    private Generations pictures (String userCode, String key, int count) {
        List<PromptImage> images = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            images.add(image(i, userCode + "_" + key + i));
        }
        return mongo.insert(new Generations().setUserCode(userCode).setImages(images).setUserPrompt("SECRET-PROMPT").setResolution("1024x768").setPrivateImage(false)
                .setCharacterRefImageUrl(file(userCode + "_ref_" + key)));
    }

    private Generations video (String userCode, String key) {
        return mongo.insert(new Generations().setUserCode(userCode).setVideoEffect(true).setUserPrompt("Fairy Wings").setResolution("720p")
                .setImages(List.of(new PromptImage().setImageId(1).setUrl(file(userCode + "_" + key + ".mp4")).setThumbnail(file(userCode + "_" + key + "_thumbnail.jpg")).setSafeImage(true)))
                .setCharacterRefImageUrl(file(userCode + "_ref_" + key)));
    }

    private static String id (Generations row, int number) {
        return "old:" + row.getId().toHexString() + ":" + number;
    }

    private static List<Object> ids (ItemPage page) {
        return page.items().stream().map(item -> item.get("id")).toList();
    }

    private static void isMissing (Runnable call) {
        Refusal refusal = assertThrows(Refusal.class, call::run);
        assertEquals("404 missing", refusal.getStatus().value() + " " + refusal.getData().get("code"));
    }

    private long count (Class<?> type) {
        return mongo.count(new Query(), type);
    }

    @Test
    void whatTheAppGets () {
        Generations row = pictures("P1", "a", 2);
        row.getImages().add(new PromptImage().setImageId(3).setUrl(BUCKET + REFUSED).setSafeImage(false));
        row.setCreated(new Date(1_700_000_000_000L));
        mongo.save(row);
        Generations video = video("P1", "b");
        video.getImages().getFirst().setThumbnail(video.getImages().getFirst().getUrl());
        mongo.save(video);
        mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.IMAGE_GENERATION).setOrderId(row.getId().toHexString()).setCreditsInvolved(30));
        mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.VIDEO_EFFECT).setOrderId(video.getId().toHexString()).setCreditsInvolved(200));
        // Paid for privacy, not for making it
        mongo.insert(new Transactions().setUserCode("P1").setOrderType(OrderTypeEnum.PRIVACY_UNLOCK).setOrderId(video.getId().toHexString()).setCreditsInvolved(7));

        ItemPage page = items.list("P1", null, null);
        assertEquals(List.of(id(video, 1), id(row, 1), id(row, 2)), ids(page), "a refused picture is no item");
        assertNull(page.next());
        Map<String, Object> first = page.items().getFirst();
        assertEquals("{state=done, title=Fairy Wings, kind=video, credits=200, free=false}", without(first, "id", "created", "seen", "result"));
        assertEquals(video.getId().getDate().getTime(), first.get("created"), "old rows may have no date");
        assertEquals(Map.of("url", BUCKET + "P1_b.mp4"), first.get("result"), "a video is no poster");
        Map<String, Object> second = page.items().get(1);
        assertEquals("{state=done, title=Your picture, kind=image, credits=10, free=false}", without(second, "id", "created", "seen", "result"));
        assertEquals(1_700_000_000_000L, second.get("created"));
        assertEquals(Map.of("url", BUCKET + "P1_a1.png", "poster", BUCKET + "P1_a1_thumbnail.png", "width", 1024, "height", 768), second.get("result"));
        assertEquals(second, items.read("P1", id(row, 1)));
        assertFalse(page.toString().contains("SECRET-PROMPT"));

        assertEquals(1, items.list("P1", "video", null).items().size());
        assertEquals(2, items.list("P1", "image", null).items().size());
    }

    private static String without (Map<String, Object> item, String... names) {
        Map<String, Object> rest = new java.util.LinkedHashMap<>(item);
        rest.keySet().removeAll(List.of(names));
        return rest.toString();
    }

    @Test
    void pagesOfTheWholeFamily () {
        mongo.insert(new User().setCode("P1"));
        mongo.getCollection(mongo.getCollectionName(User.class)).updateOne(new Document("code", "P1"), new Document("$set", new Document("joined", List.of("P7"))));
        List<Object> all = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            all.addFirst(id(pictures(i % 2 == 0 ? "P7" : "P1", "x" + i, 1), 1));
        }
        pictures("P2", "y", 1);
        List<Object> seen = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String next = null;
        do {
            ItemPage page = items.list("P1", null, next);
            seen.addAll(ids(page));
            sizes.add(page.items().size());
            next = page.next();
        } while (next != null);
        assertEquals(List.of(24, 24, 2), sizes);
        assertEquals(all, seen);
        for (String before : List.of("", "x", "{}", "0123456789abcdef0123456G")) {
            assertEquals("form", assertThrows(Refusal.class, () -> items.list("P1", null, before)).getData().get("code"));
        }
    }

    @Test
    void onlyTheOwner () {
        Generations row = pictures("P1", "a", 1);
        for (String id : new String[]{id(row, 2), "old:" + new ObjectId() + ":1", "old:x:1", row.getId().toHexString(), "", null, id(row, 1) + "0000"}) {
            isMissing(() -> items.read("P1", id));
        }
        isMissing(() -> items.read("P2", id(row, 1)));
        isMissing(() -> items.delete("P2", id(row, 1)));
        assertEquals(4, files.size());
    }

    @Test
    void deletesOnePictureAndWithTheLastOneEverything () {
        Generations row = pictures("P1", "a", 2);
        row.getImages().add(new PromptImage().setImageId(3).setUrl(BUCKET + REFUSED).setThumbnail(BUCKET + REFUSED).setSafeImage(false));
        mongo.save(row);
        Generations other = pictures("P1", "b", 1);
        for (Generations one : List.of(row, other)) {
            mongo.insert(new LikeGenerationMap().setUserCode("P2").setGenerationId(one.getId().toHexString()));
            mongo.insert(new ImageFlag().setGenId(one.getId().toHexString()).setUserCode("P2"));
            mongo.insert(new VideoEffectJob().setUserCode("P1").setGenerationId(one.getId().toHexString()));
        }
        items.delete("P1", id(row, 1));
        assertEquals(List.of(id(other, 1), id(row, 2)), ids(items.list("P1", null, null)));
        assertFalse(files.contains("P1_a1.png") || files.contains("P1_a1_thumbnail.png"));
        assertTrue(files.contains("P1_ref_a"), "the other picture still belongs to it");
        isMissing(() -> items.delete("P1", id(row, 1)));

        items.delete("P1", id(row, 2));
        assertEquals(List.of("P1_b1.png", "P1_b1_thumbnail.png", "P1_ref_b", REFUSED), List.copyOf(files), "all users share the last one");
        assertEquals(List.of(1L, 1L, 1L, 1L), List.of(count(Generations.class), count(LikeGenerationMap.class), count(ImageFlag.class), count(VideoEffectJob.class)));
    }

    /** When Anna leaves, her name is only found through the picture. */
    @Test
    void theNamesOfThoseWhoLikedItGoToo () {
        Generations row = pictures("P1", "a", 2);
        List<String> texts = new ArrayList<>();
        for (String picture : List.of("P1_a1", "P1_a2", "P1_b1")) {
            texts.add("Anna liked " + BUCKET + picture + "_thumbnail.png");
        }
        for (String owner : List.of("P1", "P2")) {
            mongo.insert(new NotificationHistory().setUserCode(owner).setNotifications(texts.stream().map(NotificationDTO::new).toList()));
        }
        items.delete("P1", id(row, 1));
        assertEquals(texts.subList(1, 3), notifications("P1"));
        items.delete("P1", id(row, 2));
        assertEquals(texts.subList(2, 3), notifications("P1"));
        assertEquals(texts, notifications("P2"));
    }

    private List<String> notifications (String owner) {
        return mongo.findOne(Query.query(Criteria.where("userCode").is(owner)), NotificationHistory.class).getNotifications().stream()
                .map(NotificationDTO::getContent).toList();
    }

    @Test
    void filesOfOthersAreNeverTouched () {
        file("P10_a.png");
        Generations row = pictures("P1", "a", 1);
        row.getImages().getFirst().setUrl(file("P2_a.png")).setThumbnail("https://elsewhere.test/P1_a.png");
        row.setCharacterRefImageUrl(BUCKET + "P10_a.png");
        mongo.save(row);
        items.delete("P1", id(row, 1));
        assertTrue(files.containsAll(List.of("P2_a.png", "P10_a.png")));
        assertEquals(0, count(Generations.class));
    }

    @Test
    void whatIsStillBeingPaidStays () {
        Generations picture = pictures("P1", "a", 1);
        mongo.save(picture.setHold("v1:picture"));
        Generations video = video("P1", "b");
        // The job does not know its row yet
        VideoEffectJob job = mongo.insert(new VideoEffectJob().setUserCode("P1").setHold("v1:video").setReferenceImageUrl(video.getCharacterRefImageUrl())
                .setStatus(VideoEffectJobStatusEnum.PENDING));
        UserCredit credit = mongo.insert(new UserCredit().setUserCode("P1").setAvailable(0)
                .setHolds(List.of(new UserCredit.Hold("v1:picture", 10, new Date()), new UserCredit.Hold("v1:video", 200, new Date()))));
        for (Generations row : List.of(picture, video)) {
            assertEquals("running", assertThrows(Refusal.class, () -> items.delete("P1", id(row, 1))).getData().get("code"));
        }
        mongo.save(job.setGenerationId(video.getId().toHexString()).setReferenceImageUrl(null));
        assertThrows(Refusal.class, () -> items.delete("P1", id(video, 1)));
        assertEquals(2, count(Generations.class));

        mongo.save(credit.setHolds(List.of()));
        items.delete("P1", id(picture, 1));
        items.delete("P1", id(video, 1));
        assertEquals(List.of(0L, 0L), List.of(count(Generations.class), count(VideoEffectJob.class)));
    }

    @Test
    void anErrorLeavesSomethingToDeleteAgain () {
        Generations row = pictures("P1", "a", 1);
        stuck = "P1_a1_thumbnail.png";
        assertThrows(IllegalStateException.class, () -> items.delete("P1", id(row, 1)));
        assertEquals(1, items.list("P1", null, null).items().size());
        stuck = null;
        items.delete("P1", id(row, 1));
        assertEquals(List.of(REFUSED), List.copyOf(files));
    }

    @Test
    void allPicturesOfOneRowAtTheSameMoment () throws Exception {
        for (int round = 0; round < 10; round++) {
            Generations row = pictures("P1", "a", 4);
            List<Callable<Void>> calls = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                String id = id(row, i);
                calls.add(() -> {
                    items.delete("P1", id);
                    return null;
                });
            }
            atOnce(calls);
            assertEquals(0, count(Generations.class));
            assertEquals(List.of(REFUSED), List.copyOf(files));
        }
    }

    @Test
    void hidesAtOnceAndDeletesLater () {
        pictures("P1", "a", 2);
        video("P1", "b");
        file("P1_forgotten.png");
        file("P10_a.png");
        Generations other = pictures("P2", "c", 1);
        mongo.insert(new VideoEffectJob().setUserCode("P1").setStatus(VideoEffectJobStatusEnum.PENDING));
        mongo.insert(new VideoEffectJob().setUserCode("P2").setStatus(VideoEffectJobStatusEnum.PENDING));

        items.hideAll("P1");
        assertEquals(List.of(), items.list("P1", null, null).items());
        assertTrue(mongo.findAll(Generations.class).stream().allMatch(row -> row.getUserCode().equals("P2") || row.isDeleted() && row.getPrivateImage()));
        assertEquals(List.of("P2"), mongo.findAll(VideoEffectJob.class).stream().map(VideoEffectJob::getUserCode).toList(), "a pending one would publish a new video");

        stuck = "P1_a1.png";
        assertFalse(items.deleteAll("P1"), "one file is left");
        assertEquals(1, mongo.findAll(Generations.class).stream().filter(row -> row.getUserCode().equals("P1")).count(), "the others are gone all the same");
        stuck = null;
        assertTrue(items.deleteAll("P1"));
        assertTrue(items.deleteAll("P1"), "safe to repeat");
        assertEquals(List.of("P10_a.png", "P2_c1.png", "P2_c1_thumbnail.png", "P2_ref_c", REFUSED), List.copyOf(files));
        assertEquals(List.of(id(other, 1)), ids(items.list("P2", null, null)));
    }

    @Test
    void theOrderComesFromTheIndex () {
        Document plan = mongo.getCollection("generations").find(new Document("userCode", "P1")).sort(new Document("_id", -1)).explain()
                .get("queryPlanner", Document.class).get("winningPlan", Document.class);
        assertTrue(plan.toJson().contains("userCode_1__id_-1") && !plan.toJson().contains("\"SORT\""), plan.toJson());
    }
}
