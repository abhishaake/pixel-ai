package com.av.pixel.notices;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Whether this server tells people that something is ready. All that the items need to know about messages. */
@Component
public class Notices {

    private final ApplePush apple;
    private final Features features;
    private final Semaphore calls = new Semaphore(0);

    public Notices (ApplePush apple, Features features) {
        this.apple = apple;
        this.features = features;
    }

    /** Without a key of Apple nothing is written down either, so nothing old is sent when the key comes later. */
    public boolean isOn () {
        return apple.isOn();
    }

    public boolean tellsJobs () {
        return isOn() && features.now().isReady();
    }

    /** There is something to do. Never waits and never fails. */
    public void wake () {
        calls.release();
    }

    /** Until somebody calls, or this time is over. */
    void await (Duration time) throws InterruptedException {
        if (calls.tryAcquire(time.toMillis(), TimeUnit.MILLISECONDS)) {
            calls.drainPermits();
        }
    }
}
