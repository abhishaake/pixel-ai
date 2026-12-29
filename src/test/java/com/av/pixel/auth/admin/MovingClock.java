package com.av.pixel.auth.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Stands still until a test moves it. */
class MovingClock extends Clock {

    private volatile Instant now = Instant.now();

    void add (Duration time) {
        now = now.plus(time);
    }

    @Override
    public Instant instant () {
        return now;
    }

    @Override
    public ZoneId getZone () {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone (ZoneId zone) {
        return this;
    }
}
