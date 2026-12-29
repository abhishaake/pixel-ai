package com.av.pixel.client;

import com.av.pixel.config.RestTemplateConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class GoEnhanceClientTest {

    /** Without limits a company that never answers stopped the scheduler until a restart. */
    @Test
    void itsCallsEndInTime () {
        new ApplicationContextRunner().withUserConfiguration(RestTemplateConfig.class, GoEnhanceClient.class)
                .withPropertyValues("goenhance.api.key=k").run(server -> {
                    RestTemplate used = (RestTemplate) ReflectionTestUtils.getField(server.getBean(GoEnhanceClient.class), "restTemplate");
                    var calls = assertInstanceOf(SimpleClientHttpRequestFactory.class, used.getRequestFactory());
                    assertEquals(10_000, ReflectionTestUtils.getField(calls, "connectTimeout"));
                    assertEquals(60_000, ReflectionTestUtils.getField(calls, "readTimeout"));
                    // The pictures of the old apps can take minutes, so theirs stays as it was
                    assertEquals(-1, ReflectionTestUtils.getField(server.getBean(RestTemplate.class).getRequestFactory(), "readTimeout"));
                });
    }
}
