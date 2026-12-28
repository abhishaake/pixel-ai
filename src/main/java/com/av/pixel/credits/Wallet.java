package com.av.pixel.credits;

/**
 * Credits set aside for a job, taken when it is delivered and returned when it is not. Each call is one step in the
 * database and safe to repeat, also from two servers.
 */
public interface Wallet {

    enum Held { HELD, TOO_FEW, SETTLED_BEFORE }

    enum Settled { NOW, BEFORE, NOT_FOUND }

    record Balance (int credits, int held) {
    }

    Held hold (String userCode, String jobKey, int credits);

    Settled take (String userCode, String jobKey);

    /** @param credits what was set aside, used only when the record of it was lost */
    Settled giveBack (String userCode, String jobKey, int credits);

    Balance balance (String userCode);
}
