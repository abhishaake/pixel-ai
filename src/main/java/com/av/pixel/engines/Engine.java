package com.av.pixel.engines;

import java.time.Duration;
import java.util.Map;

/** One company that runs AI models. Its errors never leave this package: they can repeat prompts and addresses. */
public interface Engine {

    /** The name used in {@code AiModel.provider} */
    String provider ();

    /** False while no key is set. */
    boolean isOn ();

    /** @param callback address to call when it is finished, or null */
    record Work (String endpoint, Map<String, Object> input, String callback, Duration startWithin) {
    }

    record Sent (String requestId, String statusUrl, String resultUrl, String cancelUrl) {
    }

    enum State { WAITING, FINISHED, REFUSED, BROKEN, GONE }

    /**
     * @param file  address of the result when FINISHED
     * @param code  short word for the log when it did not work. With WAITING: why we do not know more, null when it is really being made
     * @param paid  false when we surely do not pay for it
     */
    record Look (State state, String file, String code, boolean paid) {
    }

    /** @throws NotSent when it did not take the work, or when nobody can tell */
    Sent send (Work work) throws NotSent;

    /**
     * The addresses of work of which only the id is known, because the answer to {@link #send} got lost.
     *
     * @return null when they cannot be known
     */
    Sent find (String endpoint, String requestId);

    /** Asks whether it is finished and reads the answer. An outage counts as WAITING. */
    Look look (Sent sent, String resultField);

    /** TOO_LATE: it had already finished, so the result can be collected. UNKNOWN: nobody can tell, it may still run or be finished. */
    enum Cancelled { YES, TOO_LATE, UNKNOWN }

    Cancelled cancel (Sent sent);

    /** Only from the hosts of this company, without following redirects. */
    byte[] download (String file, int atMostBytes);

    class NotSent extends Exception {

        public enum Why { TRY_AGAIN, NEVER, REFUSED, ACCOUNT, UNKNOWN }

        private final Why why;

        public NotSent (Why why, String code) {
            super(code);
            this.why = why;
        }

        /** UNKNOWN: it may have taken the work. ACCOUNT: our key or balance is the problem. */
        public Why why () {
            return why;
        }
    }
}
