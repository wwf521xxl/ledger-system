package com.ledger.web;

import com.ledger.service.SummaryService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/summary")
public class SummaryApiController {
    private final SummaryService summary;

    public SummaryApiController(SummaryService summary) {
        this.summary = summary;
    }

    @GetMapping("/years")
    public Map<String, Object> years() {
        List<String> years = summary.years();
        return Map.of("ok", true, "years", years);
    }

    @GetMapping
    public Map<String, Object> year(@RequestParam String year) {
        return summary.year(year);
    }
}
