package com.ledger.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight in-process API metrics. It intentionally does not add a table or
 * a Flyway migration: the panel is about the current process, and the data is
 * reset on restart.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiMetricsFilter implements Filter {
    private final JdbcTemplate jdbc;
    private final AtomicLong total = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong startedAt = new AtomicLong(System.currentTimeMillis());
    private final Map<String, LongAdder> errorsByPath = new ConcurrentHashMap<>();
    private final Deque<Event> recent = new ArrayDeque<>();

    private record Event(long at, String path, int status, long ms) {
    }

    public ApiMetricsFilter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest req) || !(response instanceof HttpServletResponse resp)) {
            chain.doFilter(request, response);
            return;
        }
        String path = req.getRequestURI();
        boolean tracked = (path.startsWith("/api/") || path.startsWith("/upload"))
                && !path.startsWith("/api/ops");
        long t0 = System.currentTimeMillis();
        try {
            chain.doFilter(request, response);
        } finally {
            if (tracked) {
                int status = resp.getStatus() > 0 ? resp.getStatus() : 200;
                total.incrementAndGet();
                if (status >= 400) {
                    errors.incrementAndGet();
                    errorsByPath.computeIfAbsent(path, k -> new LongAdder()).increment();
                }
                // Persist for the post-restart history. A missing V4 table must
                // never break the request path.
                try {
                    jdbc.update(
                            "INSERT INTO ops_api_metrics(recorded_at,path,status,latency_ms,is_error) "
                                    + "VALUES(now(),?,?,?,?)",
                            path, status, (int) (System.currentTimeMillis() - t0), status >= 400);
                } catch (Exception ignored) {
                }
                synchronized (recent) {
                    recent.addLast(new Event(System.currentTimeMillis(), path, status,
                            System.currentTimeMillis() - t0));
                    while (recent.size() > 300) recent.removeFirst();
                }
            }
        }
    }

    public Map<String, Object> snapshot() {
        long n = total.get();
        long e = errors.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", n);
        out.put("errors", e);
        out.put("errorRate", n == 0 ? 0.0 : (double) e / n);
        out.put("since", Instant.ofEpochMilli(startedAt.get()).toString());
        Map<String, Long> byPath = new LinkedHashMap<>();
        errorsByPath.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(10)
                .forEach(x -> byPath.put(x.getKey(), x.getValue().sum()));
        out.put("errorsByPath", byPath);
        synchronized (recent) {
            out.put("recent", recent.stream().map(x -> Map.of(
                    "at", Instant.ofEpochMilli(x.at).toString(),
                    "path", x.path, "status", x.status, "ms", x.ms)).toList());
        }
        return out;
    }
}
