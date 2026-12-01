package com.medicore.hms.integration;

import com.medicore.hms.patient.PatientService;
import com.medicore.hms.platform.FieldCrypto;
import com.medicore.hms.platform.Uuid7;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Messages to patients and to other systems. This is the stand-in: nothing leaves the application, each message is
 * recorded. A real adapter would send what is recorded here.
 */
@Service
public class Notifications {

    private static final Logger log = LoggerFactory.getLogger(Notifications.class);

    private final JdbcClient jdbc;
    private final FieldCrypto crypto;
    private final PatientService patients;
    private final List<String> channels;
    private final boolean printCodes;

    Notifications(JdbcClient jdbc, FieldCrypto crypto, PatientService patients,
                  @Value("${medicore.integrations.channels:SMS}") List<String> channels,
                  @Value("${medicore.integrations.print-codes:false}") boolean printCodes) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.patients = patients;
        this.channels = channels;
        this.printCodes = printCodes;
    }

    /** A notice to a patient who has agreed to messages. The text must carry no results, diagnoses or medicines. */
    @Transactional
    public void notice(UUID patientId, String purpose, String text) {
        if (!patients.hasConsent(patientId, "SMS_WHATSAPP")) return;
        var contact = patients.contact(patientId);
        for (String channel : channels) {
            String to = channel.equals("EMAIL") ? contact.email() : contact.phone();
            if (to != null) record(channel, patientId, to, text, purpose, false);
        }
    }

    /** Sent because the patient has just asked for it, so no consent is looked for. Staff never see the code. */
    @Transactional
    public void signInCode(UUID patientId, String phone, String code) {
        record("SMS", patientId, phone, "Your sign-in code is " + code + ". It works once and for 5 minutes.", "SIGN_IN_CODE", true);
        if (printCodes) log.warn("DEMO ONLY (medicore.integrations.print-codes): portal sign-in code {}", code);
    }

    void record(String channel, UUID patientId, String to, String body, String purpose, boolean secret) {
        jdbc.sql("""
                insert into integration.message (id, channel, patient_id, recipient_enc, body_enc, purpose, secret)
                values (?, ?, ?, ?, ?, ?, ?)""")
                .params(Uuid7.next(), channel, patientId, crypto.encrypt(to), crypto.encrypt(body), purpose, secret).update();
    }
}
