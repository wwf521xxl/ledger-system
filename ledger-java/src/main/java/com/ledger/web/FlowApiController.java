package com.ledger.web;

import com.ledger.service.FlowQueryService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/flows")
public class FlowApiController {
    private final FlowQueryService flows;
    private final JdbcTemplate jdbc;

    public FlowApiController(FlowQueryService flows, JdbcTemplate jdbc) {
        this.flows = flows;
        this.jdbc = jdbc;
    }

    @GetMapping("/months")
    public Map<String, Object> months() {
        List<String> months = flows.months();
        return Map.of("ok", true, "months", months);
    }

    @GetMapping
    public Map<String, Object> query(@RequestParam String month,
                                     @RequestParam(required = false) Long store_id,
                                     @RequestParam(required = false) String date_from,
                                     @RequestParam(required = false) String date_to,
                                     @RequestParam(required = false) String type,
                                     @RequestParam(defaultValue = "date_desc") String sort,
                                     @RequestParam(defaultValue = "1") int page,
                                     @RequestParam(name = "page_size", defaultValue = "100") int pageSize) {
        return flows.query(month, store_id, date_from, date_to, type, sort, page, pageSize);
    }

    @GetMapping("/detail")
    public Map<String, Object> detail(@RequestParam String month,
                                      @RequestParam(required = false) Long store_id,
                                      @RequestParam(required = false) String date_from,
                                      @RequestParam(required = false) String date_to,
                                      @RequestParam(name = "biz_type", required = false) String bizType,
                                      @RequestParam(name = "detail_type", required = false) String detailType,
                                      @RequestParam(defaultValue = "date_desc") String sort,
                                      @RequestParam(defaultValue = "1") int page,
                                      @RequestParam(name = "page_size", defaultValue = "200") int pageSize) {
        return flows.detail(month, store_id, date_from, date_to, bizType, detailType, sort, page, pageSize);
    }

    @GetMapping("/export")
    public void export(@RequestParam String month,
                       @RequestParam(required = false) Long store_id,
                       @RequestParam(required = false) String date_from,
                       @RequestParam(required = false) String date_to,
                       @RequestParam(required = false) String type,
                       @RequestParam(defaultValue = "date_desc") String sort,
                       HttpServletResponse response) throws Exception {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month 必须是 YYYY-MM");
        }
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        where.add("biz_month = ?");
        args.add(month);
        if (store_id != null && store_id > 0) { where.add("store_id = ?"); args.add(store_id); }
        if (date_from != null && !date_from.isBlank()) { where.add("biz_date >= ?"); args.add(date_from); }
        if (date_to != null && !date_to.isBlank()) { where.add("biz_date <= ?"); args.add(date_to); }
        if (type != null && !type.isBlank()) { where.add("biz_type = ?"); args.add(type); }
        String order = switch (sort) {
            case "date_asc" -> "biz_date ASC, id ASC";
            case "amount_desc" -> "ABS(net) DESC, biz_date DESC";
            case "amount_asc" -> "ABS(net) ASC, biz_date DESC";
            default -> "biz_date DESC, id DESC";
        };
        String sql = "SELECT biz_date, store_name, order_no, biz_type, biz_desc, income, expense, net, is_transfer "
                + "FROM flows WHERE " + String.join(" AND ", where) + " ORDER BY " + order;

        response.setContentType("text/csv;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"flows_" + month + "_" + (store_id == null ? "all" : store_id) + ".csv\"");
        PrintWriter w = response.getWriter();
        w.write('\ufeff');
        w.println("日期,店铺,订单号,账务类型,业务描述,收入,支出,净额,资金划转");
        jdbc.query(sql, (ResultSetExtractor<Void>) rs -> {
            while (rs.next()) {
                w.println(String.join(",",
                        csv(rs.getString("biz_date")), csv(rs.getString("store_name")),
                        csv(rs.getString("order_no")), csv(rs.getString("biz_type")),
                        csv(rs.getString("biz_desc")),
                        String.format("%.2f", rs.getDouble("income")),
                        String.format("%.2f", rs.getDouble("expense")),
                        String.format("%.2f", rs.getDouble("net")),
                        rs.getBoolean("is_transfer") ? "是" : "否"));
            }
            return null;
        }, args.toArray());
        w.flush();
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
