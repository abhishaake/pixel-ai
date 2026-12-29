package com.av.pixel.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

@Configuration
public class RestTemplateConfig {

    public static final String QUICK = "quickRestTemplate";
    public static final String VIDEO = "videoRestTemplate";

    @Bean
    @Primary
    public RestTemplate ideogramRestTemplate() {
        return new RestTemplate();
    }

    /** For small checks a person is waiting for, such as sign-in. Gives up after a few seconds. */
    @Bean(QUICK)
    public RestTemplate quickRestTemplate() {
        return withLimits(3000, 5000);
    }

    /** For the video company of the old apps. Without limits one hanging call would stop its scheduler until a restart. */
    @Bean(VIDEO)
    public RestTemplate videoRestTemplate() {
        return withLimits(10_000, 60_000);
    }

    private static RestTemplate withLimits (int connectMillis, int readMillis) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectMillis);
        factory.setReadTimeout(readMillis);
        return new RestTemplate(factory);
    }
}
