package com.ledger.service;

import com.ledger.domain.*;
import com.ledger.importer.LedgerParser;
import com.ledger.repo.AuditLogRepository;
import com.ledger.repo.UploadBatchRepository;
import com.ledger.repo.UploadFileRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ledger.repo.StoreRepository;
import org.springframework.transaction.annotation.Propagation;

@Service
public class ImportService {
    private final UploadBatchRepository batches;
    private final UploadFileRepository files;
    private final AuditLogRepository audits;
    private final StoreRepository stores;
    private final LedgerParser parser;
    private final JdbcTemplate jdbc;
    private final FlowQueryService flowQuery;
    private final BossService bossService;
    private final SummaryService summaryService;

    public ImportService(UploadBatchRepository batches, UploadFileRepository files,
                         AuditLogRepository audits, StoreRepository stores,
                         LedgerParser parser, JdbcTemplate jdbc, FlowQueryService flowQuery,
                         BossService bossService, SummaryService summaryService) {
        this.batches = batches;
        this.files = files;
        this.audits = audits;
        this.stores = stores;
        this.parser = parser;
        this.jdbc = jdbc;
        this.flowQuery = flowQuery;
        this.bossService = bossService;
        this.summaryService = summaryService;
    }

    public record ApproveResult(boolean ok, String message, long rows, long errors) {
    }

