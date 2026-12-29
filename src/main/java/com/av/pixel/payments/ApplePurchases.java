package com.av.pixel.payments;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.InAppOwnershipType;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.model.Type;
import com.apple.itunes.storekit.verification.VerificationException;
import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.MeView;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Error;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.CreditGrantService.Grant;
import com.av.pixel.payments.CreditGrantService.Outcome;
import com.av.pixel.payments.CreditGrantService.Result;
import com.av.pixel.payments.CreditGrantService.Source;
import com.av.pixel.service.SesEmailService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Credit packs bought in the 8.0 app. Sending the same purchase again is always safe. */
@Service
@Slf4j
@AllArgsConstructor
public class ApplePurchases {

    private static final int MOST_AT_ONCE = 10;
    private static final String HISTORY_SOURCE = "APPLE_TRANSACTION";

    private final Codes codes;
    private final AppleTransactionVerifier verifier;
    private final Packs packs;
    private final SandboxDays sandboxDays;
    private final CreditGrantService grants;
    private final SesEmailService mail;
    private final Offers offers;

    /** After the first four the app finishes the purchase with Apple. After the other two it sends it again later. */
    public enum State { ADDED, BEFORE, USED, REFUNDED, UNKNOWN, LATER }

    /** @param credits what this purchase gave, now or before */
    public record Taken (State state, int credits) {
    }

    public Taken take (String userCode, String signedTransaction) {
        if (!codes.isOpen(userCode)) {
            throw new AuthenticationException();
        }
        JWSTransactionDecodedPayload transaction;
        try {
            transaction = verifier.verify(signedTransaction);
        } catch (VerificationException | RuntimeException e) {
            log.warn("An Apple purchase of {} could not be checked: {}", userCode,
                    e instanceof VerificationException refused ? refused.getStatus() : e.getClass().getSimpleName());
            return nothing(State.LATER);
        }
        if (transaction.getRevocationDate() != null) {
            log.info("Apple took back purchase {} of {}", transaction.getTransactionId(), userCode);
            return nothing(State.REFUNDED);
        }
        try {
            return payOut(userCode, transaction);
        } catch (Error e) {
            // Another request is busy with the same purchase.
            log.warn("Apple purchase {} of {} has to wait: {}", transaction.getTransactionId(), userCode, e.getMessage());
            return nothing(State.LATER);
        }
    }

    private Taken payOut (String userCode, JWSTransactionDecodedPayload transaction) {
        String id = transaction.getTransactionId();
        // First, so neither a limit nor a pack that is gone can stop a purchase that already counts
        Optional<Result> before = grants.again(Source.APPLE, id, userCode, HISTORY_SOURCE);
        String productId = transaction.getProductId();
        if (before.isPresent()) {
            tellOffers(userCode, productId, id, before.get());
            return taken(before.get());
        }

        Integer credits = packs.credits(productId);
        if (credits == null || !Type.CONSUMABLE.equals(transaction.getType())
                || InAppOwnershipType.FAMILY_SHARED.equals(transaction.getInAppOwnershipType())) {
            log.error("[CRITICAL] {} bought something that is no credit pack: product {}, purchase {}", userCode, productId, id);
            return nothing(State.UNKNOWN);
        }
        List<String> family = codes.of(userCode);
        UUID buyer = transaction.getAppAccountToken();
        if (buyer != null && family.stream().map(MeView::storeId).noneMatch(buyer.toString()::equals)) {
            log.warn("Apple purchase {} was made by another user than {}, who gets the credits", id, userCode);
        }
        boolean isTest = !Environment.PRODUCTION.equals(transaction.getEnvironment());
        Integer quantity = transaction.getQuantity();
        Grant grant = new Grant(Source.APPLE, id, userCode, productId, credits * (quantity == null ? 1 : Math.clamp(quantity, 1, MOST_AT_ONCE)),
                HISTORY_SOURCE);
        if (isTest && !sandboxDays.reserve(grant.claimId(), family)) {
            log.warn("Test purchase {} of {} is over the limit", id, userCode);
            return nothing(State.LATER);
        }
        Result result = grants.grant(grant);
        if (result.outcome() == Outcome.GRANTED) {
            tell(grant, isTest);
        }
        tellOffers(userCode, productId, id, result);
        return taken(result);
    }

    /** The credits are already given, so a mail that cannot be sent must not turn the purchase into an error. */
    private void tell (Grant grant, boolean isTest) {
        try {
            mail.sendPaymentMail("New payment made", (isTest ? "Test purchase: " : "") + "user " + grant.userCode() + " pack " + grant.packageId()
                    + " order " + grant.storeTransactionId() + " credits " + grant.credits());
        } catch (RuntimeException e) {
            log.error("The mail about purchase {} was not sent: {}", grant.storeTransactionId(), e.getClass().getSimpleName());
        }
    }

    /** Only afterwards: whether there is an offer never decides about credits, and nothing that goes wrong with it either. */
    private void tellOffers (String userCode, String productId, String id, Result result) {
        if (result.outcome() == Outcome.USED_BY_ANOTHER_ACCOUNT) {
            return;
        }
        try {
            offers.bought(userCode, productId, id);
        } catch (RuntimeException e) {
            log.error("The offer of {} could not be closed after purchase {}: {}", userCode, id, e.getClass().getSimpleName());
        }
    }

    private static Taken taken (Result result) {
        return new Taken(switch (result.outcome()) {
            case GRANTED -> State.ADDED;
            case ALREADY_GRANTED -> State.BEFORE;
            case USED_BY_ANOTHER_ACCOUNT -> State.USED;
        }, result.credits());
    }

    private static Taken nothing (State state) {
        return new Taken(state, 0);
    }
}
