package com.ledger.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SummaryService {
    private final JdbcTemplate jdbc;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private final Map<String, List<String>> yearsCache = new ConcurrentHashMap<>();

    private record Cached(long at, Map<String, Object> data) {
    }

    public SummaryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void clearCache() {
        cache.clear();
        yearsCache.clear();
    }

    public List<String> years() {
        List<String> hit = yearsCache.get("years");
        if (hit != null) return hit;
        List<String> years = jdbc.queryForList(
                "SELECT DISTINCT LEFT(biz_month,4) y FROM month_store_summary ORDER BY y DESC", String.class);
        yearsCache.put("years", years);
        return years;
    }

    public Map<String, Object> year(String year) {
        if (year == null || !year.matches("\\d{4}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "year 必须是 YYYY");
        }
        Cached hit = cache.get(year);
        if (hit != null && System.currentTimeMillis() - hit.at < 60_000) {
            return hit.data;
        }
        String from = year + "-01";
        String to = (Integer.parseInt(year) + 1) + "-01";
        List<Map<String, Object>> months = jdbc.queryForList("""
                SELECT biz_month AS month,
                  COALESCE(SUM(gmv),0) AS gmv,
                  COALESCE(SUM(orders),0) AS orders,
                  COALESCE(SUM(refund),0) AS refund,
                  COALESCE(SUM(net),0) AS net,
                  COUNT(DISTINCT store_id) AS stores
                FROM month_store_summary
                WHERE biz_month >= ? AND biz_month < ?
                GROUP BY biz_month ORDER BY biz_month
                """, from, to);
        for (Map<String, Object> m : months) {
            double gmv = ((Number) m.get("gmv")).doubleValue();
            double refund = ((Number) m.get("refund")).doubleValue();
            m.put("refundRate", gmv == 0 ? 0 : refund / gmv);
        }

        List<Map<String, Object>> stores = jdbc.queryForList("""
                SELECT s.id AS storeId, s.name AS name,
                  COUNT(DISTINCT m.biz_month) AS months,
                  COALESCE(SUM(m.gmv),0) AS gmv,
                  COALESCE(SUM(m.orders),0) AS orders,
                  COALESCE(SUM(m.refund),0) AS refund,
                  COALESCE(SUM(m.net),0) AS net
                FROM month_store_summary m JOIN stores s ON s.id=m.store_id
                WHERE m.biz_month >= ? AND m.biz_month < ?
                GROUP BY s.id,s.name ORDER BY gmv DESC
                """, from, to);
        for (Map<String, Object> s : stores) {
            double gmv = ((Number) s.get("gmv")).doubleValue();
            double refund = ((Number) s.get("refund")).doubleValue();
            s.put("refundRate", gmv == 0 ? 0 : refund / gmv);
        }

        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT COALESCE(SUM(gmv),0) gmv, COALESCE(SUM(orders),0) orders,
                       COALESCE(SUM(refund),0) refund, COALESCE(SUM(net),0) net
                FROM month_store_summary WHERE biz_month >= ? AND biz_month < ?
                """, from, to);
        double gmv = ((Number) totals.get("gmv")).doubleValue();
        double refund = ((Number) totals.get("refund")).doubleValue();
        totals.put("refundRate", gmv == 0 ? 0 : refund / gmv);
        totals.put("months", months.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("year", year);
        out.put("months", months);
        out.put("stores", stores);
        out.put("totals", totals);
        cache.put(year, new Cached(System.currentTimeMillis(), out));
        return out;
    }
}
