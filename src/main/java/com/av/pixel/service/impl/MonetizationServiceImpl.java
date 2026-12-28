package com.av.pixel.service.impl;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.InAppOwnershipType;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.model.Type;
import com.apple.itunes.storekit.verification.VerificationException;
import com.av.pixel.apple.AppStoreService;
import com.av.pixel.dao.Packages;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.enums.PurchaseStatusEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.google.PurchaseProcessingService;
import com.av.pixel.payments.AppleTransactionVerifier;
import com.av.pixel.payments.CreditGrantService;
import com.av.pixel.payments.CreditGrantService.Grant;
import com.av.pixel.payments.CreditGrantService.Outcome;
import com.av.pixel.payments.CreditGrantService.Result;
import com.av.pixel.payments.CreditGrantService.Source;
import com.av.pixel.repository.PackageRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.request.PaymentVerificationRequest;
import com.av.pixel.response.PaymentVerificationResponse;
import com.av.pixel.service.MonetizationService;
import com.av.pixel.service.NotificationService;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.TransactionService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
@Slf4j
@AllArgsConstructor
public class MonetizationServiceImpl implements MonetizationService {

    /** Test purchases cost nothing, so they give only enough credits to try the app. */
    private static final int TEST_PURCHASE_CREDITS = 10;

    private static final Pattern GOOGLE_TOKEN = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*");

    private final PackageRepository packageRepository;
    private final UserRepository userRepository;
    private final TransactionService transactionService;
    private final PurchaseProcessingService purchaseProcessingService;
    private final AppStoreService appStoreService;
    private final AppleTransactionVerifier appleTransactionVerifier;
    private final CreditGrantService creditGrantService;
    private final NotificationService notificationService;
    private final EmailService emailService;
    private final SesEmailService sesEmailService;

    @Override
    public void handleAdPayment (String userCode, String packageId, String adTxnId) {
        if (Objects.isNull(userRepository.findByCodeAndDeletedFalse(userCode))) {
            log.warn("Ad reward for an unknown user was ignored");
            return;
        }
        Packages packageInfo = packageRepository.getByPackageIdAndDeletedFalse(packageId);
        if (Objects.isNull(packageInfo)) {
            log.error("Ad reward {} is not in the packages table", packageId);
            return;
        }
        Result result = creditGrantService.grant(
                new Grant(Source.ADMOB, adTxnId, userCode, packageId, packageInfo.getCredits(), "AD"));
        if (Outcome.GRANTED.equals(result.outcome())) {
            afterwards("ad notification", () -> notificationService.addNewTokenNotification(userCode, packageInfo.getCredits()));
        }
    }

    @Override
    public PaymentVerificationResponse handlePayment (String userCode, PaymentVerificationRequest request) {
        if ("apple".equalsIgnoreCase(request.getPlatform())) {
            return handleApplePayment(userCode, request);
        }
        // Old Android versions send no platform
        return handleGooglePayment(userCode, request);
    }

    @Override
    public PaymentVerificationResponse handleGooglePayment (String userCode, PaymentVerificationRequest request) {
        String productId = request.getProductId();
        String purchaseToken = request.getPurchaseToken();
        requireUser(userCode);
        if (StringUtils.isBlank(purchaseToken)) {
            throw new Error("purchaseToken empty");
        }
        // The token becomes part of a web address. With "?x=1" behind it, one purchase would look like a new one.
        if (!GOOGLE_TOKEN.matcher(purchaseToken).matches()) {
            throw new Error("purchaseToken is not valid");
        }
        Packages packageInfo = findPackage(userCode, productId, "Google");
        if (Objects.isNull(packageInfo)) {
            return error("This pack is not available");
        }

        PaymentVerificationResponse checked = purchaseProcessingService.processGooglePurchase(productId, purchaseToken);
        if (!checked.isSuccess()) {
            return refused(Source.GOOGLE, userCode, productId, purchaseToken, "GOOGLE_PAYMENTS", checked);
        }
        PaymentVerificationResponse response = payOut(checked, packageInfo.getCredits(),
                new Grant(Source.GOOGLE, purchaseToken, userCode, productId, packageInfo.getCredits(), "GOOGLE_PAYMENTS"));
        if (response.isSuccess()) {
            purchaseProcessingService.consumeGooglePurchase(productId, purchaseToken);
        }
        return response;
    }

    @Override
    public PaymentVerificationResponse handleApplePayment (String userCode, PaymentVerificationRequest request) {
        String productId = request.getProductId();
        requireUser(userCode);
        if (StringUtils.isBlank(request.getReceiptData())) {
            throw new Error("receiptData required");
        }
        Packages packageInfo = findPackage(userCode, productId, "Apple");
        if (Objects.isNull(packageInfo)) {
            return error("This pack is not available");
        }

        String askedId = StringUtils.firstNonBlank(request.getTransactionId(), request.getPurchaseId());
        PaymentVerificationResponse checked = purchaseProcessingService.processApplePurchase(productId, request.getReceiptData(),
                askedId, id -> creditGrantService.isGranted(Source.APPLE, id));
        if (PurchaseProcessingService.NOT_IN_RECEIPT.equals(checked.getExceptionMsg())) {
            Optional<String> signed = appStoreService.fetchSignedTransaction(askedId);
            if (signed.isPresent()) {
                return handleAppleTransaction(userCode, signed.get());
            }
            log.error("[CRITICAL] Apple purchase {} of {} could not be checked", askedId, userCode);
            afterwards("error email", () -> emailService.sendPaymentErrorMail("Apple purchase could not be checked. Did this buyer pay?",
                    summary(userCode, productId, askedId)));
        }
        if (!checked.isSuccess()) {
            return refused(Source.APPLE, userCode, productId, askedId, "APPLE_RECEIPT", checked);
        }
        int credits = Boolean.TRUE.equals(checked.getTestUser()) ? TEST_PURCHASE_CREDITS : packageInfo.getCredits();
        // The id comes from Apple's answer, not from the app
        return payOut(checked, credits, new Grant(Source.APPLE, checked.getOrderId(), userCode, productId, credits, "APPLE_RECEIPT"));
    }

