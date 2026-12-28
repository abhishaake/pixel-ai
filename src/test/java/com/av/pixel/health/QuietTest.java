package com.av.pixel.health;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QuietTest {

    @Test
    void eachFaultIsSaidOnceInTenMinutes () {
        Clock clock = mock(Clock.class);
        Instant begin = Instant.parse("2027-01-10T12:00:00Z");
        when(clock.instant()).thenReturn(begin);
        Quiet quiet = new Quiet(clock);
        assertTrue(quiet.isTime("one"));
        assertFalse(quiet.isTime("one"));
        assertTrue(quiet.isTime("two"), "another fault is not hidden by the first");
        when(clock.instant()).thenReturn(begin.plus(Quiet.FOR).minusMillis(1));
        assertFalse(quiet.isTime("one"));
        when(clock.instant()).thenReturn(begin.plus(Quiet.FOR));
        assertTrue(quiet.isTime("one"));
        when(clock.instant()).thenReturn(begin.plus(Quiet.FOR).plus(Duration.ofMinutes(9)));
        assertFalse(quiet.isTime("one"));
    }

    @Test
    void aHundredAtTheSameMomentAreOneLine () {
        Quiet quiet = new Quiet(Clock.fixed(Instant.parse("2027-01-10T12:00:00Z"), ZoneOffset.UTC));
        AtomicInteger lines = new AtomicInteger();
        IntStream.range(0, 100).parallel().filter(i -> quiet.isTime("one")).forEach(i -> lines.incrementAndGet());
        assertEquals(1, lines.get());
    }
}
