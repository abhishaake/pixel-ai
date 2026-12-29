package com.av.pixel.credits;

/** The most that AI work may cost us in one UTC day, for everybody and for each user. */
public interface SpendLimit {

    enum Full { DAY, USER }

    /** @param day counts this job, or null when {@code full} says why there is no room */
    record Reserved (String day, Full full) {
    }

    /** Only looks, for an early answer. Null when there is room. */
    Full full (String userCode, long micros);

    /** Counts the whole job before its first paid step. A repeat finds the first answer again, also after midnight. */
    Reserved reserve (String jobKey, String userCode, long micros);

    /**
     * Puts the true cost in place of the reserved one, once.
     *
     * @param day null when nobody wrote it down. Then it is looked for
     */
    void correct (String jobKey, String day, long realMicros);

    /**
     * For something small that is no job, such as a question to a text model. There can be many thousands of them in a day,
     * so only the sums are counted, and a repeat counts again.
     */
    Reserved reserveSmall (String userCode, long micros);

    /** Puts the true cost in place of the reserved one. To be called once. */
    void correctSmall (String day, String userCode, long reservedMicros, long realMicros);
}