    @Override
    public PaymentVerificationResponse handleAppleTransaction (String userCode, String signedTransaction) {
        requireUser(userCode);
        if (StringUtils.isBlank(signedTransaction)) {
            throw new Error("signedTransaction required");
        }
        JWSTransactionDecodedPayload transaction;
        try {
            transaction = appleTransactionVerifier.verify(signedTransaction);
        } catch (VerificationException e) {
            log.warn("Apple transaction refused for {}: {}", userCode, e.getStatus());
            return error("Apple could not confirm this purchase");
        }

        String productId = transaction.getProductId();
        PaymentVerificationResponse checked = new PaymentVerificationResponse(PurchaseStatusEnum.SUCCESS,
                transaction.getTransactionId(), String.valueOf(transaction.getPurchaseDate()));
        if (transaction.getRevocationDate() != null) {
            checked.setStatus(PurchaseStatusEnum.FAILED).setExceptionMsg("This purchase was refunded");
            return refused(Source.APPLE, userCode, productId, transaction.getTransactionId(), "APPLE_TRANSACTION", checked);
        }
        if (!Type.CONSUMABLE.equals(transaction.getType())
                || InAppOwnershipType.FAMILY_SHARED.equals(transaction.getInAppOwnershipType())) {
            return error("This purchase is not a credit pack");
        }
        Packages packageInfo = findPackage(userCode, productId, "Apple");
        if (Objects.isNull(packageInfo)) {
            return error("This pack is not available");
        }
        boolean test = !Environment.PRODUCTION.equals(transaction.getEnvironment());
        checked.setTestUser(test);
        int credits = test ? TEST_PURCHASE_CREDITS : packageInfo.getCredits();
        return payOut(checked, credits, new Grant(Source.APPLE, transaction.getTransactionId(), userCode, productId, credits,
                "APPLE_TRANSACTION"));
    }

    private PaymentVerificationResponse payOut (PaymentVerificationResponse checked, int credits, Grant grant) {
        Result result = creditGrantService.grant(grant);
        if (Outcome.USED_BY_ANOTHER_ACCOUNT.equals(result.outcome())) {
            return error("This purchase was already used by another account");
        }
        if (Outcome.GRANTED.equals(result.outcome())) {
            String userCode = grant.userCode();
            afterwards("purchase notification", () -> notificationService.sendPaymentSuccessNotification(userCode, credits));
            afterwards("purchase email", () -> sesEmailService.sendPaymentMail("New payment made",
                    summary(userCode, grant.packageId(), checked.getOrderId()) + " credits " + credits, userCode));
        }
        // A repeat of a purchase that was already paid out is a success too, so the app can finish it.
        return checked.setUserCredits(result.balance());
    }

    private Packages findPackage (String userCode, String productId, String store) {
        Packages packageInfo = StringUtils.isBlank(productId) ? null : packageRepository.getByPackageIdAndDeletedFalse(productId);
        if (Objects.isNull(packageInfo) || Objects.isNull(packageInfo.getCredits())) {
            log.error("[CRITICAL] {} pack not found: {}", store, productId);
            afterwards("error email", () -> emailService.sendPaymentErrorMail(store + " pack not found", summary(userCode, productId, null)));
            return null;
        }
        return packageInfo;
    }

    private PaymentVerificationResponse refused (Source store, String userCode, String productId, String orderId, String source,
                                                 PaymentVerificationResponse checked) {
        if (StringUtils.isBlank(orderId) || creditGrantService.isGranted(store, orderId)) {
            // Never touch the record of a purchase that was paid out. It is what stops a second payout.
            return checked;
        }
        OrderStatusEnum status = switch (checked.getStatus()) {
            case PENDING -> OrderStatusEnum.PENDING;
            case FAILED -> OrderStatusEnum.FAILED;
            default -> OrderStatusEnum.ERROR;
        };
        transactionService.createOrUpdateTransaction(userCode, null, null, null, OrderTypeEnum.PURCHASE_CREDIT, orderId, productId,
                status, null, source, checked.getExceptionMsg());
        return checked;
    }

    private static PaymentVerificationResponse error (String message) {
        return new PaymentVerificationResponse(PurchaseStatusEnum.ERROR, null, null, message, null);
    }

    private static void requireUser (String userCode) {
        if (StringUtils.isBlank(userCode)) {
            throw new Error("user code empty");
        }
    }

    private static String summary (String userCode, String productId, String orderId) {
        return "user " + userCode + " pack " + productId + " order " + orderId;
    }

    /** The credits are already given at this point, so a failed email must not turn the purchase into an error. */
    private static void afterwards (String what, Runnable step) {
        try {
            step.run();
        } catch (Exception e) {
            log.error("{} failed: {}", what, e.getMessage(), e);
        }
    }
}
