package com.ledger.service;

import com.ledger.repo.StoreRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PerformanceService {
    private final JdbcTemplate jdbc;
    private final StoreRepository stores;

    public PerformanceService(JdbcTemplate jdbc, StoreRepository stores) {
        this.jdbc = jdbc;
        this.stores = stores;
    }

    public record Entry(long id, long employeeId, String employee, long storeId, String store,
                        LocalDate date, BigDecimal gmv, int orders, BigDecimal refund,
                        BigDecimal net, String remark) {
    }

    public record Totals(BigDecimal gmv, int orders, BigDecimal refund, BigDecimal net, long rows) {
    }

    public void save(long employeeId, long storeId, LocalDate date,
                     BigDecimal gmv, int orders, BigDecimal refund, BigDecimal net, String remark) {
        if (date == null) throw new IllegalArgumentException("请选择日期");
        if (storeId <= 0 || stores.findById(storeId).filter(s -> s.isActive()).isEmpty()) {
            throw new IllegalArgumentException("请选择有效店铺");
        }
        if (orders < 0) throw new IllegalArgumentException("订单数不能为负数");
        BigDecimal g = money(gmv);
        BigDecimal r = money(refund);
        BigDecimal n = money(net);
        String note = remark == null ? "" : remark.trim();
        if (note.length() > 500) note = note.substring(0, 500);

        jdbc.update("""
                INSERT INTO daily_performance
                  (employee_id, store_id, biz_date, gmv, orders, refund, net, remark, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,now(),now())
                ON CONFLICT (employee_id, store_id, biz_date)
                DO UPDATE SET gmv=EXCLUDED.gmv, orders=EXCLUDED.orders, refund=EXCLUDED.refund,
                              net=EXCLUDED.net, remark=EXCLUDED.remark, updated_at=now()
                """, employeeId, storeId, date, g, orders, r, n, note);
    }

    public List<Entry> recent(long employeeId, int limit) {
        return jdbc.query("""
                SELECT p.id, p.employee_id, u.display_name, u.username, p.store_id, s.name AS store_name,
                       p.biz_date, p.gmv, p.orders, p.refund, p.net, p.remark
                FROM daily_performance p
                JOIN app_users u ON u.id=p.employee_id
                JOIN stores s ON s.id=p.store_id
                WHERE p.employee_id=?
                ORDER BY p.biz_date DESC, p.updated_at DESC
                LIMIT ?
                """, (rs, i) -> new Entry(
                rs.getLong("id"), rs.getLong("employee_id"),
                display(rs.getString("display_name"), rs.getString("username")),
                rs.getLong("store_id"), rs.getString("store_name"),
                rs.getDate("biz_date").toLocalDate(), rs.getBigDecimal("gmv"), rs.getInt("orders"),
                rs.getBigDecimal("refund"), rs.getBigDecimal("net"), rs.getString("remark")
        ), employeeId, limit);
    }

    public List<Entry> adminList(String month, Long employeeId, Long storeId, int limit) {
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (month != null && month.matches("\\d{4}-\\d{2}")) {
            where.add("to_char(p.biz_date,'YYYY-MM')=?");
            args.add(month);
        }
        if (employeeId != null && employeeId > 0) {
            where.add("p.employee_id=?");
            args.add(employeeId);
        }
        if (storeId != null && storeId > 0) {
            where.add("p.store_id=?");
            args.add(storeId);
        }
        String clause = where.isEmpty() ? "1=1" : String.join(" AND ", where);
        args.add(limit);
        return jdbc.query("""
                SELECT p.id, p.employee_id, u.display_name, u.username, p.store_id, s.name AS store_name,
                       p.biz_date, p.gmv, p.orders, p.refund, p.net, p.remark
                FROM daily_performance p
                JOIN app_users u ON u.id=p.employee_id
                JOIN stores s ON s.id=p.store_id
                WHERE %s
                ORDER BY p.biz_date DESC, p.updated_at DESC
                LIMIT ?
                """.formatted(clause), (rs, i) -> new Entry(
                rs.getLong("id"), rs.getLong("employee_id"),
                display(rs.getString("display_name"), rs.getString("username")),
                rs.getLong("store_id"), rs.getString("store_name"),
                rs.getDate("biz_date").toLocalDate(), rs.getBigDecimal("gmv"), rs.getInt("orders"),
                rs.getBigDecimal("refund"), rs.getBigDecimal("net"), rs.getString("remark")
        ), args.toArray());
    }

    public Totals totals(String month, Long employeeId, Long storeId) {
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (month != null && month.matches("\\d{4}-\\d{2}")) {
            where.add("to_char(p.biz_date,'YYYY-MM')=?");
            args.add(month);
        }
        if (employeeId != null && employeeId > 0) {
            where.add("p.employee_id=?");
            args.add(employeeId);
        }
        if (storeId != null && storeId > 0) {
            where.add("p.store_id=?");
            args.add(storeId);
        }
        String clause = where.isEmpty() ? "1=1" : String.join(" AND ", where);
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT COALESCE(SUM(gmv),0) gmv, COALESCE(SUM(orders),0) orders,
                       COALESCE(SUM(refund),0) refund, COALESCE(SUM(net),0) net, COUNT(*) rows
                FROM daily_performance p WHERE %s
                """.formatted(clause), args.toArray());
        return new Totals(money((BigDecimal) row.get("gmv")), ((Number) row.get("orders")).intValue(),
                money((BigDecimal) row.get("refund")), money((BigDecimal) row.get("net")),
                ((Number) row.get("rows")).longValue());
    }

    private static String display(String displayName, String username) {
        return displayName == null || displayName.isBlank() ? username : displayName;
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }
}