    @Transactional
    public ApproveResult approve(Long batchId, boolean overwrite, String reviewer) {
        UploadBatch batch = batches.findById(batchId).orElse(null);
        if (batch == null) return new ApproveResult(false, "批次不存在", 0, 0);
        if (batch.getStatus() == BatchStatus.APPROVED) {
            return new ApproveResult(false, "批次已通过", 0, 0);
        }
        // 同一店铺串行审批，防止两个管理员同时通过。
        stores.lockById(batch.getStore().getId()).orElseThrow();
        if (batch.getStatus() == BatchStatus.PARSING) {
            // 本线程就是异步 worker，可以继续；其他并发点击会走到这里。
        }
        batch.setStatus(BatchStatus.PARSING);
        batches.save(batch);

        List<UploadBatch> oldApproved = batches.findByStore_IdAndMonthAndStatusOrderByCreatedAtDesc(
                batch.getStore().getId(), batch.getMonth(), BatchStatus.APPROVED);

        Set<String> errors = new LinkedHashSet<>();
        List<UploadFile> batchFiles = files.findByBatch_Id(batch.getId());
        String sourceDefault = batchFiles.isEmpty() ? "" : batchFiles.get(0).getFilename();

        // Pass 1: stream files and validate months without keeping all rows in memory.
        long[] totalRows = {0};
        Map<String, Long> monthRows = new LinkedHashMap<>();
        for (UploadFile f : batchFiles) {
            try {
                parser.stream(Path.of(f.getStoredPath()), row -> {
                    totalRows[0]++;
                    if (!batch.getMonth().equals(row.month())) {
                        monthRows.merge(row.month(), 1L, Long::sum);
                    }
                }, e -> errors.add(f.getFilename() + "：" + e));
            } catch (Exception e) {
                errors.add(f.getFilename() + "：解析失败 " + e.getMessage());
            }
        }

        if (totalRows[0] == 0) {
            batch.setStatus(BatchStatus.REJECTED);
            batch.setRows(0);
            batch.setInsertedRows(0);
            batch.setDuplicateRows(0);
            batch.setErrors(errors.size());
            batch.setErrorDetails(details(new ArrayList<>(errors)));
            batch.setRejectReason("解析 0 行" + (errors.isEmpty() ? "" : "；" + errors.iterator().next()));
            batch.setReviewedBy(reviewer);
            batch.setReviewedAt(Instant.now());
            batches.save(batch);
            return new ApproveResult(false, "解析 0 行，已驳回", 0, errors.size());
        }

        // 文件内容里的月份必须与员工选择/批次月份一致，避免入错月份。
        if (!monthRows.isEmpty()) {
            monthRows.forEach((m, n) -> errors.add(
                    "文件日期月份 " + m + " 与所选月份 " + batch.getMonth() + " 不一致（" + n + " 行）"));
            batch.setStatus(BatchStatus.REJECTED);
            batch.setRows(totalRows[0]);
            batch.setInsertedRows(0);
            batch.setDuplicateRows(0);
            batch.setErrors(errors.size());
            batch.setErrorDetails(details(new ArrayList<>(errors)));
            batch.setRejectReason("文件月份与所选月份不一致，已阻止入库");
            batch.setReviewedBy(reviewer);
            batch.setReviewedAt(Instant.now());
            batches.save(batch);
            return new ApproveResult(false, "文件月份与所选月份不一致，已阻止入库", totalRows[0], errors.size());
        }

        // 默认追加；只有明确选择“覆盖整月”才删除旧批次。
        //
        // 覆盖是破坏性操作，因此只允许覆盖“同一上传人”的旧批次。
        // 原因：overwrite 是请求参数，员工只要能构造 overwriteConfirmed=true，
        // 过去就能删掉别人已入库的整月流水（越权写 + 数据丢失）。
        // 他人批次不删除、不标记，退回追加语义；重复行由 (store_id, flow_hash) 兜住。
        if (overwrite && !oldApproved.isEmpty()) {
            for (UploadBatch old : oldApproved) {
                boolean sameUploader = old.getUploader() != null
                        && batch.getUploader() != null
                        && old.getUploader().getId().equals(batch.getUploader().getId());
                if (!sameUploader) {
                    errors.add("批次 #" + old.getId() + " 由他人上传，未覆盖（只能覆盖本人批次）");
                    continue;
                }
                jdbc.update("DELETE FROM flows WHERE batch_id = ?", old.getId());
                old.setStatus(BatchStatus.REPLACED);
                batches.save(old);
            }
        }

        String sql = """
                INSERT INTO flows                (store_id, store_name, biz_month, biz_date, biz_ts, biz_period, order_no, biz_type, biz_desc,
                 income, expense, net, is_transfer, flow_hash, uploaded_by, batch_id, source_file)
                SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?
                WHERE NOT EXISTS (SELECT 1 FROM flows WHERE store_id=? AND flow_hash=?)
                """;
        // Pass 2: stream again and insert in chunks; the transaction keeps it atomic.
        List<Object[]> args = new ArrayList<>(1000);
        for (UploadFile f : batchFiles) {
            try {
                parser.stream(Path.of(f.getStoredPath()), row -> {
                    args.add(new Object[]{
                            batch.getStore().getId(), batch.getStore().getName(), row.month(), row.date(), row.timestamp(),
                            row.period(), row.orderNo(), row.type(), row.desc(), row.income(), row.expense(), row.net(),
                            row.transfer(), row.hash(), reviewer, batch.getId(), sourceDefault,
                            batch.getStore().getId(), row.hash()
                    });
                    if (args.size() >= 1000) {
                        jdbc.batchUpdate(sql, args);
                        args.clear();
                    }
                }, e -> errors.add(f.getFilename() + "：" + e));
            } catch (Exception e) {
                errors.add(f.getFilename() + "：解析失败 " + e.getMessage());
            }
        }
        if (!args.isEmpty()) {
            jdbc.batchUpdate(sql, args);
            args.clear();
        }

        Long insertedCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flows WHERE batch_id=?", Long.class, batch.getId());
        long inserted = insertedCount == null ? 0 : insertedCount;
        refreshSummary(batch.getMonth(), batch.getStore().getId());

        batch.setStatus(BatchStatus.APPROVED);
        batch.setRows(totalRows[0]);
        batch.setInsertedRows(inserted);
        batch.setDuplicateRows(Math.max(0, totalRows[0] - inserted));
        batch.setErrors(errors.size());
        batch.setErrorDetails(details(new ArrayList<>(errors)));
        batch.setReviewedBy(reviewer);
        batch.setReviewedAt(Instant.now());
        batches.save(batch);
        flowQuery.clearCache();
        bossService.clearCache();
        summaryService.clearCache();
        audits.save(new AuditLog(reviewer, "APPROVE", "batch:" + batch.getId(),
                "store=" + batch.getStore().getName() + " month=" + batch.getMonth()
                        + " rows=" + totalRows[0] + " errors=" + errors.size(), ""));
        return new ApproveResult(true, "已通过并入库", totalRows[0], errors.size());
    }

    private static String details(List<String> errors) {
        String s = String.join("\n", errors);
        return s.length() > 7800 ? s.substring(0, 7800) + "\n…" : s;
    }

    private void refreshSummary(String month, Long storeId) {
        jdbc.update("DELETE FROM month_store_summary WHERE biz_month=? AND store_id=?", month, storeId);
        jdbc.update("""
                INSERT INTO month_store_summary
                  (biz_month,store_id,gmv,orders,refund,net,days,income,expense,service_fee,other_expense,transfer_net)
                SELECT biz_month,store_id,
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN income ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN 1 ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='退款' THEN ABS(expense) ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN net ELSE 0 END),0),
                  COUNT(DISTINCT CASE WHEN is_transfer=FALSE THEN biz_date END),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN income ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN ABS(expense) ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='技术服务费' THEN ABS(expense) ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type NOT IN ('退款','技术服务费') THEN ABS(expense) ELSE 0 END),0),
                  COALESCE(SUM(CASE WHEN is_transfer=TRUE THEN net ELSE 0 END),0)
                FROM flows WHERE biz_month=? AND store_id=? GROUP BY biz_month,store_id
                """, month, storeId);
    }

