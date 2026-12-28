package com.av.pixel.safety;

/** Too much is going on at the moment. Trying again later can work, unlike with a broken file. */
public class Busy extends RuntimeException {

    private final boolean begun;

    public Busy () {
        this(true);
    }

    /** @param begun false when it only waited for a place, so nothing was spent on it */
    public Busy (boolean begun) {
        super("busy");
        this.begun = begun;
    }

    public boolean hasBegun () {
        return begun;
    }
}
