package com.av.pixel.payments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.apple.AppleKey;
import com.av.pixel.payments.DeviceCheck.Bit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AppleDeviceCheckTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String QUERY = AppleDeviceCheck.LIVE + "query_two_bits";
    private static final String UPDATE = AppleDeviceCheck.LIVE + "update_two_bits";

    private final RestTemplate restTemplate = new RestTemplate();
    private final MockRestServiceServer apple = MockRestServiceServer.createServer(restTemplate);
    private final List<JsonNode> sent = new ArrayList<>();
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    private AppleKey key;
    private DeviceCheck check;

    @BeforeEach
    void setUp () throws Exception {
        KeyPairGenerator keys = KeyPairGenerator.getInstance("EC");
        keys.initialize(256);
        key = new AppleKey("TEAM", "KEYID", Base64.getEncoder().encodeToString(keys.generateKeyPair().getPrivate().getEncoded()));
        check = new AppleDeviceCheck(restTemplate, key, AppleDeviceCheck.LIVE, true);
        lines.start();
        ((Logger) LoggerFactory.getLogger(AppleDeviceCheck.class)).addAppender(lines);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger(AppleDeviceCheck.class)).detachAppender(lines);
        apple.verify();
        assertTrue(lines.list.stream().noneMatch(line -> line.getFormattedMessage().contains("SECRET")), "tokens and answers are never logged");
    }

    private void answers (String address, ResponseCreator answer) {
        apple.expect(requestTo(address)).andRespond(request -> {
            sent.add(JSON.readTree(((MockClientHttpRequest) request).getBodyAsString()));
            String[] token = request.getHeaders().getFirst("Authorization").substring("Bearer ".length()).split("\\.");
            assertEquals("KEYID", JSON.readTree(Base64.getUrlDecoder().decode(token[0])).get("kid").asText());
            assertEquals("ES256", JSON.readTree(Base64.getUrlDecoder().decode(token[0])).get("alg").asText());
            assertEquals("TEAM", JSON.readTree(Base64.getUrlDecoder().decode(token[1])).get("iss").asText());
            return answer.createResponse(request);
        });
    }

    private static ResponseCreator bits (boolean first, boolean second) {
        return withSuccess("{\"bit0\":" + first + ",\"bit1\":" + second + ",\"last_update_time\":\"2027-01\"}", MediaType.APPLICATION_JSON);
    }

    @Test
    void readsTheFirstBit () {
        answers(QUERY, bits(true, false));
        answers(QUERY, bits(false, true));
        answers(QUERY, withSuccess("Failed to find bit state", MediaType.TEXT_PLAIN));
        assertEquals(List.of(Bit.USED, Bit.NEW, Bit.NEW), List.of(check.ask("SECRET-1"), check.ask("SECRET-2"), check.ask("SECRET-3")));
        JsonNode first = sent.getFirst();
        assertEquals("SECRET-1", first.get("device_token").asText());
        assertTrue(Math.abs(System.currentTimeMillis() - first.get("timestamp").asLong()) < 60_000, "in milliseconds");
        assertNotEquals(first.get("transaction_id").asText(), sent.get(1).get("transaction_id").asText());
    }

    @Test
    void whatIsNotClearIsUnknown () {
        answers(QUERY, withStatus(HttpStatus.BAD_REQUEST).body("SECRET bad device token"));
        answers(QUERY, withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        answers(QUERY, withStatus(HttpStatus.UNAUTHORIZED));
        answers(QUERY, withSuccess("", MediaType.TEXT_PLAIN));
        answers(QUERY, withSuccess("{\"other\":1}", MediaType.APPLICATION_JSON));
        answers(QUERY, withSuccess("{ broken", MediaType.APPLICATION_JSON));
        answers(QUERY, request -> {
            throw new IOException("SECRET address");
        });
        for (int i = 0; i < 7; i++) {
            assertEquals(Bit.UNKNOWN, check.ask("SECRET"));
        }
        assertEquals(1, lines.list.stream().filter(line -> line.getFormattedMessage().startsWith("[CRITICAL]")).count(), "a key that does not work");
    }

    @Test
    void marksAndLeavesTheOtherBit () {
        answers(QUERY, bits(false, true));
        answers(UPDATE, withSuccess());
        assertTrue(check.mark("SECRET"));
        assertEquals(List.of(true, true), List.of(sent.get(1).get("bit0").asBoolean(), sent.get(1).get("bit1").asBoolean()));
    }

    /** The same for the second bit, which says that a friend's code was used on this phone. */
    @Test
    void theSecondBit () {
        answers(QUERY, bits(false, true));
        answers(QUERY, bits(true, false));
        answers(QUERY, withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertEquals(List.of(Bit.USED, Bit.NEW, Bit.UNKNOWN), List.of(check.askFriend("SECRET-1"), check.askFriend("SECRET-2"), check.askFriend("SECRET-3")));
        apple.reset();
        for (boolean first : List.of(true, false)) {
            answers(QUERY, bits(first, false));
            answers(UPDATE, withSuccess());
            assertTrue(check.markFriend("SECRET"));
            assertEquals(List.of(first, true), List.of(sent.getLast().get("bit0").asBoolean(), sent.getLast().get("bit1").asBoolean()));
            apple.reset();
        }
        answers(QUERY, bits(false, true));
        assertTrue(check.markFriend("SECRET"), "nothing to do");
        apple.reset();
        answers(QUERY, bits(false, false));
        answers(UPDATE, withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertFalse(check.markFriend("SECRET"));
    }

    @Test
    void markingAgainAndMarkingThatFails () {
        answers(QUERY, bits(true, false));
        assertTrue(check.mark("SECRET"), "nothing to do");
        apple.reset();
        answers(QUERY, withSuccess("Bit State Not Found", MediaType.TEXT_PLAIN));
        answers(UPDATE, withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertFalse(check.mark("SECRET"));
        assertFalse(sent.getLast().get("bit1").asBoolean());
        apple.reset();
        answers(QUERY, withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertFalse(check.mark("SECRET"));
    }

    @Test
    void offWithoutTheSwitchOrTheKey () {
        assertTrue(check.isOn());
        assertFalse(new AppleDeviceCheck(restTemplate, key, AppleDeviceCheck.LIVE, false).isOn());
        assertFalse(new AppleDeviceCheck(restTemplate, new AppleKey("TEAM", "KEYID", ""), AppleDeviceCheck.LIVE, true).isOn());
    }

    @Test
    void theStandInIsNeverUsedLive () {
        assertFalse(chosen(false, true, "test").isOn());
        assertFalse(chosen(true, false, "live").isOn(), "no key");
        assertThrows(IllegalStateException.class, () -> chosen(true, true, "live"));
        DeviceCheck standIn = chosen(true, true, "test");
        assertEquals(Bit.NEW, standIn.ask("phone.1"));
        assertTrue(standIn.mark("phone.2"));
        assertEquals(List.of(Bit.USED, Bit.NEW), List.of(standIn.ask("phone.3"), standIn.ask("other.1")));
        assertTrue(standIn.markFriend("other.2"));
        assertEquals(List.of(Bit.NEW, Bit.USED), List.of(standIn.askFriend("phone.4"), standIn.askFriend("other.3")));
        assertEquals(Bit.NEW, standIn.ask("other.4"));
    }

    private DeviceCheck chosen (boolean isWanted, boolean isStandIn, String channel) {
        return new DeviceCheckConfig().deviceCheck(restTemplate, isWanted, "", "", "", false, isStandIn, channel);
    }
}
