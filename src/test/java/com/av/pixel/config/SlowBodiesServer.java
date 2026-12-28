package com.av.pixel.config;

import com.av.pixel.exception.ExceptionResolver;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.embedded.EmbeddedWebServerFactoryCustomizerAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.MultipartAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** A server of its own, because the number of real threads can only be set when Java starts. Prints its port.
 * Without @Configuration, or the search for the parts of the real server would find it. */
@Import({BodyLimit.class, BodyLimit.Refusals.class, ExceptionResolver.class,
        ServletWebServerFactoryAutoConfiguration.class, EmbeddedWebServerFactoryCustomizerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class, MultipartAutoConfiguration.class})
class SlowBodiesServer {

    @Bean
    SlowBodies slowBodies () {
        return new SlowBodies(new SlowBodies.Limits(Duration.ofMillis(Integer.getInteger("silence")), Duration.ofMillis(Integer.getInteger("patience")), 4096, 3, List.of(2, 2, 2)));
    }

    /** Not as a controller, because a test looks at all of those. The third is an address of the old apps, whose photos may be large. */
    @Bean
    RouterFunction<ServerResponse> addresses () {
        return RouterFunctions.route()
                .GET("/ok", request -> ServerResponse.ok().body("virtual " + Thread.currentThread().isVirtual()))
                .POST("/json", request -> ServerResponse.ok().body(request.body(Map.class).toString()))
                .POST("/api/v1/images/generate/v2", request -> ServerResponse.ok().body(String.valueOf(request.multipartData().getFirst("photo").getSize())))
                .POST("/form", request -> ServerResponse.ok().body(request.param("word").orElse("")))
                .build();
    }

    public static void main (String[] args) {
        var server = (ServletWebServerApplicationContext) new SpringApplication(SlowBodiesServer.class).run("--server.port=0", "--server.address=127.0.0.1",
                "--spring.threads.virtual.enabled=true", "--spring.config.location=optional:classpath:/none/", "--spring.main.banner-mode=off",
                "--spring.servlet.multipart.max-file-size=11MB", "--spring.servlet.multipart.max-request-size=11MB");
        System.out.println("port " + server.getWebServer().getPort());
    }
}
