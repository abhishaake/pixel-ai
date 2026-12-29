package com.av.pixel.google;

import com.av.pixel.apple.AppStoreService;
import com.av.pixel.apple.AppleInAppPurchase;
import com.av.pixel.apple.ApplePurchaseValidator;
import com.av.pixel.apple.AppleReceiptResponse;
import com.av.pixel.enums.PurchaseStatusEnum;
import com.av.pixel.google.ProductPurchase;
import com.av.pixel.helper.TransformUtil;
import com.av.pixel.response.PaymentVerificationResponse;
import com.av.pixel.service.impl.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

@Service
@Slf4j
@RequiredArgsConstructor
public class PurchaseProcessingService {

    public static final String NOT_IN_RECEIPT = "This purchase is not in the receipt";

    @Value("${apple.app-store.bundle-id}")
    private String appleBundleId;

    final GooglePlayService apiService;
    final AppStoreService appStoreService;
    final EmailService emailService;

    public PaymentVerificationResponse processGooglePurchase(String productId, String purchaseToken) {
        try {
            ProductPurchase response = apiService.verifyProductPurchase(productId, purchaseToken);

            if (PurchaseValidator.isSuccessfulPurchase(response)) {

                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.SUCCESS,
                        response.getOrderId(),
                        response.getPurchaseTimeMillis()
                );
            }
            else if (PurchaseValidator.isPendingPurchase(response)) {
                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.PENDING,
                        response.getOrderId(),
                        response.getPurchaseTimeMillis()
                );
            }
            else if (PurchaseValidator.isCanceledPurchase(response)) {
                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.FAILED,
                        response.getOrderId(),
                        response.getPurchaseTimeMillis()
                );
            }
            else {
                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.UNKNOWN,
                        response.getOrderId(),
                        response.getPurchaseTimeMillis()
                );
            }
        } catch (Exception e) {
            log.error("[CRITICAL] error : {}", e.getMessage(), e);
            emailService.sendPaymentErrorMail( "processPurchase error : " + e.getMessage(), TransformUtil.toJson( Arrays.stream(e.getStackTrace()).limit(10)));
            return new PaymentVerificationResponse(
                    PurchaseStatusEnum.ERROR,
                    null,
                    null,
                    e.getMessage(),
                    null
            );
        }
    }

    /**
     * Tells Google the purchase was delivered. Call only after the credits were given: until then Google keeps the
     * purchase open, so the app can send it again.
     */
    public void consumeGooglePurchase(String productId, String purchaseToken) {
        try {
            if (!PurchaseValidator.isConsumed(apiService.verifyProductPurchase(productId, purchaseToken))) {
                apiService.consumePurchase(productId, purchaseToken);
            }
        } catch (Exception e) {
            log.error("[CRITICAL] Google purchase could not be consumed : {}", e.getMessage(), e);
            emailService.sendPaymentErrorMail("Google purchase given but not consumed : " + e.getMessage(), productId);
        }
    }

    /**
     * @param transactionId the purchase the app is asking about. Without it, the newest purchase that was not paid
     *                      out yet is used. When the receipt does not have it, the answer says {@link #NOT_IN_RECEIPT}.
     * @param alreadyPaidOut tells whether an Apple transaction id was used before
     */
    public PaymentVerificationResponse processApplePurchase(String productId, String receiptData, String transactionId,
                                                            Predicate<String> alreadyPaidOut) {
        try {
            AppleReceiptResponse response = appStoreService.verifyReceipt(receiptData);

            if (ApplePurchaseValidator.isSuccessfulPurchase(response)) {
                
                // Validate bundle ID
                if (!ApplePurchaseValidator.isValidBundleId(response, appleBundleId)) {
                    return new PaymentVerificationResponse(
                            PurchaseStatusEnum.ERROR,
                            null,
                            null,
                            "Bundle ID mismatch",
                            null
                    );
                }

                // Find the specific purchase for this product
                List<AppleInAppPurchase> purchases = ApplePurchaseValidator.findPurchases(response, productId);
                if (StringUtils.isNotBlank(transactionId) && !ApplePurchaseValidator.contains(response, transactionId)) {
                    // Never answer with another purchase: the app would close this one and the buyer would lose it.
                    return new PaymentVerificationResponse(PurchaseStatusEnum.ERROR, null, null, NOT_IN_RECEIPT, null);
                }
                AppleInAppPurchase purchase = StringUtils.isNotBlank(transactionId)
                        ? purchases.stream().filter(p -> p.getTransactionId().equals(transactionId)).findFirst().orElse(null)
                        : purchases.stream().filter(p -> !alreadyPaidOut.test(p.getTransactionId())).findFirst()
                                .or(() -> purchases.stream().findFirst()).orElse(null);
                if (purchase == null) {
                    return new PaymentVerificationResponse(
                            PurchaseStatusEnum.ERROR,
                            null,
                            null,
                            "Product not found in receipt, or refunded",
                            null
                    );
                }

                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.SUCCESS,
                        purchase.getTransactionId(),
                        purchase.getPurchaseDateMs(),
                        null,
                        null,
                        response.getIsSandbox()
                );
            }
            else if (ApplePurchaseValidator.isCanceledPurchase(response)) {
                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.FAILED,
                        null,
                        null,
                        appStoreService.getStatusMessage(response.getStatus()),
                        null
                );
            }
            else {
                return new PaymentVerificationResponse(
                        PurchaseStatusEnum.ERROR,
                        null,
                        null,
                        appStoreService.getStatusMessage(response.getStatus()),
                        null
                );
            }
        } catch (Exception e) {
            log.error("[CRITICAL] Apple purchase processing error : {}", e.getMessage(), e);
            emailService.sendPaymentErrorMail("Apple purchase processing error : " + e.getMessage(), TransformUtil.toJson(Arrays.stream(e.getStackTrace()).limit(10)));
            return new PaymentVerificationResponse(
                    PurchaseStatusEnum.ERROR,
                    null,
                    null,
                    e.getMessage(),
                    null
            );
        }
    }
}
