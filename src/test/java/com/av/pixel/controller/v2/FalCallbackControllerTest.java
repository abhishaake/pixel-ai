package com.av.pixel.controller.v2;

import com.av.pixel.engines.FakeFal;
import com.av.pixel.engines.FalSignature;
import com.av.pixel.engines.Finished;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class FalCallbackControllerTest {

    private static final String JOB = Base64.getUrlEncoder().withoutPadding().encodeToString("U1:0b9f2f0e-aaaa".getBytes(StandardCharsets.UTF_8));
    private static final byte[] BODY = "{\"request_id\":\"r1\",\"gateway_request_id\":\"g1\",\"status\":\"OK\"}".getBytes(StandardCharsets.UTF_8);

    private final List<List<String>> heard = new ArrayList<>();
    private FakeFal fal;

    @BeforeEach
    void setUp () throws IOException {
        fal = new FakeFal();
    }

    @AfterEach
    void tearDown () {
        fal.close();
    }

    @Test
    void passesOnASignedMessage () throws Exception {
        assertEquals(200, send(listener(), fal.sign("r1", BODY), BODY));
        assertEquals(200, send(listener(), fal.sign("r1", BODY), BODY));
        assertEquals(List.of(List.of(JOB, "s3cr3t", "r1"), List.of(JOB, "s3cr3t", "r1")), heard);
    }

    @Test
    void takesTheIdThatTheQueueKnows () throws Exception {
        assertEquals(200, send(listener(), fal.sign("g1", BODY), BODY));
        byte[] strange = "not json".getBytes(StandardCharsets.UTF_8);
        assertEquals(200, send(listener(), fal.sign("r2", strange), strange));
        assertEquals(List.of("r1", "r2"), heard.stream().map(List::getLast).toList());
    }

    @Test
    void refusesAnythingElse () throws Exception {
        assertEquals(401, send(listener(), Map.of(), BODY));
        assertEquals(401, send(listener(), fal.sign("r1", BODY), "{\"request_id\":\"r9\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of(), heard);
    }

    @Test
    void readsAtMostOneMegabyte () throws Exception {
        byte[] body = new byte[1024 * 1024];
        Arrays.fill(body, (byte) ' ');
        assertEquals(200, send(listener(), fal.sign("r1", body), body));
        byte[] larger = Arrays.copyOf(body, body.length + 1);
        assertEquals(413, send(listener(), fal.sign("r1", larger), larger));
        assertEquals(1, heard.size());
    }

    @Test
    void answersWellEvenWhenNobodyListensOrTheListenerFails () throws Exception {
        assertEquals(200, send(null, fal.sign("r1", BODY), BODY));
        assertEquals(200, send((job, secret, id) -> {
            throw new IllegalStateException("database is down");
        }, fal.sign("r1", BODY), BODY));
    }

    private Finished listener () {
        return (job, secret, id) -> heard.add(List.of(job, secret, id));
    }

    private int send (Finished listener, Map<String, String> headers, byte[] body) throws Exception {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (listener != null) {
            beans.addBean("finished", listener);
        }
        FalSignature signature = new FalSignature(fal.keysUrl(), "fake-user", fal.url());
        MockMvc server = MockMvcBuilders.standaloneSetup(new FalCallbackController(signature, beans.getBeanProvider(Finished.class))).build();
        HttpHeaders all = new HttpHeaders();
        headers.forEach(all::set);
        return server.perform(post("/api/v2/callbacks/fal/" + JOB + "/s3cr3t").contentType(MediaType.APPLICATION_JSON).headers(all).content(body))
                .andReturn().getResponse().getStatus();
    }
}
