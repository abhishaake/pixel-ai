package com.av.pixel.health;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** One fault can hit a hundred items at once, and one line for the owner is enough then. This says whether it is time for one. */
public class Quiet {

    static final Duration FOR = Duration.ofMinutes(10);

    private final Clock clock;
    private final Map<String, Instant> said = new HashMap<>();

    public Quiet () {
        this(Clock.systemUTC());
    }

    public Quiet (Clock clock) {
        this.clock = clock;
    }

    /** @param fault one of a few fixed names, because all of them are kept */
    public synchronized boolean isTime (String fault) {
        Instant now = clock.instant();
        Instant last = said.get(fault);
        if (last != null && now.isBefore(last.plus(FOR))) {
            return false;
        }
        said.put(fault, now);
        return true;
    }
}
