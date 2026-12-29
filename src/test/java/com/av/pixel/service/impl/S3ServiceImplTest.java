package com.av.pixel.service.impl;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class S3ServiceImplTest {

    private final S3ServiceImpl s3 = new S3ServiceImpl(mock(S3Client.class));
    private final CountDownLatch end = new CountDownLatch(1);
    private HttpServer server;

    @BeforeEach
    void setUp () throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/good", exchange -> {
            exchange.sendResponseHeaders(200, 3);
            exchange.getResponseBody().write(new byte[]{1, 2, 3});
            exchange.close();
        });
        server.createContext("/half", exchange -> {
            exchange.sendResponseHeaders(200, 3);
            exchange.getResponseBody().write(1);
            exchange.getResponseBody().flush();
            await();
        });
        server.createContext("/silent", exchange -> await());
        server.start();
    }

    private void await () {
        try {
            end.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @AfterEach
    void tearDown () {
        end.countDown();
        server.stop(0);
    }

    @Test
    void aDownloadEndsInTime () {
        assertArrayEquals(new byte[]{1, 2, 3}, s3.downloadImage(address("/good")).body());
        s3.downloadLimit = Duration.ofMillis(300);
        for (String hangs : new String[]{"/silent", "/half"}) {
            RuntimeException failed = assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(RuntimeException.class, () -> s3.downloadImage(address(hangs))));
            assertInstanceOf(TimeoutException.class, failed.getCause());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void listsAllPagesOfOneUser () {
        S3Client client = mock(S3Client.class);
        when(client.listObjectsV2Paginator(any(Consumer.class))).thenCallRealMethod();
        when(client.listObjectsV2Paginator(any(ListObjectsV2Request.class))).thenCallRealMethod();
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenAnswer(call -> {
            ListObjectsV2Request request = call.getArgument(0);
            assertEquals("P1_", request.prefix());
            boolean first = request.continuationToken() == null;
            return ListObjectsV2Response.builder().isTruncated(first).nextContinuationToken(first ? "more" : null)
                    .contents(S3Object.builder().key(first ? "P1_a" : "P1_b").build()).build();
        });
        assertEquals(List.of("P1_a", "P1_b"), new S3ServiceImpl(client).listFiles("P1_"));
    }

    private String address (String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }
}
