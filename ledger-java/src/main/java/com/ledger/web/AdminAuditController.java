package com.ledger.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Controller
public class AdminAuditController {
    private final JdbcTemplate jdbc;

    public AdminAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private String where(String user, String action, String from, String to, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (user != null && !user.isBlank()) {
            w.append(" AND (a.user_name LIKE ? OR COALESCE(u.display_name,u.username,'') LIKE ?)");
            args.add("%" + user.trim() + "%");
            args.add("%" + user.trim() + "%");
        }
        if (action != null && !action.isBlank()) {
            w.append(" AND a.action=?");
            args.add(action.trim());
        }
        if (from != null && !from.isBlank()) {
            w.append(" AND a.created_at >= ?::date");
            args.add(from);
        }
        if (to != null && !to.isBlank()) {
            w.append(" AND a.created_at < (?::date + interval '1 day')");
            args.add(to);
        }
        return w.toString();
    }

    @GetMapping("/admin/audit")
    public String audit(@RequestParam(required = false) String user,
                        @RequestParam(required = false) String action,
                        @RequestParam(required = false) String from,
                        @RequestParam(required = false) String to,
                        Model model) {
        List<Object> args = new ArrayList<>();
        String where = where(user, action, from, to, args);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT a.id, a.user_name AS username,
                       COALESCE(u.display_name,u.username,'-') AS uploader,
                       a.action, a.target, a.detail, a.ip,
                       to_char(a.created_at, 'YYYY-MM-DD HH24:MI:SS') AS created
                FROM audit_logs a
                LEFT JOIN upload_batches b ON a.target = 'batch:' || b.id
                LEFT JOIN app_users u ON u.id = b.user_id
                """ + where + " ORDER BY a.created_at DESC LIMIT 500", args.toArray());
        model.addAttribute("rows", rows);
        model.addAttribute("users", jdbc.queryForList("""
                SELECT DISTINCT name FROM (
                  SELECT user_name AS name FROM audit_logs WHERE user_name IS NOT NULL
                  UNION
                  SELECT COALESCE(display_name, username) AS name FROM app_users WHERE active=TRUE
                ) x ORDER BY name
                """, String.class));
        model.addAttribute("actions", jdbc.queryForList(
                "SELECT DISTINCT action FROM audit_logs ORDER BY action", String.class));
        model.addAttribute("user", user == null ? "" : user);
        model.addAttribute("action", action == null ? "" : action);
        model.addAttribute("from", from == null ? "" : from);
        model.addAttribute("to", to == null ? "" : to);
        return "admin_audit";
    }

    @GetMapping("/admin/audit/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String user,
                                         @RequestParam(required = false) String action,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to) {
        List<Object> args = new ArrayList<>();
        String where = where(user, action, from, to, args);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT a.id, a.user_name AS username,
                       COALESCE(u.display_name,u.username,'-') AS uploader,
                       a.action, a.target, a.detail, a.ip,
                       to_char(a.created_at, 'YYYY-MM-DD HH24:MI:SS') AS created
                FROM audit_logs a
                LEFT JOIN upload_batches b ON a.target = 'batch:' || b.id
                LEFT JOIN app_users u ON u.id = b.user_id
                """ + where + " ORDER BY a.created_at DESC", args.toArray());
        StringBuilder out = new StringBuilder("\uFEFF时间,操作人,上传人,动作,对象,详情,IP\n");
        for (Map<String, Object> r : rows) {
            out.append(csv(r.get("created"))).append(',')
                    .append(csv(r.get("username"))).append(',')
                    .append(csv(r.get("uploader"))).append(',')
                    .append(csv(r.get("action"))).append(',')
                    .append(csv(r.get("target"))).append(',')
                    .append(csv(r.get("detail"))).append(',')
                    .append(csv(r.get("ip"))).append('\n');
        }
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        String name = "审计日志.csv";
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(bytes);
    }

    private static String csv(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).replace("\"", "\"\"");
        return "\"" + s + "\"";
    }
}
