package com.ledger.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledger.config.ApiMetricsFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only operational summary for the /admin/ops page. */
@Service
public class OpsService {
    private final JdbcTemplate jdbc;
    private final ApiMetricsFilter apiMetrics;
    private final OpsAlertService alerts;
    private final ObjectMapper json;
    private final String l2Url;
    private final Path traceFile;
    private final Path backupStatusFile;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(800)).build();

    public OpsService(JdbcTemplate jdbc, ApiMetricsFilter apiMetrics, OpsAlertService alerts,
                      ObjectMapper json,
                      @Value("${app.l2-url:http://127.0.0.1:8787}") String l2Url,
                      @Value("${app.l2-trace-file:l2-agent/data/traces.jsonl}") String traceFile,
                      @Value("${app.backup-status-file:backup/backup_status.json}") String backupStatusFile) {
        this.jdbc = jdbc;
        this.apiMetrics = apiMetrics;
        this.alerts = alerts;
        this.json = json;
        this.l2Url = l2Url.replaceAll("/+$", "");
        this.traceFile = resolvePath(traceFile);
        this.backupStatusFile = resolvePath(backupStatusFile);
    }

    /** Resolve relative config paths from both the app dir and the project root. */
    private static Path resolvePath(String configured) {
        Path p = Path.of(configured);
        if (p.isAbsolute()) return p;
        Path cwd = Path.of("").toAbsolutePath();
        for (Path base : new Path[]{cwd, cwd.getParent()}) {
            if (base == null) continue;
            Path candidate = base.resolve(configured).normalize();
            if (Files.exists(candidate)) return candidate;
        }
        return cwd.resolve(configured).normalize();
    }

    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", Instant.now().toString());
        out.put("health", health());
        Map<String, Object> api = apiHistory();
        Map<String, Object> llm = llm();
        Map<String, Object> backup = backup();
        out.put("api", api);
        out.put("llm", llm);
        out.put("backup", backup);
        out.put("alerts", alerts.check(api, llm, backup));
        out.put("disk", disk());
        return out;
    }

    private Map<String, Object> apiHistory() {
        Map<String, Object> out = new LinkedHashMap<>(apiMetrics.snapshot());
        try {
            Long total = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ops_api_metrics WHERE recorded_at > now() - interval '24 hours'",
                    Long.class);
            Long errors = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ops_api_metrics WHERE recorded_at > now() - interval '24 hours' "
                            + "AND is_error=true", Long.class);
            long n = total == null ? 0 : total;
            long e = errors == null ? 0 : errors;
            out.put("total", n);
            out.put("errors", e);
            out.put("errorRate", n == 0 ? 0.0 : (double) e / n);
            out.put("source", "db-24h");
            out.put("since", Instant.now().minus(Duration.ofHours(24)).toString());
            List<Map<String, Object>> byPath = jdbc.queryForList(
                    "SELECT path, COUNT(*) AS n FROM ops_api_metrics "
                            + "WHERE recorded_at > now() - interval '24 hours' AND is_error=true "
                            + "GROUP BY path ORDER BY n DESC LIMIT 10");
            Map<String, Long> errorsByPath = new LinkedHashMap<>();
            for (Map<String, Object> row : byPath) {
                errorsByPath.put(String.valueOf(row.get("path")),
                        ((Number) row.get("n")).longValue());
            }
            out.put("errorsByPath", errorsByPath);
            out.put("recent", jdbc.queryForList(
                    "SELECT recorded_at AS at, path, status, latency_ms AS ms FROM ops_api_metrics "
                            + "ORDER BY id DESC LIMIT 20"));
        } catch (Exception ignored) {
            out.put("source", "process-memory");
        }
        return out;
    }

    private Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            out.put("db", true);
            out.put("dbLatencyMs", System.currentTimeMillis() - t0);
        } catch (Exception e) {
            out.put("db", false);
            out.put("dbError", e.getMessage());
        }
        try {
            String version = jdbc.queryForObject(
                    "SELECT version FROM flyway_schema_history WHERE success=true "
                            + "ORDER BY installed_rank DESC LIMIT 1", String.class);
            out.put("flyway", version == null ? "unknown" : version);
        } catch (Exception e) {
            out.put("flyway", "not-installed");
        }
        long l2t = System.currentTimeMillis();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(l2Url + "/health"))
                    .timeout(Duration.ofMillis(800)).GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            out.put("l2", resp.statusCode() == 200);
            out.put("l2Status", resp.statusCode());
            out.put("l2LatencyMs", System.currentTimeMillis() - l2t);
        } catch (Exception e) {
            out.put("l2", false);
            out.put("l2Error", e.getMessage());
        }
        return out;
    }

    private Map<String, Object> llm() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Path> files = new ArrayList<>();
        Path dir = traceFile.getParent();
        try {
            if (dir != null && Files.isDirectory(dir)) {
                try (var stream = Files.list(dir)) {
                    stream.filter(p -> {
                                String n = p.getFileName().toString();
                                return n.startsWith("traces") && n.endsWith(".jsonl");
                            })
                            .sorted()
                            .forEach(files::add);
                }
            }
        } catch (Exception ignored) {
        }
        if (files.isEmpty() && Files.exists(traceFile)) files.add(traceFile);
        if (files.isEmpty()) {
            out.put("available", false);
            out.put("error", "trace file not found: " + traceFile.toAbsolutePath());
            return out;
        }
        long total = 0, failed = 0;
        Deque<String> recent = new java.util.ArrayDeque<>();
        try {
            for (Path file : files) {
                try (var lines = Files.lines(file)) {
                    for (var it = lines.iterator(); it.hasNext(); ) {
                        String line = it.next();
                        try {
                            JsonNode n = json.readTree(line);
                            String status = n.path("status").asText("");
                            if (status.startsWith("llm") || status.equals("validation_fallback")) {
                                total++;
                                if (status.equals("llm_error") || status.equals("validation_fallback")) failed++;
                            }
                            if (n.has("question")) {
                                String q = n.path("question").asText("");
                                recent.addLast(status + " | " + (q.length() > 60 ? q.substring(0, 60) : q));
                                while (recent.size() > 12) recent.removeFirst();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            out.put("available", true);
            out.put("traceFile", traceFile.toAbsolutePath().toString());
            out.put("traceFiles", files.size());
            out.put("total", total);
            out.put("failed", failed);
            out.put("failureRate", total == 0 ? 0.0 : (double) failed / total);
            out.put("recent", new ArrayList<>(recent));
            return out;
        } catch (Exception e) {
            out.put("available", false);
            out.put("error", e.getMessage());
            return out;
        }
    }

    private Map<String, Object> backup() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Files.exists(backupStatusFile)) {
            out.put("status", "missing");
            out.put("file", backupStatusFile.toAbsolutePath().toString());
            return out;
        }
        try {
            String text = Files.readString(backupStatusFile);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
            JsonNode n = json.readTree(text);
            out.put("status", n.path("status").asText("unknown"));
            out.put("timestamp", n.path("timestamp").asText(""));
            out.put("dump", n.path("dump").asText(""));
            out.put("size", n.path("size").asLong(0));
            out.put("message", n.path("message").asText(""));
            return out;
        } catch (Exception e) {
            out.put("status", "invalid");
            out.put("error", e.getMessage());
            return out;
        }
    }

    private Map<String, Object> disk() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            FileStore store = Files.getFileStore(Path.of(".").toAbsolutePath());
            long usable = store.getUsableSpace();
            long total = store.getTotalSpace();
            out.put("usableBytes", usable);
            out.put("totalBytes", total);
            out.put("usableGb", Math.round(usable / 1024.0 / 1024 / 1024 * 10) / 10.0);
            out.put("usedPct", total == 0 ? 0 : (double) (total - usable) / total);
        } catch (Exception e) {
            out.put("error", e.getMessage());
        }
        return out;
    }
}
