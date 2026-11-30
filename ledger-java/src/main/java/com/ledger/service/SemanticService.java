package com.ledger.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.YearMonth;
import java.util.*;

/**
 * Read-only semantic-layer API: metric catalog, data-quality summary, lineage.
 * The SQL views themselves are defined in db/semantic_layer.sql; this service
 * only reads them, so there is one definition of each metric.
 */
@Service
public class SemanticService {
    private final JdbcTemplate jdbc;

    public SemanticService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> metrics() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT metric_key, display_name, formula, dimensions, unit, owner, version, description "
                            + "FROM metric_defs ORDER BY metric_key");
            return Map.of("ok", true, "ready", true, "metrics", rows);
        } catch (Exception e) {
            return Map.of("ok", true, "ready", false, "metrics", List.of(),
                    "hint", "执行 db/semantic_layer.sql 后可用：" + e.getMessage());
        }
    }

    public Map<String, Object> dq(String month) {
        String m = normalizeMonth(month);
        long totalStores = count("SELECT COUNT(*) FROM stores");
        long uploaded = count("SELECT COUNT(*) FROM month_store_summary WHERE biz_month=? AND days>0", m);
        long rows = count("SELECT COUNT(*) FROM flows WHERE biz_month=?", m);
        long monthMismatch = count(
                "SELECT COUNT(*) FROM flows WHERE biz_month=? AND LEFT(biz_date,7)<>?", m, m);
        long negative = count(
                "SELECT COUNT(*) FROM month_store_summary WHERE biz_month=? AND net<0", m);
        long zeroOrders = count(
                "SELECT COUNT(*) FROM month_store_summary WHERE biz_month=? AND days>0 AND orders=0", m);
        List<String> missing = jdbc.queryForList(
                "SELECT s.name FROM stores s LEFT JOIN month_store_summary m "
                        + "ON m.store_id=s.id AND m.biz_month=? AND m.days>0 "
                        + "WHERE m.store_id IS NULL ORDER BY s.name", String.class, m);

        double coverage = totalStores == 0 ? 0 : (double) uploaded / totalStores;
        int score = 100;
        List<Map<String, Object>> findings = new ArrayList<>();
        findings.add(finding("coverage", "店铺覆盖率", "high", uploaded >= totalStores,
                coverage, 1.0, uploaded + "/" + totalStores + " 家店有数据"));
        findings.add(finding("month_mismatch", "月份一致性", "high", monthMismatch == 0,
                monthMismatch, 0, monthMismatch + " 行日期月份与所选月份不一致"));
        findings.add(finding("negative_net", "净额为负", "medium", negative == 0,
                negative, 0, negative + " 家店经营净额为负"));
        findings.add(finding("zero_orders", "断流无单", "medium", zeroOrders == 0,
                zeroOrders, 0, zeroOrders + " 家店有数据但无订单"));
        for (Map<String, Object> f : findings) {
            if (!Boolean.TRUE.equals(f.get("passed"))) {
                score -= "high".equals(f.get("severity")) ? 20 : 10;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("month", m);
        out.put("score", Math.max(0, score));
        out.put("rows", rows);
        out.put("stores", totalStores);
        out.put("uploaded", uploaded);
        out.put("missing", missing);
        out.put("findings", findings);
        return out;
    }

    public Map<String, Object> lineage(Long storeId, String month) {
        String m = normalizeMonth(month);
        Map<String, Object> store = jdbc.queryForMap(
                "SELECT id, name FROM stores WHERE id=?", storeId);
        List<Map<String, Object>> batches = jdbc.queryForList(
                "SELECT b.id, b.status, b.rows, b.created_at, b.reviewed_at, b.reviewed_by, "
                        + "COALESCE(u.display_name,u.username,'') AS uploader "
                        + "FROM upload_batches b LEFT JOIN app_users u ON u.id=b.user_id "
                        + "WHERE b.store_id=? AND b.biz_month=? ORDER BY b.created_at", storeId, m);
        List<Map<String, Object>> files = jdbc.queryForList(
                "SELECT f.id, f.batch_id, f.filename, f.size, f.sha256 "
                        + "FROM upload_files f JOIN upload_batches b ON b.id=f.batch_id "
                        + "WHERE b.store_id=? AND b.biz_month=? ORDER BY f.id", storeId, m);
        Long flowRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flows WHERE store_id=? AND biz_month=?", Long.class, storeId, m);
        Map<String, Object> metric = null;
        try {
            metric = jdbc.queryForMap(
                    "SELECT gmv, orders, refund, net, days, refund_rate FROM v_store_month_metric "
                            + "WHERE store_id=? AND month=?", storeId, m);
        } catch (Exception ignored) {
            // view not installed yet: still return batch/file lineage
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        String storeNode = "store:" + storeId;
        nodes.add(Map.of("id", storeNode, "type", "store", "label", store.get("name")));
        for (Map<String, Object> b : batches) {
            String batchNode = "batch:" + b.get("id");
            nodes.add(Map.of("id", batchNode, "type", "batch",
                    "label", "批次 #" + b.get("id"), "status", b.get("status")));
            edges.add(Map.of("from", storeNode, "to", batchNode, "type", "uploaded"));
            for (Map<String, Object> f : files) {
                if (!Objects.equals(((Number) f.get("batch_id")).longValue(),
                        ((Number) b.get("id")).longValue())) continue;
                String fileNode = "file:" + f.get("id");
                nodes.add(Map.of("id", fileNode, "type", "file",
                        "label", String.valueOf(f.get("filename")), "size", f.get("size")));
                edges.add(Map.of("from", batchNode, "to", fileNode, "type", "contains"));
            }
        }
        String metricNode = "metric:" + m;
        Map<String, Object> metricNodeMap = new LinkedHashMap<>();
        metricNodeMap.put("id", metricNode);
        metricNodeMap.put("type", "metric");
        metricNodeMap.put("label", m + " 月汇总");
        if (metric != null) metricNodeMap.putAll(metric);
        nodes.add(metricNodeMap);
        edges.add(Map.of("from", storeNode, "to", metricNode, "type", "aggregates"));
        nodes.add(Map.of("id", "dashboard:boss", "type", "dashboard", "label", "老板看板"));
        edges.add(Map.of("from", metricNode, "to", "dashboard:boss", "type", "renders"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("store", store);
        out.put("month", m);
        out.put("flowRows", flowRows == null ? 0 : flowRows);
        out.put("batches", batches);
        out.put("files", files);
        out.put("metric", metric);
        out.put("nodes", nodes);
        out.put("edges", edges);
        return out;
    }

    private static String normalizeMonth(String month) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            return YearMonth.now().toString();
        }
        return month;
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private static Map<String, Object> finding(String key, String name, String severity,
                                               boolean passed, double value, double threshold,
                                               String detail) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("rule_key", key);
        f.put("name", name);
        f.put("severity", severity);
        f.put("passed", passed);
        f.put("value", value);
        f.put("threshold", threshold);
        f.put("detail", detail);
        return f;
    }
}
