package com.av.pixel.engines;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow.Subscription;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Calls that follow no redirect, end in time and never read more than allowed. */
class EngineHttp {

    static final Duration CONNECT = Duration.ofSeconds(5);
    /** Shorter than the lease of a worker, so nobody else takes over its job during a call. */
    static final Duration TOTAL = Duration.ofSeconds(40);

    private final HttpClient client;
    private final Duration total;

    record Answer (int status, HttpHeaders headers, byte[] body) {
    }

    /** Nothing was sent. */
    static class NotConnected extends IOException {
    }

    static class TooLarge extends IOException {
    }

    EngineHttp (Duration connect, Duration total) {
        // HTTP/1.1: one work per connection, so a lost connection says nothing about others
        this.client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(connect).build();
        this.total = total;
    }

    Answer call (HttpRequest request, int atMostBytes) throws IOException {
        return call(request, atMostBytes, total);
    }

    Answer call (HttpRequest request, int atMostBytes, Duration total) throws IOException {
        // The timeout of HttpRequest ends with the headers, so a slow body could take forever. This one covers all.
        CompletableFuture<HttpResponse<byte[]>> call = client.sendAsync(request, head -> new Limited(atMostBytes));
        try {
            HttpResponse<byte[]> response = call.get(total.toMillis(), TimeUnit.MILLISECONDS);
            return new Answer(response.statusCode(), response.headers(), response.body());
        } catch (TimeoutException e) {
            call.cancel(true);
            throw new HttpTimeoutException("timeout");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException
                    || cause instanceof NoRouteToHostException || cause instanceof SSLHandshakeException) {
                throw new NotConnected();
            }
            if (cause instanceof TooLarge || cause != null && cause.getCause() instanceof TooLarge) {
                throw new TooLarge();
            }
            throw new IOException("connection");
        }
    }

    private static class Limited implements BodySubscriber<byte[]> {

        private final int atMost;
        /** Not one array that grows: that needs three times the memory for a large video, and in one piece */
        private final List<byte[]> body = new ArrayList<>();
        private int size;
        private final CompletableFuture<byte[]> done = new CompletableFuture<>();
        private Subscription subscription;

        Limited (int atMost) {
            this.atMost = atMost;
        }

        @Override
        public CompletionStage<byte[]> getBody () {
            return done;
        }

        @Override
        public void onSubscribe (Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext (List<ByteBuffer> parts) {
            for (ByteBuffer part : parts) {
                if (done.isDone()) {
                    return;
                }
                if (part.remaining() > atMost - size) {
                    subscription.cancel();
                    done.completeExceptionally(new TooLarge());
                    return;
                }
                byte[] bytes = new byte[part.remaining()];
                part.get(bytes);
                body.add(bytes);
                size += bytes.length;
            }
        }

        @Override
        public void onError (Throwable problem) {
            done.completeExceptionally(problem);
        }

        @Override
        public void onComplete () {
            // One after the other, because for this moment a body is there twice
            synchronized (Limited.class) {
                byte[] whole = new byte[size];
                int at = 0;
                for (byte[] part : body) {
                    System.arraycopy(part, 0, whole, at, part.length);
                    at += part.length;
                }
                body.clear();
                done.complete(whole);
            }
        }
    }
}
