package com.av.pixel.content;

import com.av.pixel.content.store.FolderContentStore;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.payments.DeviceCheck;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** Where a message may lead. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class LinkMongoTest {

    @TempDir
    private Path folder;

    @Test
    void onlyToWhatIsLive () throws IOException {
        try (MongoClient client = MongoClients.create(System.getenv("TEST_MONGO_URI"))) {
            MongoTemplate mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
            try {
                AdminLog log = new AdminLog(mongo);
                ContentConfig config = new ContentConfig(ContentConfig.TEST, new FolderContentStore(folder));
                ContentDrafts drafts = new ContentDrafts(mongo, log);
                MediaService media = new MediaService(config, mongo, log, mock(PrivateFiles.class));
                ContentPublisher publisher = new ContentPublisher(config, drafts, mongo, log, mock(DeviceCheck.class),
                        Clock.fixed(Instant.parse("2027-01-10T12:00:00Z"), ZoneOffset.UTC));
                LiveContent live = new LiveContent(publisher);
                List<String> good = List.of("effect:one", "group:A", "model:painter", "page:credits", "search:three", "search:video");
                List<String> before = new ArrayList<>();
                good.forEach(link -> before.add(live.linkProblem(link)));
                assertNotNull(before.getFirst(), "nothing is published yet");
                assertNotNull(before.get(1));
                assertNotNull(before.get(4));

                for (String effect : List.of("one", "two", "three", "four")) {
                    for (String name : List.of("poster", "large")) {
                        media.save("fx/" + effect + "/" + name, Fixture.file("small.webp"), "L6PZfSi_.AyE_3t7t7R**0o#DgR4", 20);
                    }
                }
                media.save("fx/four/loop", Fixture.file("fast.mp4"), null, null);
                media.save("fx/four/full", Fixture.file("fast.mp4"), null, null);
                drafts.save(Fixture.json());
                mongo.getCollection("packages").insertMany(List.of(new Document("packageId", "p1").append("credits", 140).append("deleted", false),
                        new Document("packageId", "p2").append("credits", 5200).append("deleted", false)));
                publisher.publish(publisher.preview().drafts(), "first");

                good.forEach(link -> assertNull(live.linkProblem(link), link));
                assertEquals("This effect is not live", live.linkProblem("effect:nobody"));
                for (String link : new String[]{"group:C", "model:nobody", "page:home", "page:", "search:zzzzzzzz", "search:", "one", "", null, "https://example.com",
                        "Effect:one", "effect: one"}) {
                    assertNotNull(live.linkProblem(link), link);
                }

                // Switched off: at once, also for what leads there from further away
                publisher.turn("effects", "one", false);
                assertEquals("This effect is not live", live.linkProblem("effect:one"));
                assertNull(live.linkProblem("group:A"), "there is still another one");
                publisher.turn("effects", "two", false);
                assertEquals("Nothing in this group is live", live.linkProblem("group:A"));
                publisher.turn("effects", "three", false);
                assertEquals("This search finds nothing", live.linkProblem("search:three"));
                publisher.turn("models", "painter", false);
                assertEquals("This model is not live", live.linkProblem("model:painter"));
                publisher.turn("effects", "one", true);
                publisher.turn("models", "painter", true);
                assertNull(live.linkProblem("effect:one"));
                assertNull(live.linkProblem("group:A"));
            } finally {
                mongo.getDb().drop();
            }
        }
    }
}
