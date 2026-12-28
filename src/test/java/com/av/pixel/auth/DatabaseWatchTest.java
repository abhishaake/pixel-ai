package com.av.pixel.auth;

import com.av.pixel.config.WebConfig;
import com.av.pixel.exception.ExceptionResolver;
import com.av.pixel.helper.TransformUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoSocketReadException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.connection.ClusterConnectionMode;
import com.mongodb.connection.ClusterDescription;
import com.mongodb.connection.ClusterId;
import com.mongodb.connection.ClusterType;
import com.mongodb.connection.ServerConnectionState;
import com.mongodb.connection.ServerDescription;
import com.mongodb.connection.ServerType;
import com.mongodb.event.ClusterDescriptionChangedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.HandlerMethod;

import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** What people are told while the database is away. The driver is the real one, only nobody answers it. */
class DatabaseWatchTest {

    private static final String KEY = "a-test-admin-key-with-at-least-32-characters";
    private static final MockHttpServletRequest NEW_APP = new MockHttpServletRequest("POST", "/api/v2/jobs");

    private static ClusterDescriptionChangedEvent event (ServerType... servers) {
        List<ServerDescription> all = Stream.of(servers).map(type -> ServerDescription.builder().address(new ServerAddress("db.test"))
                .type(type).ok(type != ServerType.UNKNOWN).state(type == ServerType.UNKNOWN ? ServerConnectionState.CONNECTING : ServerConnectionState.CONNECTED).build()).toList();
        ClusterDescription now = new ClusterDescription(ClusterConnectionMode.MULTIPLE, ClusterType.REPLICA_SET, all);
        return new ClusterDescriptionChangedEvent(new ClusterId(), now, now);
    }

    private static DatabaseWatch away (int patience) {
        DatabaseWatch watch = new DatabaseWatch(Duration.ofMillis(patience), Duration.ofMillis(patience));
        watch.clusterDescriptionChanged(event(ServerType.UNKNOWN));
        return watch;
    }

    private static HandlerMethod handler (String controller, String name) throws Exception {
        Class<?> type = Class.forName("com.av.pixel.controller." + controller);
        var method = Stream.of(type.getDeclaredMethods()).filter(one -> one.getName().equals(name)).findFirst().orElseThrow();
        return new HandlerMethod(mock(type), method);
    }

