package com.av.pixel.notices;

import com.av.pixel.accounts.AccountIndexes;
import com.av.pixel.accounts.Codes;
import com.av.pixel.apple.AppStoreService;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.LiveContent;
import com.av.pixel.controller.v2.DeviceController;
import com.av.pixel.controller.v2.EventController;
import com.av.pixel.controller.v2.FriendController;
import com.av.pixel.controller.v2.NoticeAdminController;
import com.av.pixel.controller.v2.OfferAdminController;
import com.av.pixel.controller.v2.StepController;
import com.av.pixel.credits.Gifts;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.friends.Friends;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.numbers.Events;
import com.av.pixel.numbers.Funnel;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.AppleTransactionVerifier;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.Packs;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class NoticesWiringTest {

    @Test
    void springCanBuildEveryPart () {
        new ApplicationContextRunner().withBean(MongoTemplate.class, () -> mock(MongoTemplate.class)).withPropertyValues("apple.app-store.bundle-id=our.app")
                .withBean(DeviceCheck.class, () -> mock(DeviceCheck.class)).withBean(AppStoreService.class, () -> mock(AppStoreService.class))
                .withBean(AppleTransactionVerifier.class, () -> mock(AppleTransactionVerifier.class)).withBean(Gifts.class, () -> mock(Gifts.class))
                .withBean(LiveContent.class, () -> mock(LiveContent.class)).withBean(ContentPublisher.class, () -> mock(ContentPublisher.class))
                .withUserConfiguration(Codes.class, JobStore.class, ApplePush.class, Features.class, Notices.class, Outbox.class, Devices.class, Activities.class,
                        Ideas.class, Messages.class, NoticeWorker.class, NoticeIndexes.class, DeviceController.class, AdminLog.class, Suggestions.class,
                        NoticeDesk.class, Numbers.class, NoticeAdminController.class, Events.class, EventController.class, Friends.class, FriendController.class,
                        FreePictures.class, Funnel.class, Steps.class, StepController.class, Offers.class, OfferDesk.class, OfferNotices.class, OfferMail.class,
                        OfferAdminController.class, Packs.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    for (Class<?> type : List.of(DeviceController.class, NoticeAdminController.class, EventController.class, FriendController.class, FreePictures.class,
                            StepController.class, OfferAdminController.class)) {
                        assertNotNull(context.getBean(type));
                    }
                    assertFalse(context.getBean(Notices.class).isOn());
                });
    }

    /** In any order, and again at the next start, although some tables are looked after by both. */
    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
    void theIndexesDoNotGetInEachOthersWay () {
        for (boolean noticesFirst : List.of(true, false)) {
            try (MoneyBench bench = new MoneyBench()) {
                for (boolean notices : List.of(noticesFirst, !noticesFirst, noticesFirst)) {
                    if (notices) {
                        new NoticeIndexes(bench.mongo).create();
                    } else {
                        new AccountIndexes(bench.mongo).create();
                    }
                }
                assertEquals(Set.of("_id", "userCode", "session", "ideas,_id", "offers", "seenAt 15552000"), indexes(bench, "devices"));
                assertEquals(Set.of("_id", "state,due", "userCode", "created 7776000"), indexes(bench, "outbox"));
                assertEquals(Set.of("_id", "userCode", "at 86400"), indexes(bench, "activities"));
                assertEquals(Set.of("_id", "userCode"), indexes(bench, "idea_people"));
                assertEquals(Set.of("_id", "userCode", "offer.from", "goneAt 0"), indexes(bench, "offer_people"));
                assertEquals(Set.of("_id", "day,name", "userCode", "at 7776000"), indexes(bench, "events"));
                assertEquals(Set.of("_id", "first", "userCode", "at 7776000"), indexes(bench, "visits"));
                assertEquals(Set.of("_id", "at 7776000"), indexes(bench, "step_sums"));
                assertEquals(Set.of("_id", "userCode unique"), indexes(bench, "friend_codes"));
                assertEquals(Set.of("_id", "userCode", "inviter", "state,payAt"), indexes(bench, "friends"));
                assertTrue(indexes(bench, "credit_claims").contains("userCode"));
            }
        }
    }

    private static Set<String> indexes (MoneyBench bench, String table) {
        Set<String> found = new TreeSet<>();
        for (Document index : bench.mongo.getCollection(table).listIndexes().into(new ArrayList<>())) {
            String text = String.join(",", index.get("key", Document.class).keySet());
            text += index.containsKey("unique") ? " unique" : index.containsKey("sparse") ? " sparse" : "";
            Number seconds = index.get("expireAfterSeconds", Number.class);
            found.add(seconds == null ? text : text + " " + seconds.longValue());
        }
        assertTrue(found.size() > 1, table);
        return found;
    }
}
