package com.av.pixel.auth;

import com.av.pixel.exception.Error;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/**
 * Stops someone from guessing sign-in codes. Counts tries for each caller and for everyone together.
 */
@Component
public class LoginCodeLimiter {

    static final int MAX_TRIES_PER_CALLER = 5;
    static final int MAX_TRIES_TOTAL = 200;
    static final int LONG_CODE = 16;
    static final long WINDOW_MS = 15 * 60 * 1000L;

    private final Clock clock;
    private final Map<String, Integer> triesByCaller = new HashMap<>();
    private int triesTotal;
    private long windowStart;

    public LoginCodeLimiter () {
        this(Clock.systemUTC());
    }

    LoginCodeLimiter (Clock clock) {
        this.clock = clock;
        this.windowStart = clock.millis();
    }

    /** Counts this try. Call {@link #correct} when the code was right, to take it off again. */
    public synchronized void startTry (String caller, String code) {
        startNewWindowIfDue();
        // Long codes cannot be guessed, so they still work while somebody else is guessing.
        boolean guessable = code.length() < LONG_CODE;
        if (guessable && triesTotal >= MAX_TRIES_TOTAL || triesByCaller.getOrDefault(caller, 0) >= MAX_TRIES_PER_CALLER) {
            throw new Error(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes. Please try again in 15 minutes");
        }
        triesTotal++;
        triesByCaller.merge(caller, 1, Integer::sum);
    }

    public synchronized void correct (String caller) {
        triesByCaller.computeIfPresent(caller, (key, tries) -> tries > 1 ? tries - 1 : null);
        triesTotal = Math.max(0, triesTotal - 1);
    }

    private void startNewWindowIfDue () {
        if (clock.millis() - windowStart >= WINDOW_MS) {
            windowStart = clock.millis();
            triesTotal = 0;
            triesByCaller.clear();
        }
    }
}
