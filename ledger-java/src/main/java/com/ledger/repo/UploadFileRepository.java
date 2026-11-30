package com.ledger.repo;

import com.ledger.domain.UploadFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UploadFileRepository extends JpaRepository<UploadFile, Long> {
    List<UploadFile> findByBatch_Id(Long batchId);
    Optional<UploadFile> findFirstBySha256(String sha256);
}
