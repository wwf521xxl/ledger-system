package com.ledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Threshold alerts for API error rate, LLM failure rate and backup status. */
@Service
public class OpsAlertService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String webhook;
    private final Path logFile;
    private final int minRequests;
    private final double apiThreshold;
    private final double llmThreshold;
    private final long cooldownMs;
    private final Map<String, Long> lastSent = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(800)).build();

    public OpsAlertService(JdbcTemplate jdbc, ObjectMapper json,
                           @Value("${app.ops.alert-webhook:${LEDGER_ALERT_WEBHOOK:}}") String webhook,
                           @Value("${app.ops.alert-log:backup/ops_alerts.log}") String logFile,
                           @Value("${app.ops.min-requests:3}") int minRequests,
                           @Value("${app.ops.api-error-threshold:0.5}") double apiThreshold,
                           @Value("${app.ops.llm-failure-threshold:0.2}") double llmThreshold,
                           @Value("${app.ops.alert-cooldown-seconds:300}") long cooldownSeconds) {
        this.jdbc = jdbc;
        this.json = json;
        this.webhook = webhook == null ? "" : webhook.trim();
        this.logFile = resolvePath(logFile);
        this.minRequests = minRequests;
        this.apiThreshold = apiThreshold;
        this.llmThreshold = llmThreshold;
        this.cooldownMs = cooldownSeconds * 1000L;
    }

    private static Path resolvePath(String configured) {
        Path p = Path.of(configured);
        if (p.isAbsolute()) return p;
        Path cwd = Path.of("").toAbsolutePath();
        for (Path base : new Path[]{cwd, cwd.getParent()}) {
            if (base == null) continue;
            Path candidate = base.resolve(configured).normalize();
            if (Files.exists(candidate.getParent())) return candidate;
        }
        return cwd.resolve(configured).normalize();
    }

    public Map<String, Object> check(Map<String, Object> api, Map<String, Object> llm,
                                     Map<String, Object> backup) {
        List<Map<String, Object>> fired = new ArrayList<>();
        long apiTotal = number(api.get("total"));
        long apiErrors = number(api.get("errors"));
        long llmTotal = number(llm.get("total"));
        long llmFailed = number(llm.get("failed"));
        if (apiTotal >= minRequests && apiTotal > 0 && (double) apiErrors / apiTotal >= apiThreshold) {
            fired.add(alert("api_error_rate",
                    String.format("API 错误率 %.1f%%（%d/%d）超过阈值 %.1f%%",
                            apiErrors * 100.0 / apiTotal, apiErrors, apiTotal, apiThreshold * 100),
                    "api"));
        }
        if (llmTotal >= minRequests && llmTotal > 0 && (double) llmFailed / llmTotal >= llmThreshold) {
            fired.add(alert("llm_failure_rate",
                    String.format("LLM 失败率 %.1f%%（%d/%d）超过阈值 %.1f%%",
                            llmFailed * 100.0 / llmTotal, llmFailed, llmTotal, llmThreshold * 100),
                    "llm"));
        }
        if (backup != null && "failed".equals(String.valueOf(backup.get("status")))) {
            fired.add(alert("backup_failed",
                    "备份失败：" + backup.getOrDefault("message", "unknown"), "backup"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("apiThreshold", apiThreshold);
        out.put("llmThreshold", llmThreshold);
        out.put("minRequests", minRequests);
        out.put("fired", fired);
        out.put("recent", recent());
        return out;
    }

    private Map<String, Object> alert(String kind, String message, String cooldownKey) {
        long now = System.currentTimeMillis();
        Long last = lastSent.get(cooldownKey);
        boolean suppressed = last != null && now - last < cooldownMs;
        boolean delivered = false;
        if (!suppressed) {
            lastSent.put(cooldownKey, now);
            delivered = send(message);
            appendLog(kind, message, delivered);
            persist(kind, message, delivered);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind);
        out.put("message", message);
        out.put("delivered", delivered);
        out.put("suppressed", suppressed);
        return out;
    }

    private boolean send(String message) {
        if (webhook.isBlank()) return false;
        try {
            String body = json.writeValueAsString(Map.of(
                    "msgtype", "text",
                    "text", Map.of("content", "[账务助手] " + message)));
            HttpRequest req = HttpRequest.newBuilder(URI.create(webhook))
                    .timeout(Duration.ofMillis(2000))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() >= 200 && resp.statusCode() < 300;
        } catch (Exception e) {
            return false;
        }
    }

    private void appendLog(String kind, String message, boolean delivered) {
        try {
            Files.createDirectories(logFile.getParent());
            Files.writeString(logFile,
                    java.time.Instant.now() + " " + kind + " delivered=" + delivered + " " + message + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {
        }
    }

    private void persist(String kind, String message, boolean delivered) {
        try {
            jdbc.update("INSERT INTO ops_alert_events(recorded_at,kind,message,delivered,detail) "
                            + "VALUES(now(),?,?,?,?)",
                    kind, message, delivered, webhook.isBlank() ? "webhook-not-configured" : webhook);
        } catch (Exception ignored) {
        }
    }

    private List<Map<String, Object>> recent() {
        try {
            return jdbc.queryForList(
                    "SELECT recorded_at,kind,message,delivered FROM ops_alert_events "
                            + "ORDER BY id DESC LIMIT 10");
        } catch (Exception e) {
            return List.of();
        }
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
