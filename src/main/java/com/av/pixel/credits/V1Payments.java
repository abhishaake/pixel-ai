package com.av.pixel.credits;

import com.av.pixel.credits.Wallet.Held;
import com.av.pixel.credits.Wallet.Settled;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.service.SesEmailService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * How work of the old apps is paid: its credits are set aside before anything is sent, like those of a job. Paying
 * afterwards let two requests at the same time spend the same credits.
 */
@Component
@Slf4j
@AllArgsConstructor
public class V1Payments {

    static final String KEY = "v1:";

    private final Wallet wallet;
    private final CreditHistory history;
    private final SesEmailService sesEmailService;

    /** @return the key for the two calls below, or null when it costs nothing */
    public String hold (String userCode, int credits) {
        if (credits <= 0) {
            return null;
        }
        String key = KEY + UUID.randomUUID();
        if (wallet.hold(userCode, key, credits) != Held.HELD) {
            throw new Error(HttpStatus.PAYMENT_REQUIRED, "Not enough credits");
        }
        return key;
    }

    public void take (String userCode, String key, int credits, OrderTypeEnum type, String orderId) {
        if (key == null) {
            return;
        }
        if (wallet.take(userCode, key) != Settled.NOW) {
            log.warn("{} {} was already settled", type, orderId);
            return;
        }
        history.spent(key, userCode, credits, wallet.balance(userCode).credits(), type, orderId);
        sesEmailService.sendMilestoneMail(userCode);
    }

    public void giveBack (String userCode, String key, int credits) {
        if (key != null) {
            wallet.giveBack(userCode, key, credits);
        }
    }
}
