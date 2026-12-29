package com.av.pixel.accounts;

import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.offers.Offer;
import com.av.pixel.offers.Offers;
import com.av.pixel.repository.UserRepository;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Component
@Slf4j
@AllArgsConstructor
public class MeView {

    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final Wallet wallet;
    private final Codes codes;
    private final FreePictures freePictures;
    private final Offers offers;

    /** Without the job, so that a job can carry it too. */
    public Me of (String userCode) {
        User user = userRepository.findByCodeAndDeletedFalse(userCode);
        if (user == null) {
            throw new AuthenticationException();
        }
        Balance balance = wallet.balance(userCode);
        List<String> family = codes.of(userCode);
        return new Me(balance.credits(), balance.held(), freePictures.left(userCode), who(family),
                user.getConsentVersion() == null ? 0 : user.getConsentVersion(), user.getConsentStopped() == null ? null : true,
                Boolean.TRUE.equals(user.getGuest()), storeId(userCode), offer(userCode, family), null);
    }

    /** Nothing about an offer may stop what the app needs to know. */
    private Offer offer (String userCode, List<String> family) {
        try {
            return offers.shown(family);
        } catch (RuntimeException e) {
            log.error("The offer of {} could not be read: {}", userCode, e.getClass().getSimpleName());
            return null;
        }
    }

    /** Never changes for a user, and does not show the code. Apple takes only a UUID. */
    public static String storeId (String userCode) {
        return UUID.nameUUIDFromBytes(("pixel-store:" + userCode).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Whether this person ever bought something, in an old app too. */
    public static boolean hasPaid (MongoTemplate mongoTemplate, List<String> family) {
        return mongoTemplate.exists(Query.query(Criteria.where("userCode").in(family)
                .and("orderType").is(OrderTypeEnum.PURCHASE_CREDIT).and("status").is(OrderStatusEnum.SUCCESS)), Transactions.class);
    }

    private String who (List<String> family) {
        if (hasPaid(mongoTemplate, family)) {
            return "paid";
        }
        // Everything but the free picture was paid with credits, in old apps too, so the sum of them tells it.
        boolean made = mongoTemplate.exists(Query.query(Criteria.where("userCode").in(family).and("utilised").gt(0)), UserCredit.class);
        return made ? "unpaid" : "new";
    }
}
