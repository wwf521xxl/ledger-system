package com.ledger.web;

import com.ledger.service.SemanticService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/semantic")
public class SemanticController {
    private final SemanticService semantic;

    public SemanticController(SemanticService semantic) {
        this.semantic = semantic;
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        return semantic.metrics();
    }

    @GetMapping("/dq")
    public Map<String, Object> dq(@RequestParam(required = false) String month) {
        return semantic.dq(month);
    }

    @GetMapping("/lineage")
    public Map<String, Object> lineage(@RequestParam Long storeId,
                                       @RequestParam(required = false) String month) {
        return semantic.lineage(storeId, month);
    }
}
