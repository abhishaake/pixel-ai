package com.av.pixel.service.impl;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.InAppOwnershipType;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.model.Type;
import com.apple.itunes.storekit.verification.VerificationException;
import com.apple.itunes.storekit.verification.VerificationStatus;
import com.av.pixel.apple.AppStoreService;
import com.av.pixel.apple.AppleInAppPurchase;
import com.av.pixel.apple.AppleReceipt;
import com.av.pixel.apple.AppleReceiptResponse;
import com.av.pixel.dao.Packages;
import com.av.pixel.exception.Error;
import com.av.pixel.google.GooglePlayService;
import com.av.pixel.google.ProductPurchase;
import com.av.pixel.google.PurchaseProcessingService;
import com.av.pixel.payments.AppleTransactionVerifier;
import com.av.pixel.payments.CreditGrantService;
import com.av.pixel.payments.CreditGrantService.Grant;
import com.av.pixel.payments.CreditGrantService.Outcome;
import com.av.pixel.payments.CreditGrantService.Result;
import com.av.pixel.payments.CreditGrantService.Source;
import com.av.pixel.dao.User;
import com.av.pixel.repository.PackageRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.request.PaymentVerificationRequest;
import com.av.pixel.service.NotificationService;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.TransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MonetizationServiceImplTest {

    private final PackageRepository packages = mock(PackageRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TransactionService history = mock(TransactionService.class);
    private final GooglePlayService google = mock(GooglePlayService.class);
    private final AppStoreService apple = mock(AppStoreService.class);
    private final AppleTransactionVerifier appleVerifier = mock(AppleTransactionVerifier.class);
    private final CreditGrantService grants = mock(CreditGrantService.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final EmailService email = mock(EmailService.class);
    private MonetizationServiceImpl service;

    @BeforeEach
    void setUp () {
        PurchaseProcessingService processing = new PurchaseProcessingService(google, apple, email);
        ReflectionTestUtils.setField(processing, "appleBundleId", "our.app");
        service = new MonetizationServiceImpl(packages, users, history, processing, apple, appleVerifier, grants, notifications, email,
                mock(SesEmailService.class));
        when(packages.getByPackageIdAndDeletedFalse("pack")).thenReturn(new Packages().setPackageId("pack").setCredits(285));
        when(grants.grant(any())).thenReturn(new Result(Outcome.GRANTED, 300, 285));
    }

    @Test
    void paysTheSignedInUserForTheIdAppleConfirmed () {
        receipt(false, purchase("real-1", 1, null));
        var response = service.handleApplePayment("P1", receiptRequest("real-1"));
        assertTrue(response.isSuccess());
        assertEquals(300, response.getUserCredits());
        assertEquals(new Grant(Source.APPLE, "real-1", "P1", "pack", 285, "APPLE_RECEIPT"), granted());
    }

    @Test
    void picksThePurchaseTheAppAsksAbout () {
        receipt(false, purchase("old", 1, null), purchase("new", 2, null));
        service.handleApplePayment("P1", receiptRequest("old"));
        assertEquals("old", granted().storeTransactionId());
    }

    @Test
    void picksAnUnpaidPurchaseWhenTheAppDoesNotSayWhich () {
        receipt(false, purchase("old", 1, null), purchase("new", 2, null));
        when(grants.isGranted(Source.APPLE, "new")).thenReturn(true);
        service.handleApplePayment("P1", receiptRequest(null));
        assertEquals("old", granted().storeTransactionId());
    }

    @Test
    void asksAppleWhenTheReceiptDoesNotHaveThePurchaseYet () throws Exception {
        receipt(false, purchase("old", 1, null));
        when(grants.isGranted(Source.APPLE, "old")).thenReturn(true);
        when(apple.fetchSignedTransaction("s1")).thenReturn(Optional.of("good"));
        when(appleVerifier.verify("good")).thenReturn(signed());
        assertTrue(service.handleApplePayment("P1", receiptRequest("s1")).isSuccess());
        assertEquals("s1", granted().storeTransactionId());
    }

    @Test
    void neverAnswersWithAnOlderPurchase () {
        receipt(false, purchase("old", 1, null), purchase("refunded", 2, "9"));
        when(apple.fetchSignedTransaction(any())).thenReturn(Optional.empty());
        assertFalse(service.handleApplePayment("P1", receiptRequest("new")).isSuccess());
        verify(email).sendPaymentErrorMail(any(), any());
        assertFalse(service.handleApplePayment("P1", receiptRequest("refunded")).isSuccess());
        verify(grants, never()).grant(any());
    }

    @Test
    void adRewardsNeedARealUser () {
        service.handleAdPayment("P9", "pack", "ad1");
        verify(grants, never()).grant(any());
        when(users.findByCodeAndDeletedFalse("P9")).thenReturn(new User());
        service.handleAdPayment("P9", "pack", "ad1");
        verify(grants).grant(any());
    }

    @Test
    void refundedAndForeignReceiptsPayNothing () {
        receipt(false, purchase("t", 1, "123"));
        assertFalse(service.handleApplePayment("P1", receiptRequest("t")).isSuccess());
        AppleReceiptResponse foreign = receipt(false, purchase("t", 1, null));
        foreign.getReceipt().setBundleId("another.app");
        assertFalse(service.handleApplePayment("P1", receiptRequest("t")).isSuccess());
        verify(grants, never()).grant(any());
    }

    @Test
    void testPurchasesGiveTenCredits () {
        receipt(true, purchase("t", 1, null));
        service.handleApplePayment("P1", receiptRequest("t"));
        assertEquals(10, granted().credits());
    }

    @Test
    void aFailedCheckNeverChangesThePaidRecord () {
        when(apple.verifyReceipt(any())).thenThrow(new RuntimeException("Apple is down"));
        when(grants.isGranted(Source.APPLE, "paid")).thenReturn(true);
        assertFalse(service.handleApplePayment("P1", receiptRequest("paid")).isSuccess());
        verifyNoInteractions(history);
    }

    @Test
    void repeatIsASuccessButAnotherAccountIsNot () {
        receipt(false, purchase("t", 1, null));
        when(grants.grant(any())).thenReturn(new Result(Outcome.ALREADY_GRANTED, 300, 285));
        assertTrue(service.handleApplePayment("P1", receiptRequest("t")).isSuccess());
        verifyNoInteractions(notifications);
        when(grants.grant(any())).thenReturn(new Result(Outcome.USED_BY_ANOTHER_ACCOUNT, null, 0));
        assertFalse(service.handleApplePayment("P2", receiptRequest("t")).isSuccess());
    }

    @Test
    void aFailedNotificationDoesNotFailThePurchase () {
        receipt(false, purchase("t", 1, null));
        doThrow(new RuntimeException("x")).when(notifications).sendPaymentSuccessNotification(any(), any());
        assertTrue(service.handleApplePayment("P1", receiptRequest("t")).isSuccess());
    }

    @Test
    void googleIsConsumedOnlyAfterTheCredits () throws Exception {
        googleSays(0);
        assertTrue(service.handlePayment("P1", googleRequest()).isSuccess());
        InOrder order = inOrder(grants, google);
        order.verify(grants).grant(any());
        order.verify(google).consumePurchase("pack", "token");
    }

    @Test
    void googleStaysOpenWhenTheCreditsFailOrThePaymentIsPending () throws Exception {
        googleSays(0);
        when(grants.grant(any())).thenThrow(new RuntimeException("database down"));
        try {
            service.handlePayment("P1", googleRequest());
        } catch (RuntimeException expected) {
            // the app tries again
        }
        googleSays(2);
        assertFalse(service.handlePayment("P1", googleRequest()).isSuccess());
        verify(google, never()).consumePurchase(any(), any());
    }

    @Test
    void aChangedGoogleTokenIsRefused () {
        for (String token : List.of("token?x=1", "token#a", "token/", "../token", "token%20", " token", "..")) {
            PaymentVerificationRequest request = googleRequest();
            request.setPurchaseToken(token);
            assertThrows(Error.class, () -> service.handlePayment("P1", request), token);
        }
        verifyNoInteractions(google);
    }

    @Test
    void signedAppleTransactions () throws Exception {
        when(appleVerifier.verify("good")).thenReturn(signed());
        assertTrue(service.handleAppleTransaction("P1", "good").isSuccess());
        assertEquals(new Grant(Source.APPLE, "s1", "P1", "pack", 285, "APPLE_TRANSACTION"), granted());
    }

    @Test
    void signedAppleTransactionsThatPayNothing () throws Exception {
        when(appleVerifier.verify("forged")).thenThrow(new VerificationException(VerificationStatus.VERIFICATION_FAILURE));
        when(appleVerifier.verify("refunded")).thenReturn(signed().revocationDate(5L));
        when(appleVerifier.verify("family")).thenReturn(signed().inAppOwnershipType(InAppOwnershipType.FAMILY_SHARED));
        when(appleVerifier.verify("subscription")).thenReturn(signed().type(Type.AUTO_RENEWABLE_SUBSCRIPTION));
        when(appleVerifier.verify("unknown")).thenReturn(signed().productId("other"));
        for (String token : List.of("forged", "refunded", "family", "subscription", "unknown")) {
            assertFalse(service.handleAppleTransaction("P1", token).isSuccess(), token);
        }
        verify(grants, never()).grant(any());
    }

    private Grant granted () {
        ArgumentCaptor<Grant> grant = ArgumentCaptor.forClass(Grant.class);
        verify(grants).grant(grant.capture());
        return grant.getValue();
    }

    private static JWSTransactionDecodedPayload signed () {
        return new JWSTransactionDecodedPayload().transactionId("s1").productId("pack").type(Type.CONSUMABLE)
                .purchaseDate(1L).environment(Environment.PRODUCTION);
    }

    private static PaymentVerificationRequest receiptRequest (String transactionId) {
        // The app's own userCode must be ignored
        return new PaymentVerificationRequest("P999", "pack", null, "receipt", transactionId, "apple", null);
    }

    private static PaymentVerificationRequest googleRequest () {
        return new PaymentVerificationRequest("P999", "pack", "token", null, null, "google", null);
    }

    private void googleSays (int state) throws Exception {
        ProductPurchase purchase = new ProductPurchase();
        purchase.setPurchaseState(state);
        purchase.setConsumptionState(0);
        purchase.setOrderId("GPA.1");
        when(google.verifyProductPurchase("pack", "token")).thenReturn(purchase);
    }

    private AppleReceiptResponse receipt (boolean sandbox, AppleInAppPurchase... purchases) {
        AppleReceipt receipt = new AppleReceipt();
        receipt.setBundleId("our.app");
        receipt.setInApp(new ArrayList<>(List.of(purchases)));
        AppleReceiptResponse response = new AppleReceiptResponse();
        response.setStatus(0);
        response.setReceipt(receipt);
        response.setIsSandbox(sandbox);
        when(apple.verifyReceipt("receipt")).thenReturn(response);
        return response;
    }

    private static AppleInAppPurchase purchase (String id, long time, String cancelled) {
        AppleInAppPurchase purchase = new AppleInAppPurchase();
        purchase.setProductId("pack");
        purchase.setTransactionId(id);
        purchase.setPurchaseDateMs(String.valueOf(time));
        purchase.setCancellationDateMs(cancelled);
        return purchase;
    }
}
