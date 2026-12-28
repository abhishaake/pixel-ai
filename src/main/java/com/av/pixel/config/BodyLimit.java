package com.av.pixel.config;

import com.av.pixel.helper.TransformUtil;
import com.av.pixel.mapper.ResponseMapper;
import com.av.pixel.response.base.Response;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Nobody may send more than an address needs. Spring reads and unpacks a body before it looks at the session, so
 * without this one stranger could fill the memory of the server.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class BodyLimit extends OncePerRequestFilter {

    private static final long KB = 1024, MB = 1024 * KB;
    private static final long USUAL = 64 * KB;
    /** The old apps send photos of up to 10 MB, together with a few words */
    private static final long UPLOAD = 11 * MB;

    /** A video of an iPhone */
    private static final long SAMPLE = 60 * MB;

    /** Compared with the address exactly as it was sent. An unusual spelling gets the usual limit. */
    private static final Map<Pattern, Long> LARGER = new LinkedHashMap<>();

    static {
        LARGER.put(Pattern.compile("/api/v1/images/generate/(v2|goenhance)"), UPLOAD);
        // Apple's old receipts grow with every purchase
        LARGER.put(Pattern.compile("/api/v1/payment/verify(/google|/apple)?"), MB);
        LARGER.put(Pattern.compile("/api/v2/callbacks/fal/.+"), MB);
        LARGER.put(Pattern.compile("/api/v2/files/.+"), 15 * MB + USUAL);
        // The first one that fits counts, so this stands before the others of the admin
        LARGER.put(Pattern.compile("/api/v2/admin/content/effects/[a-z0-9-]+/sample"), SAMPLE);
        LARGER.put(Pattern.compile("/api/v2/admin/tests/photos"), SAMPLE);
        // The key or the session of the admin is checked before Spring reads these. Everybody may call /session, so not there.
        // Only in the plain spelling, or /api/v2/admin/%73ession would get this limit too
        LARGER.put(Pattern.compile("/api/(v2/admin(?!/session/?$)|v1/utility|v1/email)(/[A-Za-z0-9_-]+)+"), UPLOAD);
    }

    static class TooLarge extends IOException {
    }

    static long limit (String address) {
        return LARGER.entrySet().stream().filter(larger -> larger.getKey().matcher(address).matches())
                .map(Map.Entry::getValue).findFirst().orElse(USUAL);
    }

    @Override
    protected void doFilterInternal (HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        long limit = limit(request.getRequestURI());
        long length = request.getContentLengthLong();
        if (length > limit || isChunkedForm(request) && limit != UPLOAD) {
            refuse(response);
            return;
        }
        try {
            // Tomcat itself never reads more than the length that was sent
            chain.doFilter(length < 0 ? new Counted(request, limit) : request, response);
        } catch (TooLarge e) {
            refuse(response);
        }
    }

    /** Tomcat reads forms itself, past our counter, so their length must be known. For uploads it has limits of its own. */
    private static boolean isChunkedForm (HttpServletRequest request) {
        if (request.getHeader(HttpHeaders.TRANSFER_ENCODING) == null) {
            return false;
        }
        String type = request.getContentType() == null ? "" : request.getContentType().trim().toLowerCase();
        return type.startsWith("multipart/") || type.startsWith(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    }

    private static ResponseEntity<Response<Object>> answer () {
        return ResponseMapper.response(HttpStatus.PAYLOAD_TOO_LARGE, HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(), "This is too large to send");
    }

    private static void refuse (HttpServletResponse response) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(TransformUtil.toJson(answer().getBody()).getBytes(StandardCharsets.UTF_8));
    }

    /** For a body that became too large while Spring or one of our addresses was reading it. Asked before ExceptionResolver. */
    @ControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class Refusals {

        @ExceptionHandler(TooLarge.class)
        ResponseEntity<Response<Object>> tooLarge () {
            return answer();
        }
    }

    private static class Counted extends HttpServletRequestWrapper {

        private final long limit;
        private ServletInputStream stream;
        private BufferedReader reader;

        Counted (HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream () throws IOException {
            if (stream == null) {
                stream = new CountedStream(super.getInputStream(), limit);
            }
            return stream;
        }

        @Override
        public BufferedReader getReader () throws IOException {
            if (reader == null) {
                String charset = getCharacterEncoding();
                reader = new BufferedReader(new InputStreamReader(getInputStream(), charset == null ? StandardCharsets.UTF_8 : Charset.forName(charset)));
            }
            return reader;
        }
    }

    private static class CountedStream extends ServletInputStream {

        private final ServletInputStream body;
        private long left;

        CountedStream (ServletInputStream body, long limit) {
            this.body = body;
            this.left = limit;
        }

        private int count (int read) throws TooLarge {
            left -= Math.max(0, read);
            if (left < 0) {
                throw new TooLarge();
            }
            return read;
        }

        @Override
        public int read () throws IOException {
            int one = body.read();
            count(one < 0 ? 0 : 1);
            return one;
        }

        @Override
        public int read (byte[] bytes, int from, int length) throws IOException {
            return count(body.read(bytes, from, length));
        }

        @Override
        public boolean isFinished () {
            return body.isFinished();
        }

        @Override
        public boolean isReady () {
            return body.isReady();
        }

        @Override
        public void setReadListener (ReadListener listener) {
            body.setReadListener(listener);
        }
    }
}
