package com.ktc4.pusan4.judgment.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "limit_bucket_entry")
class LimitBucketEntryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "tax_year", nullable = false)
    private int taxYear;

    @Column(name = "bucket_code", nullable = false)
    private String bucketCode;

    @Column(name = "judgment_id", nullable = false)
    private UUID judgmentId;

    @Column(name = "tagged_amount", nullable = false)
    private long taggedAmount;

    @Column(name = "allowed_amount", nullable = false)
    private long allowedAmount;

    @Column(nullable = false)
    private String state;

    protected LimitBucketEntryEntity() {
    }

    void finalizeEntry() {
        this.state = "확정";
    }
}
