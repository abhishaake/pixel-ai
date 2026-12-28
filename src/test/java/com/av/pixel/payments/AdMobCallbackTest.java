package com.av.pixel.payments;

import com.av.pixel.service.CallbackService;
import com.av.pixel.service.MonetizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.util.Base64;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AdMobCallbackTest {

    private static final String KEYS = "https://www.gstatic.com/admob/reward/verifier-keys.json";
    private static final String QUERY = "ad_network=1&ad_unit=111&custom_data=pub%2Freward&timestamp=1&transaction_id=t1&user_id=P1";

    private final MonetizationService money = mock(MonetizationService.class);
    private KeyPair pair;
    private MockRestServiceServer google;
    private CallbackService service;

    @BeforeEach
    void setUp () throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        pair = generator.generateKeyPair();
        RestTemplate restTemplate = new RestTemplate();
        google = MockRestServiceServer.createServer(restTemplate);
        service = new CallbackService(new AdMobCallbackVerifier(restTemplate, Clock.systemUTC()), money, Set.of("111"), Set.of("pub/reward"));
    }

    @Test
    void paysForASignedCallInBothWaysGoogleMaySignIt () throws Exception {
        keysAnswer();
        assertEquals(HttpStatus.OK, service.handleAdCallback(sign(QUERY, true)));
        assertEquals(HttpStatus.OK, service.handleAdCallback(sign(QUERY.replace("t1", "t2"), false)));
        verify(money).handleAdPayment("P1", "pub/reward", "t1");
        verify(money).handleAdPayment("P1", "pub/reward", "t2");
    }

    @Test
    void refusesUnsignedAndChangedCalls () throws Exception {
        keysAnswer();
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(QUERY));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(null));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(QUERY + "&signature=abc&key_id=7"));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(sign(QUERY, true).replace("user_id=P1", "user_id=P2")));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(sign(QUERY, true).replace("key_id=7", "key_id=8")));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(sign(QUERY, true) + "&user_id=P2"));
        assertEquals(HttpStatus.FORBIDDEN, service.handleAdCallback(sign(QUERY + "&user_id=P2", true)));
        verify(money, never()).handleAdPayment(any(), any(), any());
    }

    @Test
    void ignoresSignedCallsForAnotherPublishersAdOrAPaidPack () throws Exception {
        keysAnswer();
        assertEquals(HttpStatus.OK, service.handleAdCallback(sign(QUERY.replace("ad_unit=111", "ad_unit=222"), true)));
        assertEquals(HttpStatus.OK, service.handleAdCallback(sign(QUERY.replace("pub%2Freward", "pack_5200"), true)));
        assertEquals(HttpStatus.OK, service.handleAdCallback(sign(QUERY.replace("&user_id=P1", ""), true)));
        verify(money, never()).handleAdPayment(any(), any(), any());
    }

    @Test
    void asksGoogleToTryAgainWhenSomethingOfOursFails () throws Exception {
        google.expect(ExpectedCount.once(), requestTo(KEYS)).andRespond(withServerError());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, service.handleAdCallback(sign(QUERY, true)));
        // The keys are not asked for again straight away
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, service.handleAdCallback(sign(QUERY, true)));
        google.verify();
    }

    @Test
    void asksForARepeatWhenTheRewardFails () throws Exception {
        keysAnswer();
        doThrow(new RuntimeException("database down")).when(money).handleAdPayment(any(), any(), any());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, service.handleAdCallback(sign(QUERY, true)));
    }

    private void keysAnswer () {
        String key = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        google.expect(ExpectedCount.once(), requestTo(KEYS)).andRespond(withSuccess(
                "{\"keys\":[{\"keyId\":7,\"pem\":\"x\",\"base64\":\"" + key + "\"}]}", MediaType.APPLICATION_JSON));
    }

    private String sign (String query, boolean decoded) throws Exception {
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(pair.getPrivate());
        signature.update((decoded ? URLDecoder.decode(query, StandardCharsets.UTF_8) : query).getBytes(StandardCharsets.UTF_8));
        return query + "&signature=" + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign()) + "&key_id=7";
    }
}
