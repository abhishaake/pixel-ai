package com.av.pixel.payments;

import com.av.pixel.accounts.Codes;
import com.av.pixel.cache.RLock;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.Transactions;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.service.UserCreditService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The only way to add credits for a purchase or an ad. Each store transaction pays out once, also when the same
 * request arrives twice, on two servers, or again after a crash half way.
 */
@Service
@Slf4j
@AllArgsConstructor
public class CreditGrantService {

    private final MongoTemplate mongoTemplate;
    private final TransactionRepository transactionRepository;
    private final UserCreditService userCreditService;
    private final RLock rLock;
    private final Codes codes;

    public enum Source { APPLE, GOOGLE, ADMOB }

    public enum Outcome { GRANTED, ALREADY_GRANTED, USED_BY_ANOTHER_ACCOUNT }

    /**
     * @param balance the credits the user has now, or null when another account used this transaction
     * @param credits what this transaction gave, now or before. 0 when another account used it
     */
    public record Result(Outcome outcome, Integer balance, int credits) {
    }

    /** @param storeTransactionId the id the store itself confirmed, never one the app sent */
    public record Grant(Source source, String storeTransactionId, String userCode, String packageId, int credits,
                        String historySource) {

        String claimId () {
            return claimIdOf(source, storeTransactionId);
        }
    }

    public boolean isGranted (Source source, String storeTransactionId) {
        CreditClaim claim = mongoTemplate.findById(claimIdOf(source, storeTransactionId), CreditClaim.class);
        return claim != null && claim.getCreditedAt() != null || !paidRecords(storeTransactionId).isEmpty();
    }

    public Result grant (Grant grant) {
        if (StringUtils.isAnyBlank(grant.storeTransactionId(), grant.userCode()) || grant.credits() <= 0) {
            throw new Error("This purchase is missing details");
        }
        return alone(grant.claimId(), () -> known(grant.source(), grant.storeTransactionId(), grant.userCode(), grant.historySource()).orElseGet(() -> {
            CreditClaim mine = create(grant);
            CreditClaim claim = mine == null ? mongoTemplate.findById(grant.claimId(), CreditClaim.class) : mine;
            return payOut(grant.source(), grant.storeTransactionId(), grant.userCode(), grant.historySource(), claim, mine != null);
        }));
    }

    /** For a transaction that may have come here before. One that stopped half way is finished. @return empty when it is new */
    public Optional<Result> again (Source source, String storeTransactionId, String userCode, String historySource) {
        return alone(claimIdOf(source, storeTransactionId), () -> known(source, storeTransactionId, userCode, historySource));
    }

    private <T> T alone (String claimId, Supplier<T> step) {
        String lockKey = "credit_claim_" + claimId;
        if (!rLock.tryLock(lockKey, 5000)) {
            throw new Error(HttpStatus.CONFLICT, "This purchase is already being checked. Please try again");
        }
        try {
            return step.get();
        } finally {
            rLock.unlock(lockKey);
        }
    }

    private Optional<Result> known (Source source, String storeTransactionId, String userCode, String historySource) {
        CreditClaim claim = mongoTemplate.findById(claimIdOf(source, storeTransactionId), CreditClaim.class);
        if (claim != null) {
            return Optional.of(payOut(source, storeTransactionId, userCode, historySource, claim, false));
        }
        // Purchases from before this table existed are only in the payment history.
        List<Transactions> earlier = paidRecords(storeTransactionId);
        if (earlier.isEmpty()) {
            return Optional.empty();
        }
        List<String> family = codes.of(userCode);
        return Optional.of(earlier.stream().filter(row -> family.contains(row.getUserCode())).findFirst()
                .map(row -> new Result(Outcome.ALREADY_GRANTED, balance(family), row.getCreditsInvolved() == null ? 0 : row.getCreditsInvolved()))
                .orElseGet(() -> usedByAnother(source, userCode)));
    }

