package com.ledger.web;

import com.ledger.service.AgentExportService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentExportController {
    private final AgentExportService exporter;

    public AgentExportController(AgentExportService exporter) {
        this.exporter = exporter;
    }

    @PostMapping("/export/{format}")
    public ResponseEntity<byte[]> export(@PathVariable String format, @RequestBody Map<String, Object> data) throws Exception {
        String fmt = format.toLowerCase();
        if (!fmt.equals("xlsx") && !fmt.equals("pdf")) {
            return ResponseEntity.badRequest().build();
        }
        byte[] bytes = fmt.equals("xlsx") ? exporter.excel(data) : exporter.pdf(data);
        String ext = fmt.equals("xlsx") ? "xlsx" : "pdf";
        String name = "AI分析_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")) + "." + ext;
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        MediaType type = fmt.equals("xlsx")
                ? MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                : MediaType.APPLICATION_PDF;
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(type)
                .body(bytes);
    }
}
