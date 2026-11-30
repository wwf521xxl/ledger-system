package com.ledger.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class BossService {
    private final JdbcTemplate jdbc;
    private final Map<String, CachedBoss> cache = new ConcurrentHashMap<>();

    private record CachedBoss(long at, Map<String, Object> data) {
    }

    public BossService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void clearCache() {
        cache.clear();
    }

    public Map<String, Object> dashboard(String month) {
        List<String> months = jdbc.queryForList(
                "SELECT DISTINCT biz_month FROM month_store_summary ORDER BY biz_month DESC", String.class);
        if (months.isEmpty()) {
            return Map.of("ok", true, "months", List.of(), "empty", true);
        }
        if (month == null || !month.matches("\\d{4}-\\d{2}") || !months.contains(month)) {
            month = months.get(0);
        }
        CachedBoss hit = cache.get(month);
        if (hit != null && System.currentTimeMillis() - hit.at < 30_000) {
            return hit.data;
        }
        int dim = YearMonth.parse(month).lengthOfMonth();
        List<Map<String, Object>> allStores = jdbc.queryForList(
                "SELECT id, name FROM stores ORDER BY name");
        long totalStores = allStores.size();

        // 先按 store_id 聚合，再在 Java 里补店铺名，避免 131 个店铺 LEFT JOIN 整月流水。
        List<Map<String, Object>> agg = jdbc.queryForList("""
                SELECT store_id, gmv, orders, refund, net, days,
                       income, expense, service_fee, other_expense, transfer_net
                FROM month_store_summary WHERE biz_month=?
                """, month);
        Map<Long, Map<String, Object>> byStore = new HashMap<>();
        for (Map<String, Object> a : agg) {
            byStore.put(((Number) a.get("store_id")).longValue(), a);
        }
        List<Map<String, Object>> stores = new ArrayList<>();
        for (Map<String, Object> s : allStores) {
            long id = ((Number) s.get("id")).longValue();
            Map<String, Object> a = byStore.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("name", s.get("name"));
            row.put("gmv", a == null ? 0 : a.get("gmv"));
            row.put("orders", a == null ? 0 : a.get("orders"));
            row.put("refund", a == null ? 0 : a.get("refund"));
            row.put("net", a == null ? 0 : a.get("net"));
            row.put("days", a == null ? 0 : a.get("days"));
            row.put("income", a == null ? 0 : a.get("income"));
            row.put("expense", a == null ? 0 : a.get("expense"));
            row.put("serviceFee", a == null ? 0 : a.get("service_fee"));
            row.put("otherExpense", a == null ? 0 : a.get("other_expense"));
            row.put("transferNet", a == null ? 0 : a.get("transfer_net"));
            stores.add(row);
        }
        stores.sort((a, b) -> Double.compare(num(b.get("gmv")), num(a.get("gmv"))));

        long uploaded = 0;
        List<String> missing = new ArrayList<>();
        List<Map<String, Object>> anomalies = new ArrayList<>();
        double totalGmv = 0, totalRefund = 0, totalNet = 0;
        double totalIncome = 0, totalExpense = 0, totalServiceFee = 0, totalOtherExpense = 0, totalTransferNet = 0;
        long totalOrders = 0;
        for (Map<String, Object> s : stores) {
            double gmv = num(s.get("gmv"));
            double refund = num(s.get("refund"));
            double net = num(s.get("net"));
            int days = (int) num(s.get("days"));
            int orders = (int) num(s.get("orders"));
            totalGmv += gmv; totalRefund += refund; totalNet += net; totalOrders += orders;
            totalIncome += num(s.get("income")); totalExpense += num(s.get("expense"));
            totalServiceFee += num(s.get("serviceFee")); totalOtherExpense += num(s.get("otherExpense"));
            totalTransferNet += num(s.get("transferNet"));
            s.put("gmv", round(gmv)); s.put("refund", round(refund)); s.put("net", round(net));
            s.put("days", days); s.put("dim", dim);
            s.put("refundRate", gmv == 0 ? 0 : refund / gmv);
            s.put("netRate", gmv == 0 ? 0 : net / gmv);
            s.put("serviceFeeRate", gmv == 0 ? 0 : num(s.get("serviceFee")) / gmv);
            s.put("status", days == 0 ? "无数据" : (days < dim ? "缺 " + (dim - days) + " 天" : "完整"));
            if (days > 0) uploaded++; else missing.add(String.valueOf(s.get("name")));
            List<String> tags = new ArrayList<>();
            if (days == 0 || orders == 0) tags.add("断流无单");
            if (gmv > 0 && refund / gmv > 0.30) tags.add("高退款");
            if (net < 0) tags.add("净额为负");
            if (days > 0 && days < dim) tags.add("缺数 " + (dim - days) + " 天");
            if (!tags.isEmpty()) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("storeId", s.get("id")); a.put("storeName", s.get("name"));
                a.put("tags", tags); a.put("gmv", round(gmv)); a.put("refundRate", gmv == 0 ? 0 : refund / gmv);
                a.put("net", round(net));
                anomalies.add(a);
            }
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("gmv", round(totalGmv));
        totals.put("orders", totalOrders);
        totals.put("refund", round(totalRefund));
        totals.put("net", round(totalNet));
        totals.put("income", round(totalIncome));
        totals.put("expense", round(totalExpense));
        totals.put("serviceFee", round(totalServiceFee));
        totals.put("otherExpense", round(totalOtherExpense));
        totals.put("transferNet", round(totalTransferNet));
        totals.put("refundRate", totalGmv == 0 ? 0 : totalRefund / totalGmv);
        totals.put("serviceFeeRate", totalGmv == 0 ? 0 : totalServiceFee / totalGmv);
        totals.put("otherExpenseRate", totalGmv == 0 ? 0 : totalOtherExpense / totalGmv);
        totals.put("netRate", totalGmv == 0 ? 0 : totalNet / totalGmv);
        totals.put("aov", totalOrders == 0 ? 0 : totalGmv / totalOrders);

        List<Map<String, Object>> trend = jdbc.queryForList("""
                SELECT biz_month AS month,
                  COALESCE(SUM(gmv),0) AS gmv,
                  COALESCE(SUM(orders),0) AS orders,
                  COALESCE(SUM(refund),0) AS refund,
                  COALESCE(SUM(net),0) AS net
                FROM month_store_summary GROUP BY biz_month ORDER BY biz_month
                """);
        for (Map<String, Object> t : trend) {
            double g = num(t.get("gmv"));
            double r = num(t.get("refund"));
            t.put("gmv", round(g)); t.put("net", round(num(t.get("net"))));
            t.put("orders", (long) num(t.get("orders"))); t.put("refund", round(r));
            t.put("refundRate", g == 0 ? 0 : r / g);
        }

        Map<String, Object> rankings = new LinkedHashMap<>();
        rankings.put("topGmv", rank(stores, "gmv", false, false, 5));
        rankings.put("topNet", rank(stores, "net", false, false, 5));
        rankings.put("bottomNet", rank(stores, "net", true, false, 5));
        rankings.put("topRefund", rank(stores, "refundRate", false, true, 5));

        Map<String, Object> compare = new LinkedHashMap<>();
        Map<String, Map<String, Object>> byMonth = new HashMap<>();
        for (Map<String, Object> t : trend) byMonth.put(String.valueOf(t.get("month")), t);
        Map<String, Object> current = byMonth.get(month);
        compare.put("prevMonth", YearMonth.parse(month).minusMonths(1).toString());
        compare.put("prevYear", YearMonth.parse(month).minusYears(1).toString());
        compare.put("mom", change(current, byMonth.get(YearMonth.parse(month).minusMonths(1).toString())));
        compare.put("yoy", change(current, byMonth.get(YearMonth.parse(month).minusYears(1).toString())));

        Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("total", totalStores);
        coverage.put("uploaded", uploaded);
        coverage.put("missing", missing.size());
        coverage.put("missingStores", missing);
        coverage.put("incomplete", stores.stream().filter(s -> ((int) num(s.get("days"))) > 0 && ((int) num(s.get("days"))) < dim).count());
        coverage.put("partial", uploaded < totalStores);
        coverage.put("dim", dim);

        Map<String, Object> dataQuality = new LinkedHashMap<>();
        dataQuality.put("pending", jdbc.queryForObject(
                "SELECT COUNT(*) FROM upload_batches WHERE status IN ('PENDING','PARSING')", Long.class));
        dataQuality.put("failed", jdbc.queryForObject(
                "SELECT COUNT(*) FROM upload_batches WHERE status IN ('REJECTED','CONFLICT')", Long.class));
        dataQuality.put("batches", jdbc.queryForObject("SELECT COUNT(*) FROM upload_batches", Long.class));
        Object lastUpload = jdbc.queryForObject("SELECT MAX(created_at) FROM upload_batches", Object.class);
        Object lastReview = jdbc.queryForObject("SELECT MAX(reviewed_at) FROM upload_batches", Object.class);
        dataQuality.put("lastUpload", lastUpload == null ? null : lastUpload.toString());
        dataQuality.put("lastReview", lastReview == null ? null : lastReview.toString());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("month", month);
        out.put("months", months);
        out.put("latest", months.get(0));
        out.put("stale", month.equals(months.get(0)) && !month.equals(YearMonth.now().toString()));
        out.put("covered", uploaded == totalStores);
        out.put("coverage", coverage);
        out.put("dataQuality", dataQuality);
        out.put("totals", totals);
        out.put("stores", stores);
        out.put("anomalies", anomalies);
        out.put("trend", trend);
        out.put("rankings", rankings);
        out.put("compare", compare);
        cache.put(month, new CachedBoss(System.currentTimeMillis(), out));
        return out;
    }

    public Map<String, Object> store(Long id, String month) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT s.id AS id, s.name AS name,
                  COALESCE(SUM(CASE WHEN f.is_transfer=FALSE AND f.biz_type='交易收入' THEN f.income ELSE 0 END),0) AS gmv,
                  COALESCE(SUM(CASE WHEN f.is_transfer=FALSE AND f.biz_type='交易收入' THEN 1 ELSE 0 END),0) AS orders,
                  COALESCE(SUM(CASE WHEN f.is_transfer=FALSE AND f.biz_type='退款' THEN ABS(f.expense) ELSE 0 END),0) AS refund,
                  COALESCE(SUM(CASE WHEN f.is_transfer=FALSE THEN f.net ELSE 0 END),0) AS net
                FROM stores s LEFT JOIN flows f ON f.store_id=s.id AND f.biz_month=?
                WHERE s.id=? GROUP BY s.id,s.name
                """, month, id);
        List<Map<String, Object>> trend = jdbc.queryForList("""
                SELECT biz_month AS month,
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN income ELSE 0 END),0) AS gmv,
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN 1 ELSE 0 END),0) AS orders,
                  COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN net ELSE 0 END),0) AS net
                FROM flows WHERE store_id=? GROUP BY biz_month ORDER BY biz_month
                """, id);
        double gmv = num(row.get("gmv"));
        double refund = num(row.get("refund"));
        row.put("gmv", round(gmv)); row.put("refund", round(refund)); row.put("net", round(num(row.get("net"))));
        row.put("orders", (long) num(row.get("orders")));
        row.put("refundRate", gmv == 0 ? 0 : refund / gmv);
        for (Map<String, Object> t : trend) {
            t.put("gmv", round(num(t.get("gmv")))); t.put("net", round(num(t.get("net"))));
            t.put("orders", (long) num(t.get("orders")));
        }
        return Map.of("ok", true, "month", month, "store", row, "trend", trend);
    }

    private static double num(Object v) {
        return v == null ? 0 : ((Number) v).doubleValue();
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static List<Map<String, Object>> rank(List<Map<String, Object>> stores, String field,
                                                  boolean asc, boolean positiveOnly, int limit) {
        return stores.stream()
                .filter(s -> !positiveOnly || num(s.get("gmv")) > 0)
                .sorted((a, b) -> asc
                        ? Double.compare(num(a.get(field)), num(b.get(field)))
                        : Double.compare(num(b.get(field)), num(a.get(field))))
                .limit(limit)
                .map(s -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("id", s.get("id"));
                    r.put("name", s.get("name"));
                    r.put("value", round(num(s.get(field))));
                    r.put("gmv", s.get("gmv"));
                    r.put("net", s.get("net"));
                    r.put("refundRate", s.get("refundRate"));
                    return r;
                }).toList();
    }

    private static Map<String, Object> change(Map<String, Object> cur, Map<String, Object> prev) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (cur == null || prev == null) {
            out.put("available", false);
            return out;
        }
        out.put("available", true);
        out.put("gmvChange", pctChange(num(cur.get("gmv")), num(prev.get("gmv"))));
        out.put("netChange", pctChange(num(cur.get("net")), num(prev.get("net"))));
        out.put("ordersChange", pctChange(num(cur.get("orders")), num(prev.get("orders"))));
        out.put("refundRateChange", num(cur.get("refundRate")) - num(prev.get("refundRate")));
        return out;
    }

    private static Double pctChange(double cur, double prev) {
        if (prev == 0) return null;
        return (cur - prev) / Math.abs(prev);
    }
}
