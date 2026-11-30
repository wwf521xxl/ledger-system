package com.ledger.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@Service
public class AsyncImportService {
    private final ImportService importer;
    private final JdbcTemplate jdbc;
    private final WeComNotifier notifier;

    public AsyncImportService(ImportService importer, JdbcTemplate jdbc, WeComNotifier notifier) {
        this.importer = importer;
        this.jdbc = jdbc;
        this.notifier = notifier;
    }

    @Async("importExecutor")
    public void start(Long batchId, boolean overwrite, String reviewer) {
        int claimed = jdbc.update(
                "UPDATE upload_batches SET status='PARSING' WHERE id=? AND status='PENDING'",
                batchId);
        if (claimed == 0) return;
        try {
            ImportService.ApproveResult r = importer.approve(batchId, overwrite, reviewer);
            notifyResult(batchId, r.ok(), r.message(), r.rows());
        } catch (Exception e) {
            importer.fail(batchId, "解析/入库失败：" + e.getMessage(), reviewer);
            notifyResult(batchId, false, e.getMessage(), 0);
        }
    }

    private void notifyResult(Long batchId, boolean ok, String message, long rows) {
        try {
            Map<String, Object> b = jdbc.queryForMap("""
                    SELECT s.name AS store_name, b.biz_month,
                           COALESCE(u.display_name, u.username, '') AS uploader
                    FROM upload_batches b
                    JOIN stores s ON s.id=b.store_id
                    JOIN app_users u ON u.id=b.user_id
                    WHERE b.id=?
                    """, batchId);
            String text = "统计店铺账务助手\n"
                    + "批次：#" + batchId + "\n"
                    + "店铺：" + b.get("store_name") + "\n"
                    + "月份：" + b.get("biz_month") + "\n"
                    + "上传人：" + b.get("uploader") + "\n"
                    + "结果：" + (ok ? "已入库" : "失败") + "\n"
                    + (ok ? "解析行数：" + rows + "\n" : "原因：" + message + "\n")
                    + "时间：" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            notifier.send(text);
        } catch (Exception e) {
            notifier.send("统计店铺账务助手\n批次 #" + batchId + " " + (ok ? "已处理" : "处理失败")
                    + "\n" + message);
        }
    }
}
