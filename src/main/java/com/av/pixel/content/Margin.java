package com.av.pixel.content;

import com.av.pixel.content.draft.StorePage.Pack;

import java.util.List;

/** What is left of a sale after Apple, tax, refunds, failed work, safety checks and the AI itself. */
public final class Margin {

    public static final int LOWEST_PERCENT = 60;
    /** For a pack that is a special offer. It does not count in {@link #percent}, or no effect would be dear enough any more. */
    public static final int LOWEST_OFFER_PERCENT = 35;

    private static final double AFTER_TAX = 0.92;
    private static final double AFTER_REFUNDS = 0.95;
    private static final double AFTER_APPLE = 0.70;
    private static final double WITH_FAILED_WORK = 1.10;
    private static final double VIDEO_SAFETY_USD = 0.03;
    private static final double IMAGE_SAFETY_USD = 0.005;

    private Margin () {
    }

    /** For the pack that gives the most credits for the money, so every other pack earns more. */
    public static int percent (long costMicros, boolean video, int credits, List<Pack> packs) {
        double earnedPerCredit = packs.stream()
                .filter(pack -> pack.getCredits() > 0)
                .mapToDouble(pack -> earned(pack.getUsdCents()) / pack.getCredits())
                .min().orElse(0);
        if (earnedPerCredit <= 0 || credits <= 0) {
            return 0;
        }
        double cost = costMicros / 1_000_000.0 * WITH_FAILED_WORK + (video ? VIDEO_SAFETY_USD : IMAGE_SAFETY_USD);
        return (int) Math.round(100 * (1 - cost / (credits * earnedPerCredit)));
    }

    /**
     * What is left of one pack when its credits are spent on what costs us the most that {@link #LOWEST_PERCENT} allows.
     *
     * @param normal the packs of the credits page, which decide how dear the AI may be
     */
    public static int ofPack (int credits, int usdCents, List<Pack> normal) {
        double earned = earned(usdCents);
        if (earned <= 0) {
            return 0;
        }
        double dearest = normal.stream().filter(pack -> pack.getCredits() > 0)
                .mapToDouble(pack -> earned(pack.getUsdCents()) / pack.getCredits()).min().orElse(0);
        return (int) Math.round(100 * (1 - (100 - LOWEST_PERCENT) / 100.0 * credits * dearest / earned));
    }

    private static double earned (int usdCents) {
        return usdCents / 100.0 * AFTER_TAX * AFTER_REFUNDS * AFTER_APPLE;
    }
}
