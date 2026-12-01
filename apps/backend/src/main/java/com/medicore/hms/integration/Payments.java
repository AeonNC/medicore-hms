package com.medicore.hms.integration;

import com.medicore.hms.billing.BillingService;
import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.Uuid7;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/**
 * The payment gateway port and its stand-in. A real gateway would be told about an intent and would later call the
 * webhook with a signature; the stand-in's demo page only exists when demo payments are switched on.
 */
@Service
public class Payments {

    private final JdbcClient jdbc;
    private final BillingService billing;
    private final byte[] secret;
    private final boolean demo;

    Payments(JdbcClient jdbc, BillingService billing, @Value("${medicore.integrations.payment-secret:}") String secret,
             @Value("${medicore.integrations.demo-payments:false}") boolean demo) {
        this.jdbc = jdbc;
        this.billing = billing;
        this.demo = demo;
        if (secret.isBlank()) {
            // Nobody outside can sign with a secret nobody knows.
            this.secret = new byte[32];
            new SecureRandom().nextBytes(this.secret);
        } else {
            this.secret = secret.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** The caller has checked that the bill is the patient's and that the amount is what is owed. */
    @Transactional
    public UUID start(UUID billId, UUID patientId, BigDecimal amount) {
        requireDemo();
        UUID id = Uuid7.next();
        jdbc.sql("insert into integration.payment_intent (id, bill_id, patient_id, amount) values (?, ?, ?, ?)")
                .params(id, billId, patientId, amount).update();
        return id;
    }

    /** The demo payment page saying the money was paid. */
    @Transactional
    public void demoConfirm(UUID intentId) {
        requireDemo();
        settle(intentId, true);
    }

    boolean signedBy(String body, String signature) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.US_ASCII);
            return signature != null && MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Applies a confirmation once: repeats of the same one change nothing. */
    @Transactional
    void settle(UUID intentId, boolean paid) {
        var intent = jdbc.sql("select bill_id, amount, status from integration.payment_intent where id = ? for update").param(intentId)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getString(3)}).optional()
                .orElseThrow(() -> ApiException.notFound("Payment"));
        if (!intent[2].equals("CREATED")) return;
        String status = !paid ? "FAILED"
                : billing.receiveOnline((UUID) intent[0], (BigDecimal) intent[1], "ONLINE-" + intentId) ? "PAID" : "REVIEW";
        jdbc.sql("update integration.payment_intent set status = ?, settled_at = now() where id = ?").params(status, intentId).update();
    }

    private void requireDemo() {
        if (!demo) throw new ApiException(HttpStatus.CONFLICT, "ONLINE_PAYMENT_OFF", "Online payment is not available. Pay at the hospital");
    }
}
