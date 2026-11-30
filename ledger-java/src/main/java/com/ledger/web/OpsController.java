package com.ledger.web;

import com.ledger.service.OpsService;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;

@Controller
public class OpsController {
    private final OpsService ops;

    public OpsController(OpsService ops) {
        this.ops = ops;
    }

    @GetMapping("/admin/ops")
    public String page() {
        return "admin_ops";
    }

    @GetMapping("/api/ops/summary")
    @ResponseBody
    public Map<String, Object> summary() {
        return ops.summary();
    }
}
