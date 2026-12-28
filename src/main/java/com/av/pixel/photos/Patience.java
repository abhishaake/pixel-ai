package com.av.pixel.photos;

import com.av.pixel.safety.Busy;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Asks a checker again for about ten seconds while it does not know. */
record Patience (Clock clock, Pause pause) {

    private static final Duration CHECKING = Duration.ofSeconds(10);

    interface Pause {
        void millis (long millis) throws InterruptedException;
    }

    /** Throws {@link Busy} when there was no answer in all that time. */
    <T> T ask (Supplier<T> question, Predicate<T> isAnswer) {
        long end = clock.millis() + CHECKING.toMillis();
        for (long wait = 1000; ; wait *= 2) {
            T said = question.get();
            if (said != null && isAnswer.test(said)) {
                return said;
            }
            if (clock.millis() + wait > end) {
                throw new Busy();
            }
            try {
                pause.millis(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Busy();
            }
        }
    }
}
