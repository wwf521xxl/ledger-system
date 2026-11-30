package com.ledger.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "upload_batches")
@Getter
@Setter
@NoArgsConstructor
public class UploadBatch {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private AppUser uploader;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    @Column(name = "biz_month", nullable = false, length = 7)
    private String month;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BatchStatus status = BatchStatus.PENDING;

    @Column(name = "stored_dir", nullable = false, length = 500)
    private String storedDir;

    @Column(nullable = false)
    private long rows;

    @Column(nullable = false)
    private long errors;

    @Column(name = "inserted_rows", nullable = false)
    private long insertedRows;

    @Column(name = "duplicate_rows", nullable = false)
    private long duplicateRows;

    @Column(name = "error_details", length = 8000)
    private String errorDetails;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "reviewed_by", length = 60)
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "reject_reason", length = 500)
    private String rejectReason;
}
