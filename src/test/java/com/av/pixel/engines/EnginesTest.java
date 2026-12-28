package com.av.pixel.engines;

import com.av.pixel.controller.v2.FalCallbackController;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnginesTest {

    private static final String QUEUE = "https://queue.fal.run";

    @Test
    void findsACompanyByTheNameInTheModel () {
        Engine fal = new FalEngine("", QUEUE, "fal.media");
        assertEquals(fal, new Engines(List.of(fal)).of("fal"));
        assertNull(new Engines(List.of(fal)).of("other"));
        assertNull(new Engines(List.of(fal)).of(null));
        assertThrows(IllegalStateException.class, () -> new Engines(List.of(fal, fal)), "two with one name");
    }

    @Test
    void startsWithoutAnySettingsAndIsOffThen () {
        try (var context = new AnnotationConfigApplicationContext(Engines.class, FalEngine.class, FalSignature.class, FalCallbackController.class)) {
            assertNotNull(context.getBean(FalCallbackController.class));
            assertFalse(context.getBean(FalEngine.class).isOn());
        }
    }
}