    @Transactional
    public long revoke(Long batchId, String reviewer) {
        UploadBatch batch = batches.findById(batchId).orElseThrow();
        return doRevoke(batch, reviewer, "管理员撤销入库");
    }

    @Transactional
    public long revokeOwn(Long batchId, Long employeeId, String reviewer) {
        UploadBatch batch = batches.findById(batchId).orElseThrow();
        if (batch.getUploader() == null || !batch.getUploader().getId().equals(employeeId)) {
            throw new IllegalStateException("只能撤回自己上传的批次");
        }
        java.time.LocalDate created = batch.getCreatedAt()
                .atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate();
        if (!created.equals(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
            throw new IllegalStateException("只能撤回当天上传的批次，超过当天请联系管理员");
        }
        return doRevoke(batch, reviewer, "员工当天自助撤回");
    }

    private long doRevoke(UploadBatch batch, String reviewer, String reason) {
        if (batch.getStatus() != BatchStatus.APPROVED) {
            throw new IllegalStateException("只有已入库批次才能撤销，当前状态：" + batch.getStatus());
        }
        // 与 approve 使用同一把店铺行锁：撤销和导入同店同月必须串行。
        stores.lockById(batch.getStore().getId()).orElseThrow();
        long batchId = batch.getId();
        long deleted = jdbc.update("DELETE FROM flows WHERE batch_id=?", batchId);

        // 源文件不要在事务内删除：事务回滚后文件还在，DB 与文件系统才一致。
        var batchFiles = files.findByBatch_Id(batchId);
        List<Path> filePaths = new ArrayList<>();
        for (UploadFile f : batchFiles) {
            if (f.getStoredPath() != null) filePaths.add(Path.of(f.getStoredPath()));
        }
        String storedDir = batch.getStoredDir();
        if (!batchFiles.isEmpty()) files.deleteAll(batchFiles);

        refreshSummary(batch.getMonth(), batch.getStore().getId());
        batch.setStatus(BatchStatus.REVOKED);
        batch.setReviewedBy(reviewer);
        batch.setReviewedAt(Instant.now());
        batch.setRejectReason(reason + "，删除流水 " + deleted + " 条，清理源文件 " + filePaths.size() + " 个");
        batches.save(batch);
        flowQuery.clearCache();
        bossService.clearCache();
        summaryService.clearCache();
        audits.save(new AuditLog(reviewer, "REVOKE", "batch:" + batchId,
                "store=" + batch.getStore().getName() + " month=" + batch.getMonth()
                        + " deleted=" + deleted + " files=" + filePaths.size() + " reason=" + reason, ""));

        Runnable cleanup = () -> deleteSourceFiles(filePaths, storedDir);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanup.run();
                }
            });
        } else {
            cleanup.run();
        }
        return deleted;
    }

    private static void deleteSourceFiles(List<Path> filePaths, String storedDir) {
        for (Path p : filePaths) {
            try {
                java.nio.file.Files.deleteIfExists(p);
            } catch (Exception ignored) {
            }
        }
        if (storedDir != null && !storedDir.isBlank()) {
            try (var walk = java.nio.file.Files.walk(Path.of(storedDir))) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        java.nio.file.Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            } catch (Exception ignored) {
            }
        }
    }

    public void reject(Long batchId, String reason, String reviewer) {
        UploadBatch batch = batches.findById(batchId).orElseThrow();
        batch.setStatus(BatchStatus.REJECTED);
        batch.setRejectReason(reason);
        batch.setReviewedBy(reviewer);
        batch.setReviewedAt(Instant.now());
        batches.save(batch);
        audits.save(new AuditLog(reviewer, "REJECT", "batch:" + batch.getId(), reason, ""));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(Long batchId, String reason, String reviewer) {
        UploadBatch batch = batches.findById(batchId).orElse(null);
        if (batch == null) return;
        batch.setStatus(BatchStatus.CONFLICT);
        batch.setRejectReason(clip(reason, 500));
        batch.setErrorDetails(clip(reason, 7800));
        batch.setReviewedBy(reviewer);
        batch.setReviewedAt(Instant.now());
        batches.save(batch);
        audits.save(new AuditLog(reviewer, "IMPORT_FAILED", "batch:" + batch.getId(),
                clip(reason, 1000), ""));
    }

    private static String clip(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }
}
