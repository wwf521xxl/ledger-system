package com.ledger.config;

import com.ledger.domain.BatchStatus;
import com.ledger.repo.UploadBatchRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ImportRecovery {
    private final UploadBatchRepository batches;

    public ImportRecovery(UploadBatchRepository batches) {
        this.batches = batches;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void resetInterrupted() {
        var stuck = batches.findByStatusOrderByCreatedAtAsc(BatchStatus.PARSING);
        for (var b : stuck) {
            b.setStatus(BatchStatus.PENDING);
            b.setRejectReason("服务重启，已重置为待审核");
        }
        if (!stuck.isEmpty()) batches.saveAll(stuck);
    }
}
