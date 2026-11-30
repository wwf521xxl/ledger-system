package com.ledger.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "upload_files")
@Getter
@Setter
@NoArgsConstructor
public class UploadFile {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "batch_id", nullable = false)
    private UploadBatch batch;

    @Column(nullable = false, length = 300)
    private String filename;

    @Column(nullable = false, length = 64)
    private String sha256;

    @Column(nullable = false)
    private long size;

    @Column(name = "stored_path", nullable = false, length = 500)
    private String storedPath;

    public UploadFile(UploadBatch batch, String filename, String sha256, long size, String storedPath) {
        this.batch = batch;
        this.filename = filename;
        this.sha256 = sha256;
        this.size = size;
        this.storedPath = storedPath;
    }
}
