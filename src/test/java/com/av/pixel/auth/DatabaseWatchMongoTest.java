package com.av.pixel.auth;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The real driver with a door between it and the database that can be closed. Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class DatabaseWatchMongoTest {

    /** Passes everything on to the database while it is open. */
    private static class Door implements AutoCloseable {

        private final ServerSocket door = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        private final int database;
        private volatile boolean isOpen = true;

        Door (int database) throws IOException {
            this.database = database;
            Thread.ofVirtual().start(() -> {
                while (!door.isClosed()) {
                    try {
                        Socket driver = door.accept();
                        sockets.add(driver);
                        if (!isOpen) {
                            driver.close();
                            continue;
                        }
                        Socket behind = new Socket(InetAddress.getLoopbackAddress(), database);
                        sockets.add(behind);
                        pass(driver, behind);
                        pass(behind, driver);
                    } catch (IOException e) {
                        // This one did not work, or the test is over
                    }
                }
            });
        }

        private static void pass (Socket from, Socket to) {
            Thread.ofVirtual().start(() -> {
                try (from; to; InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                    in.transferTo(out);
                } catch (IOException e) {
                    // One side has gone, and now both have
                }
            });
        }

        void shut () throws IOException {
            isOpen = false;
            for (Socket socket : sockets) {
                socket.close();
            }
            sockets.clear();
        }

        @Override
        public void close () throws IOException {
            door.close();
            shut();
        }
    }

    @Test
    void itHearsWhenTheDatabaseGoesAndWhenItComesBack () throws Exception {
        String address = new ConnectionString(System.getenv("TEST_MONGO_URI")).getHosts().getFirst();
        DatabaseWatch watch = new DatabaseWatch(Duration.ofSeconds(1), Duration.ofSeconds(1));
        try (Door door = new Door(address.contains(":") ? Integer.parseInt(address.substring(address.indexOf(':') + 1)) : 27017)) {
            MongoClientSettings.Builder settings = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString("mongodb://127.0.0.1:" + door.door.getLocalPort() + "/?directConnection=true"));
            watch.customize(settings);
            try (MongoClient client = MongoClients.create(settings.build())) {
                Document ping = new Document("ping", 1);
                client.getDatabase("admin").runCommand(ping);
                assertTrue(watch.isThereFor(new MockHttpServletRequest("POST", "/api/v2/jobs")));
                door.shut();
                // The driver notices it by its own look, or by the next request
                long end = System.nanoTime() + Duration.ofSeconds(25).toNanos();
                while (watch.isThereFor(new MockHttpServletRequest("POST", "/api/v2/jobs")) && System.nanoTime() < end) {
                    Thread.sleep(100);
                }
                assertFalse(watch.isThereFor(new MockHttpServletRequest("POST", "/api/v2/jobs")));
                door.isOpen = true;
                // Somebody in the background who still waits, as the job workers do
                client.getDatabase("admin").runCommand(ping);
                assertTrue(watch.isThereFor(new MockHttpServletRequest("POST", "/api/v2/jobs")));
            }
        }
    }
}
