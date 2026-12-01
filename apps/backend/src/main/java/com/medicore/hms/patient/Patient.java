package com.medicore.hms.patient;

import com.medicore.hms.platform.BaseEntity;
import com.medicore.hms.platform.FieldCrypto.Encrypted;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLRestriction;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(schema = "patient", name = "patient")
@SQLRestriction("deleted_at is null")
class Patient extends BaseEntity {

    enum Sex { MALE, FEMALE, OTHER, UNKNOWN }

    String mrn;
    String givenName;
    String familyName;
    @Enumerated(EnumType.STRING) Sex sex;
    LocalDate dateOfBirth;
    boolean dobEstimated;
    @Convert(converter = Encrypted.class) @Column(name = "phone_enc") String phone;
    String phoneHash;
    @Convert(converter = Encrypted.class) @Column(name = "email_enc") String email;
    String addressLine;
    String city;
    String state;
    String pincode;
    UUID facilityId;
    boolean restricted;
    String noticeVersion;

    @ElementCollection
    @CollectionTable(schema = "patient", name = "patient_identifier", joinColumns = @JoinColumn(name = "patient_id"))
    List<Identifier> identifiers = new ArrayList<>();

    @ElementCollection
    @CollectionTable(schema = "patient", name = "emergency_contact", joinColumns = @JoinColumn(name = "patient_id"))
    List<EmergencyContact> emergencyContacts = new ArrayList<>();

    @ElementCollection
    @CollectionTable(schema = "patient", name = "insurance_policy", joinColumns = @JoinColumn(name = "patient_id"))
    List<InsurancePolicy> insurance = new ArrayList<>();

    UUID sameAs; // set when an unidentified record is matched to this person's earlier one

    String fullName() {
        return familyName == null ? givenName : givenName + " " + familyName;
    }

    enum IdentifierType { ABHA_NUMBER, ABHA_ADDRESS, AADHAAR_LAST4, PASSPORT, VOTER_ID, PAN, OTHER }

    @Embeddable
    record Identifier(@Enumerated(EnumType.STRING) IdentifierType type,
                      @Convert(converter = Encrypted.class) @Column(name = "value_enc") String value,
                      String valueHash) {}

    @Embeddable
    record EmergencyContact(String name, String relationship,
                            @Convert(converter = Encrypted.class) @Column(name = "phone_enc") String phone) {}

    enum Scheme { PMJAY, CGHS, ECHS, ESIC, STATE_SCHEME, PRIVATE, CORPORATE }

    @Embeddable
    record InsurancePolicy(@Enumerated(EnumType.STRING) Scheme scheme, String payerName,
                           @Convert(converter = Encrypted.class) @Column(name = "policy_no_enc") String policyNumber,
                           LocalDate validUntil) {}
}
