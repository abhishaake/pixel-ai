package com.av.pixel.config;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.health.Quiet;
import com.av.pixel.helper.TransformUtil;
import com.av.pixel.mapper.ResponseMapper;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;
import org.apache.coyote.InputBuffer;
import org.apache.tomcat.util.net.ApplicationBufferHandler;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Nobody can stop this server by sending bodies slowly or only by half. Tomcat waits for a body with Object.wait, and in
 * Java 21 that keeps one of at most 256 real threads, so 256 such requests were enough and nobody got an answer any more.
 * Here a request sleeps until something has arrived, and that costs no real thread. It stands below everything that reads:
 * Spring, our own addresses, and Tomcat itself with forms and uploads.
 * <p>
 * Who sends too slowly is sent away, and only so many large bodies may be on their way at once, because they need memory.
 */
@Component
@Slf4j
public class SlowBodies implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

    /** So long nothing at all may come: a lift, a tunnel, the change from WiFi to mobile. As Tomcat has it when nobody says otherwise */
    private static final Duration SILENCE = Duration.ofSeconds(60);
    /** Everybody has this time, and one second more for each part that came. Longer than the longest silence, or that would not be allowed */
    private static final Duration PATIENCE = Duration.ofSeconds(120);
    private static final int BYTES_A_SECOND = 4 * 1024;
    private static final long LONGEST_SLEEP = 100;

    private static final long LARGE = 64 * 1024;
    private static final int LARGE_AT_ONCE = 200;
    /**
     * From one IPv4 address or /64, one /56 and one /48. One person can own any of them, see ClientAddress.networks. Not for our
     * own network: behind a proxy that does not say who asks, all people have the same address
     */
    private static final List<Integer> LARGE_FROM_ONE = List.of(30, 45, 60);
    /** The length of a chunk is read by Tomcat in one piece, so only there a real thread can still be held */
    private static final int CHUNKED_AT_ONCE = 32;
    /** As Tomcat has it: so much more is read of a body that nobody wants */
    private static final long REST = 2 * 1024 * 1024;
    private static final String NOTE = SlowBodies.class.getName();

    private final Limits limits;
    private final Places places;
    private final Semaphore chunks = new Semaphore(CHUNKED_AT_ONCE);
    private final Quiet quiet = new Quiet();

    record Limits (Duration silence, Duration patience, int bytesASecond, int atOnce, List<Integer> fromOne) {
    }

    static final Limits USUAL = new Limits(SILENCE, PATIENCE, BYTES_A_SECOND, LARGE_AT_ONCE, LARGE_FROM_ONE);

    public SlowBodies () {
        this(USUAL);
    }

    SlowBodies (Limits limits) {
        this.limits = limits;
        this.places = new Places(limits.atOnce(), limits.fromOne());
    }

    /** Why no more is read. The 8.0 app sends the same again after both. */
    private static class Refused extends IOException {

        private final HttpStatus status;
        private final String text;

        private Refused (HttpStatus status, String text) {
            super(text);
            this.status = status;
            this.text = text;
        }

        static Refused slow () {
            return new Refused(HttpStatus.REQUEST_TIMEOUT, "The connection is too slow. Please try again.");
        }

        static Refused many () {
            return new Refused(HttpStatus.SERVICE_UNAVAILABLE, "Too many people are sending at the moment. Please try again in a minute.");
        }
    }

    /** Whether this only says that we refused a body. We have written that down ourselves, and anybody can cause it a thousand times a second. */
    public static boolean isRefusal (Throwable problem) {
        for (Throwable one = problem; one != null; one = one.getCause()) {
            if (one instanceof Refused) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void customize (TomcatServletWebServerFactory factory) {
        factory.addEngineValves(new Watch());
        factory.addContextValves(new Answer());
    }

    /** Around everything, also around the pages with which Tomcat refuses something. */
    private class Watch extends ValveBase {

        Watch () {
            super(true);
        }

        @Override
        public void invoke (Request request, Response response) throws IOException, ServletException {
            boolean chunked = request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null;
            if (request.getContentLengthLong() <= 0 && !chunked) {
                getNext().invoke(request, response);
                return;
            }
            org.apache.coyote.Request connection = request.getCoyoteRequest();
            InputBuffer tomcat = connection.getInputBuffer();
            Body body = new Body(tomcat, connection, request, chunked);
            connection.setInputBuffer(body);
            request.setNote(NOTE, body);
            try {
                getNext().invoke(request, response);
                if (body.hasRest() && !request.isAsync()) {
                    // Somebody was refused before all was read. The answer goes first, because the rest may never come
                    response.finishResponse();
                    body.readRest();
                }
            } finally {
                request.removeNote(NOTE);
                connection.setInputBuffer(tomcat);
                body.givePlaceBack();
            }
        }
    }

    /** Close to our own addresses, because Tomcat has already made it a bad request, and writes a page for it right after us. */
    private static class Answer extends ValveBase {

        Answer () {
            super(true);
        }

        @Override
        public void invoke (Request request, Response response) throws IOException, ServletException {
            try {
                getNext().invoke(request, response);
            } finally {
                Refused why = request.getNote(NOTE) instanceof Body body ? body.refused : null;
                if (why != null && !response.isCommitted()) {
                    request.removeAttribute(RequestDispatcher.ERROR_EXCEPTION);
                    response.setSuspended(false);
                    response.reset();
                    response.setErrorReported();
                    response.setStatus(why.status.value());
                    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    response.getOutputStream().write(TransformUtil.toJson(ResponseMapper.response(why.status, why.status.getReasonPhrase(), why.text).getBody())
                            .getBytes(StandardCharsets.UTF_8));
                }
            }
        }
    }

    /** Between Tomcat and the connection, for one request. */
    private class Body implements InputBuffer {

        private final InputBuffer tomcat;
        private final org.apache.coyote.Request connection;
        private final Request request;
        private final boolean chunked;
        private final long length;
        private long began;
        private long received;
        private boolean finished;
        private String place;
        private Refused refused;
        private boolean nobodyReads;

        Body (InputBuffer tomcat, org.apache.coyote.Request connection, Request request, boolean chunked) {
            this.tomcat = tomcat;
            this.connection = connection;
            this.request = request;
            this.chunked = chunked;
            this.length = request.getContentLengthLong();
        }

        @Override
        public int doRead (ApplicationBufferHandler handler) throws IOException {
            if (finished) {
                return tomcat.doRead(handler);
            }
            if (refused != null && !nobodyReads) {
                throw refused;
            }
            if (began == 0) {
                began = System.nanoTime();
            }
            if (!nobodyReads && place == null && Math.max(length, received) > LARGE) {
                takePlace();
            }
            waitForMore();
            int read = chunked ? chunk(handler) : tomcat.doRead(handler);
            received += Math.max(0, read);
            if (read < 0 || !chunked && received >= length) {
                finished = true;
                givePlaceBack();
            }
            return read;
        }

        @Override
        public int available () {
            return tomcat.available();
        }

        private int chunk (ApplicationBufferHandler handler) throws IOException {
            try {
                if (!chunks.tryAcquire(limits.silence().toMillis(), TimeUnit.MILLISECONDS)) {
                    throw refuse(Refused.many());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw refuse(Refused.slow());
            }
            try {
                return tomcat.doRead(handler);
            } finally {
                chunks.release();
            }
        }

        /** Asks the connection without waiting, and sleeps in between. The longer nothing comes, the longer it sleeps. */
        private void waitForMore () throws IOException {
            long silent = System.nanoTime();
            for (long sleep = 1; ; sleep = Math.min(2 * sleep, LONGEST_SLEEP)) {
                // Also when the connection is lost: then reading says so
                connection.action(ActionCode.AVAILABLE, Boolean.TRUE);
                if (connection.getAvailable() > 0) {
                    return;
                }
                long now = System.nanoTime();
                Duration allowed = limits.patience().plusSeconds(received / limits.bytesASecond());
                if (now - silent > limits.silence().toNanos() || now - began > allowed.toNanos()) {
                    throw refuse(Refused.slow());
                }
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw refuse(Refused.slow());
                }
            }
        }

        private void takePlace () throws IOException {
            String address = ClientAddress.of(request);
            if (!places.take(address, ClientAddress.isOurs(request))) {
                throw refuse(Refused.many());
            }
            place = address;
        }

        /** Who was too slow gets no more time. */
        boolean hasRest () {
            return !finished && (refused == null || refused.status != HttpStatus.REQUEST_TIMEOUT);
        }

        /**
         * Or the connection could not be used again, and somebody who still sends would not get the answer. Phones read it only
         * after their last byte, so a photo without a place is read to its end. That needs no memory.
         */
        void readRest () {
            nobodyReads = true;
            Nothing nothing = new Nothing();
            long most = received + (refused == null ? REST : BodyLimit.UPLOAD);
            try {
                while (!finished && received < most) {
                    doRead(nothing);
                }
            } catch (IOException e) {
                // Then it ends here
            }
            if (!finished) {
                connection.action(ActionCode.DISABLE_SWALLOW_INPUT, null);
            }
        }

        private void givePlaceBack () {
            if (place != null) {
                places.giveBack(place);
                place = null;
            }
        }

        /** The connection ends after the answer, because Tomcat does that with both. */
        private Refused refuse (Refused why) {
            refused = why;
            if (why.status == HttpStatus.REQUEST_TIMEOUT) {
                // Tomcat must not wait for the rest either
                connection.action(ActionCode.DISABLE_SWALLOW_INPUT, null);
            }
            if (quiet.isTime(why.status.name())) {
                log.warn("Bodies are refused with {}. {} large ones are on their way. The next ones are not written down for a while", why.status.value(), places.count());
            }
            return why;
        }
    }

    /** Where a body goes that nobody wants. */
    private static class Nothing implements ApplicationBufferHandler {

        private ByteBuffer part = ByteBuffer.allocate(0);

        @Override
        public void setByteBuffer (ByteBuffer part) {
            this.part = part;
        }

        @Override
        public ByteBuffer getByteBuffer () {
            return part;
        }

        @Override
        public void expand (int size) {
            // It is never filled by us
        }
    }

    /** Large bodies that are on their way, by address and by the networks around it. */
    static class Places {

        private final int all;
        private final List<Integer> fromOne;
        private final Map<String, Integer> taken = new HashMap<>();
        private int count;

        Places (int all, List<Integer> fromOne) {
            this.all = all;
            this.fromOne = fromOne;
        }

        synchronized boolean take (String address, boolean isOurs) {
            List<String> networks = ClientAddress.networks(address);
            if (count >= all) {
                return false;
            }
            for (int i = 0; i < networks.size() && !isOurs; i++) {
                if (taken.getOrDefault(networks.get(i), 0) >= fromOne.get(i)) {
                    return false;
                }
            }
            count++;
            networks.forEach(network -> taken.merge(network, 1, Integer::sum));
            return true;
        }

        synchronized void giveBack (String address) {
            count--;
            ClientAddress.networks(address).forEach(network -> taken.computeIfPresent(network, (who, many) -> many == 1 ? null : many - 1));
        }

        synchronized int count () {
            return count;
        }
    }
}
