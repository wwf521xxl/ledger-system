package com.ledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@Service
public class WeComNotifier {
    private final String webhook;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3)).build();

    public WeComNotifier(@Value("${app.wecom-webhook:}") String webhook, ObjectMapper json) {
        this.webhook = webhook == null ? "" : webhook.trim();
        this.json = json;
    }

    public void send(String text) {
        if (webhook.isEmpty()) return;
        try {
            String body = json.writeValueAsString(Map.of(
                    "msgtype", "text",
                    "text", Map.of("content", text)));
            HttpRequest req = HttpRequest.newBuilder(URI.create(webhook))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            client.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            System.out.println("[wecom] notify failed: " + e.getMessage());
        }
    }
}
