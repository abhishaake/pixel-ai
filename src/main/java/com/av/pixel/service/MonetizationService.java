package com.av.pixel.service;

import com.av.pixel.request.PaymentVerificationRequest;
import com.av.pixel.response.PaymentVerificationResponse;

/** In every method userCode is the signed-in user, never a value the app sent. */
public interface MonetizationService {

    void handleAdPayment (String userCode, String packageId, String adTxnId);

    PaymentVerificationResponse handlePayment (String userCode, PaymentVerificationRequest request);

    PaymentVerificationResponse handleGooglePayment (String userCode, PaymentVerificationRequest request);

    /** For app versions before 8.0, which send a receipt. */
    PaymentVerificationResponse handleApplePayment (String userCode, PaymentVerificationRequest request);

    /** For the 8.0 app, which sends the transaction signed by Apple (StoreKit 2). */
    PaymentVerificationResponse handleAppleTransaction (String userCode, String signedTransaction);
}