    /**
     * Whoever joined an account is the same person as the account.
     *
     * @param isNew this request made the claim. On another server somebody else can still be faster in paying it out to its owner
     */
    private Result payOut (Source source, String storeTransactionId, String userCode, String historySource, CreditClaim claim, boolean isNew) {
        List<String> family = codes.of(userCode);
        if (!family.contains(claim.getUserCode())) {
            if (claim.getCreditedAt() == null) {
                // Stopped half way. After our answer the store never sends it again, so its owner gets the credits now.
                addTo(claim, source, storeTransactionId, historySource);
                mongoTemplate.updateFirst(byId(claim.getId()), Update.update("creditedAt", new Date()), CreditClaim.class);
            }
            return usedByAnother(source, userCode);
        }
        if (claim.getCreditedAt() != null) {
            return new Result(Outcome.ALREADY_GRANTED, balance(family), claim.getCredits());
        }

        boolean added = addTo(claim, source, storeTransactionId, historySource);
        Update done = Update.update("creditedAt", new Date());
        boolean isFirst = false;
        if (added || isNew) {
            CreditClaim before = mongoTemplate.findAndModify(byId(claim.getId()), done.set("told", true), CreditClaim.class);
            isFirst = before != null && before.getTold() == null;
        } else {
            mongoTemplate.updateFirst(byId(claim.getId()), done, CreditClaim.class);
        }
        return new Result(isFirst ? Outcome.GRANTED : Outcome.ALREADY_GRANTED, balance(family), claim.getCredits());
    }

    /** Safe to repeat. @return whether they were added just now */
    private boolean addTo (CreditClaim claim, Source source, String storeTransactionId, String historySource) {
        // The amount on the claim counts, so a price change between two tries cannot change it. So does its user: if the first
        // try already added the credits to a guest, only the balance of that guest knows it.
        boolean added = userCreditService.addCreditsOnce(claim.getUserCode(), claim.getCredits(), claim.getId());
        if (paidRecords(storeTransactionId).isEmpty()) {
            writeHistory(source, storeTransactionId, historySource, claim, balance(codes.of(claim.getUserCode())));
        }
        return added;
    }

    private void writeHistory (Source source, String storeTransactionId, String historySource, CreditClaim claim, int balance) {
        Transactions row = new Transactions()
                .setUserCode(claim.getUserCode())
                .setCreditsBefore(balance - claim.getCredits())
                .setCreditsInvolved(claim.getCredits())
                .setCreditsAfter(balance)
                .setOrderType(Source.ADMOB.equals(source) ? OrderTypeEnum.AD_CREDIT : OrderTypeEnum.PURCHASE_CREDIT)
                .setOrderId(storeTransactionId)
                .setPackageId(claim.getPackageId())
                .setStatus(OrderStatusEnum.SUCCESS)
                .setSource(historySource)
                .setRetries(0);
        // The same id on every server, so the same purchase cannot be written twice
        row.setId(new ObjectId(UserTokenHelper.hash(claim.getId()).substring(0, 24)));
        row.setCreated(new Date());
        row.setUpdated(row.getCreated());
        try {
            mongoTemplate.insert(row);
        } catch (DuplicateKeyException e) {
            log.info("{} purchase is already in the history", source);
        }
    }

    /** @return null when somebody made it at the same moment */
    private CreditClaim create (Grant grant) {
        CreditClaim claim = new CreditClaim()
                .setId(grant.claimId())
                .setUserCode(grant.userCode())
                .setPackageId(grant.packageId())
                .setCredits(grant.credits())
                .setCreated(new Date());
        try {
            return mongoTemplate.insert(claim);
        } catch (DuplicateKeyException e) {
            return null;
        }
    }

    private static Result usedByAnother (Source source, String userCode) {
        log.warn("{} transaction was already used by another account. Asked by {}", source, userCode);
        return new Result(Outcome.USED_BY_ANOTHER_ACCOUNT, null, 0);
    }

    /** A guest that joined has nothing of its own any more. */
    private int balance (List<String> family) {
        Integer available = userCreditService.createNewUserCredit(family.getFirst()).getAvailable();
        return available == null ? 0 : available;
    }

    private List<Transactions> paidRecords (String storeTransactionId) {
        return transactionRepository.findAllByOrderIdAndStatusAndDeletedFalse(storeTransactionId, OrderStatusEnum.SUCCESS);
    }

    private static String claimIdOf (Source source, String storeTransactionId) {
        return source + ":" + storeTransactionId;
    }

    private static Query byId (String id) {
        return Query.query(Criteria.where("_id").is(id));
    }
}
