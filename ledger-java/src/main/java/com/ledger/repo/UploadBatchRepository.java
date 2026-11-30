package com.ledger.repo;

import com.ledger.domain.BatchStatus;
import com.ledger.domain.UploadBatch;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UploadBatchRepository extends JpaRepository<UploadBatch, Long> {
    List<UploadBatch> findByUploader_UsernameOrderByCreatedAtDesc(String username);
    List<UploadBatch> findByStatusOrderByCreatedAtAsc(BatchStatus status);
    List<UploadBatch> findAllByOrderByCreatedAtDesc();
    List<UploadBatch> findByStore_IdAndMonthAndIdNotOrderByCreatedAtDesc(Long storeId, String month, Long id);
    List<UploadBatch> findByStore_IdAndMonthAndStatusOrderByCreatedAtDesc(
            Long storeId, String month, BatchStatus status);
    java.util.Optional<UploadBatch> findFirstByStore_IdAndMonthOrderByCreatedAtDesc(Long storeId, String month);
    java.util.Optional<UploadBatch> findFirstByStore_IdAndMonthAndStatusOrderByReviewedAtDesc(
            Long storeId, String month, BatchStatus status);
    long countByStatus(BatchStatus status);
}