    private static MockHttpServletResponse ask (DatabaseWatch watch, String controller, String name, String path, String key) throws Exception {
        AccessRuleInterceptor rules = new AccessRuleInterceptor(KEY);
        rules.setDatabase(watch);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (key != null) {
            request.addHeader(AccessRuleInterceptor.ADMIN_HEADER, key);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean goesOn = rules.preHandle(request, response, handler(controller, name));
        assertEquals(goesOn, response.getStatus() == 200);
        return response;
    }

    @Test
    void theAppHearsAtOnceThatItShouldAskAgain () throws Exception {
        MockHttpServletResponse response = ask(away(0), "v2.JobController", "start", "/api/v2/jobs", null);
        assertEquals(503, response.getStatus());
        JsonNode answer = new ObjectMapper().readTree(response.getContentAsByteArray());
        assertTrue(answer.path("displayMessage").asText().contains("try again"), answer.toString());
        assertFalse(answer.path("success").asBoolean(), answer.toString());
        // With a code the app would believe that we know that nothing began, and would forget the id
        assertFalse(answer.path("data").has("code"), answer.toString());
    }

    @Test
    void theOldAppsGetWhatTheyAlwaysGot () throws Exception {
        MockHttpServletResponse response = ask(away(0), "ModelController", "getModelConfig", "/api/v1/model/config", null);
        assertEquals(500, response.getStatus());
        var before = new ExceptionResolver().handleError(new IllegalStateException("anything"), new ServletWebRequest(new MockHttpServletRequest("GET", "/api/v1/model/config")));
        assertEquals(TransformUtil.toJson(before.getBody()), response.getContentAsString());
    }

    /** They do not ask again. Who has just paid would see an error, although the database is back after ten seconds. */
    @Test
    void theOldAppsWaitAsLongAsBefore () throws Exception {
        assertEquals(MongoClientSettings.builder().build().getClusterSettings().getServerSelectionTimeout(TimeUnit.MILLISECONDS), DatabaseWatch.FOR_OLD_APPS.toMillis());
        DatabaseWatch watch = new DatabaseWatch(Duration.ofMillis(100), Duration.ofSeconds(20));
        watch.clusterDescriptionChanged(event(ServerType.UNKNOWN));
        Thread.sleep(150);
        assertEquals(503, ask(watch, "v2.JobController", "start", "/api/v2/jobs", null).getStatus());
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            watch.clusterDescriptionChanged(event(ServerType.REPLICA_SET_PRIMARY));
        });
        assertEquals(200, ask(watch, "ModelController", "getModelConfig", "/api/v1/model/config", null).getStatus());
    }

    @Test
    void whatNeedsNoDatabaseIsNotRefused () throws Exception {
        assertEquals(200, ask(away(0), "UtilityController", "health", "/api/v1/utility/health", null).getStatus());
        assertEquals(200, ask(away(0), "v2.FileController", "read", "/api/v2/files/x", null).getStatus());
        assertEquals(200, ask(away(0), "EmailTrackingController", "click", "/track/click", null).getStatus());
    }

    @Test
    void strangersStillSeeNoAdminAddresses () throws Exception {
        assertEquals(404, ask(away(0), "v2.AdminController", "signOutEveryone", "/api/v2/admin/x", null).getStatus());
        assertEquals(503, ask(away(0), "v2.AdminController", "signOutEveryone", "/api/v2/admin/x", KEY).getStatus());
    }

    @Test
    void aShortChangeOfTheServerIsWaitedFor () throws Exception {
        DatabaseWatch watch = away(10_000);
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            watch.clusterDescriptionChanged(event(ServerType.REPLICA_SET_SECONDARY, ServerType.REPLICA_SET_PRIMARY));
        });
        long begin = System.nanoTime();
        assertEquals(200, ask(watch, "v2.JobController", "start", "/api/v2/jobs", null).getStatus());
        long millis = (System.nanoTime() - begin) / 1_000_000;
        assertTrue(millis >= 250 && millis < 5000, millis + " ms");
    }

    @Test
    void thePatienceCountsFromWhenItWentAndNotForEachRequest () throws Exception {
        DatabaseWatch watch = away(400);
        assertFalse(watch.isThereFor(NEW_APP));
        long begin = System.nanoTime();
        watch.clusterDescriptionChanged(event(ServerType.REPLICA_SET_SECONDARY));
        assertFalse(watch.isThereFor(NEW_APP), "who can only read is not enough");
        assertTrue((System.nanoTime() - begin) / 1_000_000 < 300, "the second one does not wait again");
        watch.clusterDescriptionChanged(event(ServerType.REPLICA_SET_PRIMARY));
        assertTrue(watch.isThereFor(NEW_APP));
    }

    @Test
    void whatWasUnderWayIsAnsweredInTheSameWay () throws Exception {
        for (Exception problem : List.of(new DataAccessResourceFailureException("db.test:27017 secret"), new MongoTimeoutException("db.test:27017 secret"),
                new MongoSocketReadException("db.test:27017 secret", new ServerAddress("db.test")))) {
            for (String path : List.of("/api/v2/jobs", "/api/v1/model/config")) {
                var answer = new ExceptionResolver().handleDatabaseAway(problem, new ServletWebRequest(new MockHttpServletRequest("GET", path)));
                assertEquals(path.startsWith("/api/v2") ? 503 : 500, answer.getStatusCode().value());
                assertFalse(TransformUtil.toJson(answer.getBody()).contains("db.test"));
            }
        }
    }

    /** The driver tells our class, and the rules hear it, in the same way as in the real server. */
    @Test
    void theDriverSaysThatNobodyAnswers () throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0)) {
            port = closed.getLocalPort();
        }
        new ApplicationContextRunner().withBean(DatabaseWatch.class, () -> new DatabaseWatch(Duration.ofMillis(500), Duration.ofMillis(500)))
                .withBean(AccessRuleInterceptor.class, () -> new AccessRuleInterceptor(KEY)).withUserConfiguration(WebConfig.class)
                .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class))
                .withPropertyValues("spring.data.mongodb.uri=mongodb://127.0.0.1:" + port).run(context -> {
                    assertNotNull(context.getBean(MongoClient.class));
                    assertFalse(context.getBean(DatabaseWatch.class).isThereFor(NEW_APP));
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    assertFalse(context.getBean(AccessRuleInterceptor.class).preHandle(new MockHttpServletRequest("POST", "/api/v2/jobs"), response, handler("v2.JobController", "start")));
                    assertEquals(503, response.getStatus());
                });
    }
}
