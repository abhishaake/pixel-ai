package com.av.pixel.payments;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.verification.SignedDataVerifier;
import com.apple.itunes.storekit.verification.VerificationException;
import com.apple.itunes.storekit.verification.VerificationStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Set;

/** Checks that a StoreKit 2 transaction was signed by Apple for our app. */
@Component
public class AppleTransactionVerifier {

    private final SignedDataVerifier production;
    private final SignedDataVerifier sandbox;

    @Autowired
    public AppleTransactionVerifier (@Value("${apple.app-store.bundle-id}") String bundleId,
                                     @Value("${apple.app-store.app-id}") Long appId,
                                     @Value("${apple.app-store.online-checks:true}") boolean onlineChecks) throws IOException {
        this(new ClassPathResource("apple/AppleRootCA-G3.cer").getContentAsByteArray(), bundleId, appId, onlineChecks);
    }

    AppleTransactionVerifier (byte[] rootCertificate, String bundleId, Long appId, boolean onlineChecks) {
        this.production = new SignedDataVerifier(Set.of(new ByteArrayInputStream(rootCertificate)), bundleId, appId,
                Environment.PRODUCTION, onlineChecks);
        this.sandbox = new SignedDataVerifier(Set.of(new ByteArrayInputStream(rootCertificate)), bundleId, appId,
                Environment.SANDBOX, onlineChecks);
    }

    public JWSTransactionDecodedPayload verify (String signedTransaction) throws VerificationException {
        try {
            return production.verifyAndDecodeTransaction(signedTransaction);
        } catch (VerificationException e) {
            if (VerificationStatus.INVALID_ENVIRONMENT.equals(e.getStatus())) {
                // Test purchases, and the ones Apple's reviewers make.
                return sandbox.verifyAndDecodeTransaction(signedTransaction);
            }
            throw e;
        }
    }
}
