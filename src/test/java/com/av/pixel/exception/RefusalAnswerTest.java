package com.av.pixel.exception;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.content.ContentJson;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.response.base.Response;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefusalAnswerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ExceptionResolver resolver = new ExceptionResolver();

    @Test
    void theAppGetsTheCodeTheFieldsAndAText () throws Exception {
        ResponseEntity<Response<Object>> answer = resolver.handleRefusal(
                new Refusal(HttpStatus.PAYMENT_REQUIRED, "credits", "You need more credits").with("needs", 240).with("credits", 10), request());
        assertEquals(402, answer.getStatusCode().value());
        var body = JSON.valueToTree(answer.getBody());
        assertEquals(JSON.readTree("{\"code\":\"credits\",\"needs\":240,\"credits\":10}"), body.get("data"));
        assertEquals("You need more credits", body.get("displayMessage").asText());
        assertFalse(body.get("success").asBoolean());
    }

    @Test
    void whatSomebodySentIsNotWrittenToTheLog () throws Exception {
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger log = (Logger) LoggerFactory.getLogger(ExceptionResolver.class);
        log.addAppender(lines);
        try {
            resolver.handleException(new HttpMessageNotReadableException("cannot read \"my secret words\"", new MockHttpInputMessage(new byte[0])), request());
            Error wrong = assertThrows(Error.class, () -> ContentJson.convert(ContentJson.read("{\"recipe\":\"my secret prompt\"}"), Effect.class, "effects"));
            ResponseEntity<Response<Object>> answer = resolver.handleError(wrong, request());
            assertTrue(String.valueOf(JSON.valueToTree(answer.getBody()).get("displayMessage")).startsWith("\"effects: "), "the admin still reads what is wrong");
            resolver.handleRefusal(new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "words", "Please use other words").with("key", "name"), request());
        } finally {
            log.detachAppender(lines);
        }
        assertEquals(3, lines.list.size());
        for (ILoggingEvent line : lines.list) {
            assertFalse(line.getFormattedMessage().contains("secret"), line.getFormattedMessage());
        }
    }

    /** Only for this test. AccessRulesTest finds it too, and every address must say who may use it. */
    @AdminOnly
    @RestController
    static class Video {
        @GetMapping("/closed")
        void closed () throws IOException {
            throw new AsyncRequestNotUsableException("Broken pipe", new IOException("Broken pipe"));
        }

        @GetMapping("/aborted")
        void aborted () throws IOException {
            throw new ClientAbortException(new IOException("Connection reset by peer"));
        }
    }

    /** A browser stops loading a video, or asks for a picture of the page that we do not have. A real problem must not drown in that. */
    @Test
    void whatIsNobodysFaultIsNoErrorInTheLog () throws Exception {
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger log = (Logger) LoggerFactory.getLogger("ROOT");
        log.addAppender(lines);
        try {
            MockMvc web = MockMvcBuilders.standaloneSetup(new Video()).setControllerAdvice(resolver).build();
            for (String address : new String[]{"/closed", "/aborted"}) {
                assertEquals("", web.perform(MockMvcRequestBuilders.get(address)).andReturn().getResponse().getContentAsString());
            }
            assertEquals(404, resolver.handleException(new NoResourceFoundException(HttpMethod.GET, "favicon.ico"), request()).getStatusCode().value());
        } finally {
            log.detachAppender(lines);
        }
        assertEquals(List.of(), lines.list.stream().filter(line -> line.getLevel().isGreaterOrEqual(Level.WARN)).map(ILoggingEvent::getFormattedMessage).toList());
    }

    private static WebRequest request () {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("token", "abcdsecret-secret-secret");
        return new ServletWebRequest(request);
    }
}
