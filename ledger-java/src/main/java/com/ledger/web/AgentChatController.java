package com.ledger.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentChatController {
    private final ObjectMapper json;
    private final String l2Url;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public AgentChatController(ObjectMapper json, @Value("${app.l2-url:http://127.0.0.1:8787}") String l2Url) {
        this.json = json;
        this.l2Url = l2Url.replaceAll("/+$", "");
    }

    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> chat(@RequestBody Map<String, String> body) {
        String question = body.getOrDefault("question", "").trim();
        if (question.isEmpty() || question.length() > 500) {
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"问题不能为空且不能超过 500 字\"}");
        }
        try {
            String sessionId = body.getOrDefault("session_id", "default");
            if (sessionId.isBlank()) sessionId = "default";
            String payload = json.writeValueAsString(Map.of(
                    "question", question,
                    "session_id", sessionId.substring(0, Math.min(80, sessionId.length()))));
            HttpRequest req = HttpRequest.newBuilder(URI.create(l2Url + "/api/chat"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            return ResponseEntity.status(resp.statusCode())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(resp.body());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\":\"L2 Agent 未启动或不可用：" + e.getMessage().replace("\"", "'") + "\"}");
        }
    }
}
