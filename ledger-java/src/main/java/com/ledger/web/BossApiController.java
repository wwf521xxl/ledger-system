package com.ledger.web;

import com.ledger.service.BossService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/boss")
public class BossApiController {
    private final BossService boss;

    public BossApiController(BossService boss) {
        this.boss = boss;
    }

    @GetMapping
    public Map<String, Object> dashboard(@RequestParam(required = false) String month) {
        return boss.dashboard(month);
    }

    @GetMapping("/store/{id}")
    public Map<String, Object> store(@PathVariable Long id, @RequestParam String month) {
        return boss.store(id, month);
    }
}
