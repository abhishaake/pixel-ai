package com.av.pixel.jobs;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A server without memory ends, and takes the same videos again when it is back. So all its places must be able to hold
 * the largest video at once. Everything is a quarter here: videos of 25 MB, and Java gets a quarter of the 1843 MB that it takes in 3 GB.
 */
class VideoMemoryTest {

    private static final int MB = 1024 * 1024;

    @Test
    void allPlacesCanHoldTheLargestVideoAtOnce () throws Exception {
        int size = Integer.getInteger("video.mb", 25) * MB, heap = Integer.getInteger("video.heap", 460);
        AtomicInteger stored = new AtomicInteger();
        HttpServer world = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        world.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        world.createContext("/", exchange -> {
            byte[] part = new byte[64 * 1024];
            if (exchange.getRequestMethod().equals("PUT")) {
                long came = 0;
                InputStream in = exchange.getRequestBody();
                for (int read = in.read(part); read >= 0; read = in.read(part)) {
                    came += read;
                }
                stored.addAndGet(came >= size ? 1 : 0);
                exchange.sendResponseHeaders(200, -1);
            } else {
                boolean isMusic = exchange.getRequestURI().getPath().endsWith("beat.mp4");
                int length = isMusic ? 1000 : size;
                // The AI company need not say how long it is
                exchange.sendResponseHeaders(200, exchange.getRequestURI().getPath().equals("/video") ? 0 : length);
                byte[] head = "\0\0\0\u0018ftypmp42".getBytes();
                exchange.getResponseBody().write(head);
                for (int at = head.length; at < length; at += part.length) {
                    exchange.getResponseBody().write(part, 0, Math.min(part.length, length - at));
                }
            }
            exchange.close();
        });
        world.start();
        try {
            String parts = Objects.requireNonNullElse(System.getProperty("surefire.test.class.path"), System.getProperty("java.class.path"));
            Process program = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java", "-Xmx" + heap + "m",
                    "-XX:+ExitOnOutOfMemoryError", "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", parts, VideoMemoryProgram.class.getName(),
                    "http://127.0.0.1:" + world.getAddress().getPort()).redirectErrorStream(true).start();
            String said = new String(program.getInputStream().readAllBytes());
            assertEquals(0, program.waitFor(), said);
            assertTrue(said.contains("all stored"), said);
            assertEquals(32, stored.get(), "each of them arrived whole");
        } finally {
            world.stop(0);
        }
    }
}
