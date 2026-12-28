package com.av.pixel.config;

import org.apache.coyote.http11.Http11NioProtocol;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With at most 8 real threads instead of 256, so that a few requests are enough to try what stopped the server. */
class SlowBodiesTest {

    private static final int THREADS = 8, MANY = 60;
    private static final int KB = 1024;
    private static final String JSON = "application/json";

    private static Process server;
    private static int port;
    private static final List<String> SAID = new CopyOnWriteArrayList<>();
    private final List<Socket> open = new ArrayList<>();

    @BeforeAll
    static void start () throws IOException {
        String parts = Objects.requireNonNullElse(System.getProperty("surefire.test.class.path"), System.getProperty("java.class.path"));
        server = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java", "-Djdk.virtualThreadScheduler.parallelism=2",
                "-Djdk.virtualThreadScheduler.maxPoolSize=" + THREADS, "-Dsilence=4000", "-Dpatience=6000", "-Xmx256m", "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", parts, SlowBodiesServer.class.getName()).redirectErrorStream(true).start();
        BufferedReader lines = server.inputReader();
        StringBuilder said = new StringBuilder();
        for (String line = lines.readLine(); line != null && port == 0; line = port == 0 ? lines.readLine() : line) {
            said.append(line).append('\n');
            port = line.startsWith("port ") ? Integer.parseInt(line.substring(5)) : 0;
        }
        assertTrue(port > 0, said.toString());
        Thread.ofVirtual().start(() -> lines.lines().forEach(SAID::add));
    }

    @AfterAll
    static void stop () {
        server.destroy();
    }

    @AfterEach
    void close () throws IOException {
        for (Socket socket : open) {
            socket.close();
        }
    }

    @Test
    void halfSentBodiesStopNobody () throws Exception {
        for (int i = 0; i < MANY; i++) {
            Socket phone = begin("/json", JSON, 60_000);
            phone.getOutputStream().write("{\"name\":\"".getBytes());
        }
        assertAnswers();
    }

    @Test
    void halfSentFormsAndUploadsStopNobody () throws Exception {
        for (int i = 0; i < MANY; i++) {
            begin("/form", "application/x-www-form-urlencoded", 60_000).getOutputStream().write("word=a".getBytes());
            begin("/api/v1/images/generate/v2", "multipart/form-data; boundary=b", 60_000).getOutputStream()
                    .write("--b\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"a.png\"\r\n\r\nabc".getBytes());
        }
        assertAnswers();
    }

    /** Tomcat reads the rest of what nobody wanted, and waited for it in the same way. */
    @Test
    void whatIsRefusedBeforeAllWasSentStopsNobody () throws Exception {
        for (int i = 0; i < MANY; i++) {
            Socket phone = begin("/nobody", JSON, 60_000);
            phone.getOutputStream().write('{');
            assertEquals("404", statusAndBody(phone).substring(0, 3), "the answer does not wait for the rest");
        }
        assertAnswers();
        Socket late = begin("/nobody", JSON, 2);
        assertEquals("404", statusAndBody(late).substring(0, 3));
        late.getOutputStream().write("{}".getBytes());
        assertEquals("200 virtual true", get(late), "the connection can be used again");
    }

    @Test
    void halfSentPartsOfUnknownLengthStopNobody () throws Exception {
        for (int i = 0; i < MANY; i++) {
            Socket phone = connect();
            phone.getOutputStream().write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Type: " + JSON + "\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n{\"a\":\r\n").getBytes());
        }
        assertAnswers();
    }

    @Test
    void whoSendsNothingMoreIsSentAwayAndTheConnectionEnds () throws Exception {
        Socket phone = begin("/json", JSON, 60_000);
        phone.getOutputStream().write("{".getBytes());
        long before = System.nanoTime();
        assertEquals(408, status(phone));
        long seconds = (System.nanoTime() - before) / 1_000_000_000;
        assertTrue(seconds >= 3 && seconds < 6, seconds + " s");
        assertEnds(phone);
    }

    @Test
    void whoSendsADropFromTimeToTimeIsSentAwayToo () throws Exception {
        Socket phone = begin("/json", JSON, 60_000);
        phone.getOutputStream().write("{\"a\":\"".getBytes());
        long before = System.nanoTime();
        Thread drops = Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    phone.getOutputStream().write('x');
                    Thread.sleep(500);
                }
            } catch (IOException | InterruptedException e) {
                // That is what we wait for
            }
        });
        assertEquals(408, status(phone));
        long seconds = (System.nanoTime() - before) / 1_000_000_000;
        assertTrue(seconds >= 5 && seconds < 9, seconds + " s");
        drops.join(5000);
        assertFalse(drops.isAlive(), "the connection is still open");
    }

    /** Longer than everybody's time, but never so slow that it looks like nothing. */
    @Test
    void aSlowPhoneCanSendItsPhoto () throws Exception {
        byte[] photo = new byte[90 * KB];
        String start = "--b\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n", end = "\r\n--b--\r\n";
        Socket phone = begin("/api/v1/images/generate/v2", "multipart/form-data; boundary=b", start.length() + photo.length + end.length());
        phone.getOutputStream().write(start.getBytes());
        for (int at = 0; at < photo.length; at += 5 * KB) {
            phone.getOutputStream().write(photo, at, 5 * KB);
            Thread.sleep(500);
        }
        phone.getOutputStream().write(end.getBytes());
        assertEquals("200 " + photo.length, statusAndBody(phone));
        assertEquals("200 virtual true", get(phone), "the connection can be used again");
    }

    @Test
    void onlySoManyLargeBodiesAtOnce () throws Exception {
        String type = "multipart/form-data; boundary=b";
        for (int i = 0; i < 3; i++) {
            begin("/api/v1/images/generate/v2", type, 1000 * KB).getOutputStream().write("--b\r\n".getBytes());
        }
        Thread.sleep(500);
        Socket fourth = begin("/api/v1/images/generate/v2", type, 1000 * KB);
        fourth.getOutputStream().write("--b\r\n".getBytes());
        assertEquals(503, status(fourth));
        Socket small = begin("/json", JSON, 2);
        small.getOutputStream().write("{}".getBytes());
        assertEquals("200 {}", statusAndBody(small), "small ones go on");
        giveAllPlacesBack();
        aSlowPhoneCanSendItsPhoto();
    }

    /** Phones read the answer only after their last byte. When the server closes before that, they see a broken connection and no text. */
    @Test
    void whoGetsNoPlaceHearsWhyAlsoWithALargePhoto () throws Exception {
        takeAllPlaces();
        byte[] photo = new byte[5 * 1000 * KB];
        for (int i = 0; i < 4; i++) {
            Socket phone = begin("/api/v1/images/generate/v2", "multipart/form-data; boundary=b", photo.length);
            phone.getOutputStream().write(photo);
            assertEquals(503, status(phone));
            assertEnds(phone);
        }
        assertAnswers();
        giveAllPlacesBack();
    }

    /** Anybody can do that thousands of times a second, without an account. */
    @Test
    void refusalsDoNotFillTheLog () throws Exception {
        takeAllPlaces();
        int before = SAID.size();
        for (int i = 0; i < 50; i++) {
            for (String[] what : List.of(new String[]{"/api/v1/images/generate/v2", "multipart/form-data; boundary=b"}, new String[]{"/form", "application/x-www-form-urlencoded"})) {
                Socket phone = begin(what[0], what[1], 64 * KB + (what[0].equals("/form") ? 0 : 1));
                phone.getOutputStream().write(new byte[64 * KB + (what[0].equals("/form") ? 0 : 1)]);
                statusAndBody(phone);
                phone.close();
            }
        }
        Thread.sleep(300);
        List<String> said = List.copyOf(SAID.subList(before, SAID.size()));
        giveAllPlacesBack();
        assertTrue(said.size() <= 2, said.size() + " lines: " + said.stream().limit(5).toList());
    }

    /** The old server waited so long for the next part of a photo, and the old apps rely on that. */
    @Test
    void aPauseMayBeAsLongAsTomcatAllowsIt () {
        assertEquals(new Http11NioProtocol().getConnectionTimeout(), SlowBodies.USUAL.silence().toMillis());
        assertTrue(SlowBodies.USUAL.patience().compareTo(SlowBodies.USUAL.silence().plusSeconds(30)) > 0, "the longest pause must fit into the time that everybody has");
    }

    private void takeAllPlaces () throws Exception {
        for (int i = 0; i < 3; i++) {
            begin("/api/v1/images/generate/v2", "multipart/form-data; boundary=b", 1000 * KB).getOutputStream().write("--b\r\n".getBytes());
        }
        Thread.sleep(500);
    }

    /** The next test uses the same server */
    private void giveAllPlacesBack () throws Exception {
        close();
        Thread.sleep(1000);
    }

    /** One person can own all addresses of a /48. */
    @Test
    void neighboursInIpv6AreCountedTogether () {
        SlowBodies.Places places = new SlowBodies.Places(200, SlowBodies.USUAL.fromOne());
        int taken = 0;
        for (int i = 0; i < 1000; i++) {
            taken += places.take("2001:db8:1:" + Integer.toHexString(i % 500) + "::/64", false) ? 1 : 0;
        }
        assertEquals(60, taken);
        assertTrue(places.take("2001:db8:2:0::/64", false) && places.take("203.0.113.9", false), "somebody else");
        places = new SlowBodies.Places(200, SlowBodies.USUAL.fromOne());
        for (int i = 0; i < 300; i++) {
            places.take("2001:db8:1:" + Integer.toHexString(i % 256) + "::/64", false);
        }
        assertEquals(45, places.count(), "one /56");
        // Who was refused holds nothing, and all is given back
        for (int i = 0; i < 45; i++) {
            places.giveBack("2001:db8:1:" + Integer.toHexString(i) + "::/64");
        }
        assertEquals(0, places.count());
        for (int i = 0; i < 40; i++) {
            places.take("2001:db8:1:7::/64", false);
        }
        assertEquals(30, places.count(), "one /64");
    }

    @Test
    void placesAreCountedForEachAddress () {
        SlowBodies.Places places = new SlowBodies.Places(5, List.of(2, 2, 2));
        assertTrue(places.take("a", false) && places.take("a", false));
        assertFalse(places.take("a", false));
        assertTrue(places.take("b", false), "somebody else");
        places.giveBack("a");
        assertTrue(places.take("a", false));
        assertTrue(places.take("10.0.0.1", true) && places.take("10.0.0.1", true));
        assertFalse(places.take("c", false), "all are taken");
        for (String one : List.of("a", "a", "b", "10.0.0.1", "10.0.0.1")) {
            places.giveBack(one);
        }
        assertEquals(0, places.count());
    }

    private void assertAnswers () throws Exception {
        Thread.sleep(500);
        for (int i = 0; i < 5; i++) {
            assertEquals("200 virtual true", get(connect()));
        }
        Socket other = begin("/json", JSON, 2);
        other.getOutputStream().write("{}".getBytes());
        assertEquals("200 {}", statusAndBody(other));
    }

    private Socket connect () throws IOException {
        Socket phone = new Socket();
        open.add(phone);
        phone.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        phone.setTcpNoDelay(true);
        // Less than the time in which the server sends the slow ones away
        phone.setSoTimeout(2500);
        return phone;
    }

    private Socket begin (String address, String type, int length) throws IOException {
        Socket phone = connect();
        phone.getOutputStream().write(("POST " + address + " HTTP/1.1\r\nHost: x\r\nContent-Type: " + type + "\r\nContent-Length: " + length + "\r\n\r\n").getBytes());
        return phone;
    }

    private static String get (Socket phone) throws IOException {
        phone.getOutputStream().write("GET /ok HTTP/1.1\r\nHost: x\r\n\r\n".getBytes());
        return statusAndBody(phone);
    }

    private static int status (Socket phone) throws IOException {
        phone.setSoTimeout(12_000);
        String said = statusAndBody(phone);
        assertTrue(said.contains("\"displayMessage\":\""), said);
        return Integer.parseInt(said.substring(0, 3));
    }

    private static String statusAndBody (Socket phone) throws IOException {
        InputStream answer = phone.getInputStream();
        String first = line(answer);
        assertFalse(first.isEmpty(), "closed without an answer");
        int length = 0;
        boolean chunked = false;
        for (String line = line(answer).toLowerCase(); !line.isEmpty(); line = line(answer).toLowerCase()) {
            length = line.startsWith("content-length:") ? Integer.parseInt(line.substring(15).trim()) : length;
            chunked |= line.equals("transfer-encoding: chunked");
        }
        StringBuilder body = new StringBuilder(new String(answer.readNBytes(length), StandardCharsets.UTF_8));
        while (chunked) {
            int part = Integer.parseInt(line(answer), 16);
            body.append(new String(answer.readNBytes(part), StandardCharsets.UTF_8));
            line(answer);
            chunked = part > 0;
        }
        return first.split(" ")[1] + " " + body;
    }

    private static String line (InputStream answer) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int one = answer.read(); one >= 0 && one != '\n'; one = answer.read()) {
            line.append((char) one);
        }
        return line.toString().trim();
    }

    private static void assertEnds (Socket phone) throws IOException {
        phone.setSoTimeout(3000);
        try {
            while (phone.getInputStream().read() >= 0) {
                // The rest of the answer
            }
        } catch (SocketTimeoutException e) {
            throw new AssertionError("the connection is still open");
        } catch (IOException e) {
            // Closed as well
        }
    }
}
