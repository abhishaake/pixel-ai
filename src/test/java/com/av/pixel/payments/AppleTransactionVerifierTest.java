package com.av.pixel.payments;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.verification.VerificationException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.util.Base64;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Uses a home-made copy of Apple's certificate chain, so it also shows that only the right root is trusted. */
class AppleTransactionVerifierTest {

    private static final String APPLE_ROOT_SHA256 = "63343abfb89a6a03ebb57e9b3f5fa7be7c4f5c756f3017b3a8c488c3653e9179";

    private final Chain chain = new Chain();
    private final AppleTransactionVerifier verifier = new AppleTransactionVerifier(chain.root(), "our.app", 1L, false);

    @Test
    void acceptsProductionAndTestPurchases () throws Exception {
        assertEquals("t1", verifier.verify(chain.sign("our.app", "Production")).getTransactionId());
        assertEquals(Environment.SANDBOX, verifier.verify(chain.sign("our.app", "Sandbox")).getEnvironment());
    }

    @Test
    void refusesOtherAppsXcodePurchasesAndChangedData () {
        assertThrows(VerificationException.class, () -> verifier.verify(chain.sign("another.app", "Production")));
        assertThrows(VerificationException.class, () -> verifier.verify(chain.sign("our.app", "Xcode")));
        String[] parts = chain.sign("our.app", "Production").split("\\.");
        String other = chain.sign("our.app", "Sandbox").split("\\.")[1];
        assertThrows(VerificationException.class, () -> verifier.verify(parts[0] + "." + other + "." + parts[2]));
        assertThrows(VerificationException.class, () -> verifier.verify("rubbish"));
    }

    @Test
    void refusesAChainThatDoesNotEndAtApple () throws Exception {
        AppleTransactionVerifier real = new AppleTransactionVerifier("our.app", 1L, false);
        assertThrows(VerificationException.class, () -> real.verify(chain.sign("our.app", "Production")));
    }

    @Test
    void shipsApplesOwnRootCertificate () throws Exception {
        byte[] root = new ClassPathResource("apple/AppleRootCA-G3.cer").getContentAsByteArray();
        assertEquals(APPLE_ROOT_SHA256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(root)));
    }

    private static class Chain {
        private final KeyPair rootKey = key();
        private final KeyPair middleKey = key();
        private final KeyPair leafKey = key();
        private final X509Certificate root = certificate("root", rootKey, "root", rootKey, true, null);
        private final X509Certificate middle = certificate("middle", middleKey, "root", rootKey, true, "1.2.840.113635.100.6.2.1");
        private final X509Certificate leaf = certificate("leaf", leafKey, "middle", middleKey, false, "1.2.840.113635.100.6.11.1");

        byte[] root () {
            try {
                return root.getEncoded();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        String sign (String bundleId, String environment) {
            try {
                String payload = "{\"transactionId\":\"t1\",\"productId\":\"p\",\"type\":\"Consumable\",\"signedDate\":" + System.currentTimeMillis()
                        + ",\"bundleId\":\"" + bundleId + "\",\"environment\":\"" + environment + "\"}";
                JWSObject jws = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.ES256).x509CertChain(List.of(
                        Base64.encode(leaf.getEncoded()), Base64.encode(middle.getEncoded()), Base64.encode(root.getEncoded()))).build(),
                        new Payload(payload));
                jws.sign(new ECDSASigner((ECPrivateKey) leafKey.getPrivate()));
                return jws.serialize();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static KeyPair key () {
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(256);
                return generator.generateKeyPair();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static X509Certificate certificate (String name, KeyPair key, String issuer, KeyPair issuerKey, boolean ca, String oid) {
            try {
                Date from = new Date(System.currentTimeMillis() - 86_400_000L);
                Date to = new Date(System.currentTimeMillis() + 86_400_000L);
                var builder = new JcaX509v3CertificateBuilder(new X500Name("CN=" + issuer), BigInteger.valueOf(System.nanoTime()), from, to,
                        new X500Name("CN=" + name), key.getPublic());
                builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(ca));
                if (oid != null) {
                    builder.addExtension(new ASN1ObjectIdentifier(oid), false, DERNull.INSTANCE);
                }
                return new JcaX509CertificateConverter().getCertificate(
                        builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKey.getPrivate())));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
