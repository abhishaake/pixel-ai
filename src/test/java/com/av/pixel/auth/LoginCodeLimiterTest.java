package com.av.pixel.auth;

import com.av.pixel.exception.Error;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoginCodeLimiterTest {

    private static final String LONG = "a-long-random-code-1234";

    private final Clock clock = mock(Clock.class);
    private final LoginCodeLimiter limiter = new LoginCodeLimiter(clock);

    @Test
    void givesOneCallerFiveTriesInFifteenMinutesAlsoAtTheSameMoment () {
        AtomicInteger allowed = new AtomicInteger();
        IntStream.range(0, 300).parallel().forEach(i -> {
            try {
                limiter.startTry("a", "1234");
                allowed.incrementAndGet();
            } catch (Error expected) {
                // refused
            }
        });
        assertEquals(LoginCodeLimiter.MAX_TRIES_PER_CALLER, allowed.get());
        assertDoesNotThrow(() -> limiter.startTry("b", "1234"));
        when(clock.millis()).thenReturn(LoginCodeLimiter.WINDOW_MS);
        assertDoesNotThrow(() -> limiter.startTry("a", "1234"));
    }

    @Test
    void correctCodesAreNotCounted () {
        for (int i = 0; i < 50; i++) {
            limiter.startTry("a", "1234");
            limiter.correct("a");
        }
    }

    @Test
    void guessingByManyBlocksShortCodesButNotLongOnes () {
        for (int i = 0; i < LoginCodeLimiter.MAX_TRIES_TOTAL; i++) {
            limiter.startTry("caller" + i, "1234");
        }
        assertThrows(Error.class, () -> limiter.startTry("someone new", "1234"));
        assertDoesNotThrow(() -> limiter.startTry("someone new", LONG));
    }
}
