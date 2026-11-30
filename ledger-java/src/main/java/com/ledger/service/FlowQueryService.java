package com.ledger.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class FlowQueryService {
    private final JdbcTemplate jdbc;
    private final Map<String, CachedFlow> cache = new ConcurrentHashMap<>();
    private final Map<String, List<String>> typeCache = new ConcurrentHashMap<>();

    private record CachedFlow(long at, Map<String, Object> data) {
    }

    public FlowQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void clearCache() {
        cache.clear();
        typeCache.clear();
    }

    public List<String> months() {
        return jdbc.queryForList("SELECT DISTINCT biz_month FROM flows ORDER BY biz_month DESC", String.class);
    }

    public Map<String, Object> query(String month, Long storeId, String dateFrom, String dateTo,
                                     String type, String sort, int page, int size) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month 必须是 YYYY-MM");
        }
        if (dateFrom != null && !dateFrom.isBlank() && !dateFrom.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date_from 格式不对");
        }
        if (dateTo != null && !dateTo.isBlank() && !dateTo.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date_to 格式不对");
        }
        size = Math.max(20, Math.min(200, size));
        page = Math.max(1, page);

        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        where.add("biz_month = ?");
        args.add(month);
        if (storeId != null && storeId > 0) {
            where.add("store_id = ?");
            args.add(storeId);
        }
        if (dateFrom != null && !dateFrom.isBlank()) {
            where.add("biz_date >= ?");
            args.add(dateFrom);
        }
        if (dateTo != null && !dateTo.isBlank()) {
            where.add("biz_date <= ?");
            args.add(dateTo);
        }
        if (type != null && !type.isBlank()) {
            where.add("biz_type = ?");
            args.add(type);
        }
        String clause = String.join(" AND ", where);
        String order = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "biz_date ASC, id ASC";
            case "amount_desc" -> "ABS(net) DESC, biz_date DESC";
            case "amount_asc" -> "ABS(net) ASC, biz_date DESC";
            default -> "biz_date DESC, id DESC";
        };

        String cacheKey = null;
        if (page == 1 && size <= 100 && (storeId == null || storeId <= 0)
                && (dateFrom == null || dateFrom.isBlank()) && (dateTo == null || dateTo.isBlank())
                && (type == null || type.isBlank()) && (sort == null || sort.equals("date_desc"))) {
            cacheKey = "month:" + month + ":size:" + size;
            CachedFlow hit = cache.get(cacheKey);
            if (hit != null && System.currentTimeMillis() - hit.at < 30_000) {
                return hit.data;
            }
        }

        Map<String, Object> agg = jdbc.queryForMap("""
                SELECT COUNT(*) total, COALESCE(SUM(income),0) income, COALESCE(SUM(expense),0) expense,
                       COALESCE(SUM(net),0) net, MIN(biz_date) date_from, MAX(biz_date) date_to
                FROM flows WHERE %s
                """.formatted(clause), args.toArray());
        long totalRows = ((Number) agg.get("total")).longValue();
        int pages = Math.max(1, (int) Math.ceil(totalRows / (double) size));
        page = Math.min(page, pages);
        int offset = (page - 1) * size;

        List<Map<String, Object>> dates = jdbc.queryForList("""
                SELECT biz_date date, COUNT(*) rows, COALESCE(SUM(income),0) income,
                       COALESCE(SUM(expense),0) expense, COALESCE(SUM(net),0) net
                FROM flows WHERE %s GROUP BY biz_date ORDER BY biz_date
                """.formatted(clause), args.toArray());
        List<String> types = typeCache.computeIfAbsent(month, m -> jdbc.queryForList(
                "SELECT DISTINCT biz_type FROM flows WHERE biz_month=? ORDER BY biz_type", String.class, m));

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add(offset);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT biz_date AS date, store_name AS "storeName", order_no AS "orderNo",
                       biz_type AS type, biz_desc AS desc, income, expense, net,
                       is_transfer AS "isTransfer"
                FROM flows WHERE %s ORDER BY %s LIMIT ? OFFSET ?
                """.formatted(clause, order), pageArgs.toArray());
        for (Map<String, Object> row : rows) {
            String rowType = row.get("type") == null ? "" : String.valueOf(row.get("type"));
            String rowDesc = row.get("desc") == null ? "" : String.valueOf(row.get("desc"));
            row.put("detailType", FlowTypeCatalog.detailType(rowType, rowDesc));
            row.put("classified", FlowTypeCatalog.classified(rowType, rowDesc));
        }
        List<Map<String, Object>> typeRows = jdbc.queryForList("""
                SELECT biz_type AS "bizType", biz_desc AS "bizDesc", COUNT(*) AS cnt
                FROM flows WHERE biz_month=?
                GROUP BY biz_type, biz_desc
                """, month);
        Map<String, Object> typeAudit = FlowTypeCatalog.audit(typeRows);
        List<Map<String, Object>> distribution = jdbc.queryForList("""
                SELECT biz_type AS "bizType", biz_desc AS "bizDesc", COUNT(*) AS cnt,
                       COALESCE(SUM(income),0) AS income,
                       COALESCE(SUM(expense),0) AS expense,
                       COALESCE(SUM(net),0) AS net,
                       COUNT(DISTINCT NULLIF(order_no,'')) AS "orderCount",
                       MIN(NULLIF(order_no,'')) AS "sampleOrder",
                       COUNT(DISTINCT store_name) AS "storeCount",
                       MIN(store_name) AS "sampleStore",
                       MIN(biz_date) AS "minDate",
                       MAX(biz_date) AS "maxDate"
                FROM flows WHERE %s
                GROUP BY biz_type, biz_desc
                ORDER BY biz_type, ABS(COALESCE(SUM(net),0)) DESC
                """.formatted(clause), args.toArray());
        for (Map<String, Object> d : distribution) {
            String dType = d.get("bizType") == null ? "" : String.valueOf(d.get("bizType"));
            String dDesc = d.get("bizDesc") == null ? "" : String.valueOf(d.get("bizDesc"));
            d.put("detailType", FlowTypeCatalog.detailType(dType, dDesc));
            d.put("classified", FlowTypeCatalog.classified(dType, dDesc));
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("rows", totalRows);
        summary.put("income", agg.get("income"));
        summary.put("expense", agg.get("expense"));
        summary.put("net", agg.get("net"));
        summary.put("dateFrom", agg.get("date_from"));
        summary.put("dateTo", agg.get("date_to"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("month", month);
        out.put("storeId", storeId == null ? 0 : storeId);
        out.put("page", page);
        out.put("pageSize", size);
        out.put("pages", pages);
        out.put("total", totalRows);
        out.put("summary", summary);
        out.put("dates", dates);
        out.put("types", types);
        out.put("typeAudit", typeAudit);
        out.put("distribution", distribution);
        out.put("rows", rows);
        if (cacheKey != null) cache.put(cacheKey, new CachedFlow(System.currentTimeMillis(), out));
        return out;
    }

    public Map<String, Object> detail(String month, Long storeId, String dateFrom, String dateTo,
                                      String bizType, String detailType, String sort, int page, int size) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month 必须是 YYYY-MM");
        }
        if (dateFrom != null && !dateFrom.isBlank() && !dateFrom.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date_from 格式不对");
        }
        if (dateTo != null && !dateTo.isBlank() && !dateTo.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date_to 格式不对");
        }
        size = Math.max(20, Math.min(200, size));
        page = Math.max(1, page);
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        where.add("biz_month = ?");
        args.add(month);
        if (storeId != null && storeId > 0) {
            where.add("store_id = ?");
            args.add(storeId);
        }
        if (dateFrom != null && !dateFrom.isBlank()) {
            where.add("biz_date >= ?");
            args.add(dateFrom);
        }
        if (dateTo != null && !dateTo.isBlank()) {
            where.add("biz_date <= ?");
            args.add(dateTo);
        }
        if (bizType != null && !bizType.isBlank()) {
            where.add("biz_type = ?");
            args.add(bizType);
        }
        if (detailType == null || detailType.isBlank()) {
            where.add("(biz_desc IS NULL OR biz_desc = '')");
        } else {
            where.add("biz_desc = ?");
            args.add(detailType);
        }
        String clause = String.join(" AND ", where);
        String order = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "biz_date ASC, id ASC";
            case "amount_desc" -> "ABS(net) DESC, biz_date DESC";
            case "amount_asc" -> "ABS(net) ASC, biz_date DESC";
            default -> "biz_date DESC, id DESC";
        };
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM flows WHERE " + clause, Long.class, args.toArray());
        long totalRows = total == null ? 0 : total;
        int pages = Math.max(1, (int) Math.ceil(totalRows / (double) size));
        page = Math.min(page, pages);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT biz_date AS date, order_no AS "orderNo", store_name AS "storeName",
                       income, expense, net
                FROM flows WHERE %s ORDER BY %s LIMIT ? OFFSET ?
                """.formatted(clause, order), pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("total", totalRows);
        out.put("page", page);
        out.put("pages", pages);
        out.put("pageSize", size);
        out.put("rows", rows);
        return out;
    }
}
