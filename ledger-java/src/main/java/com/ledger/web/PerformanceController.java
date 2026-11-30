package com.ledger.web;

import com.ledger.domain.AppUser;
import com.ledger.domain.Role;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.StoreRepository;
import com.ledger.service.PerformanceService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

@Controller
public class PerformanceController {
    private final PerformanceService performance;
    private final AppUserRepository users;
    private final StoreRepository stores;

    public PerformanceController(PerformanceService performance, AppUserRepository users, StoreRepository stores) {
        this.performance = performance;
        this.users = users;
        this.stores = stores;
    }

    @GetMapping("/performance")
    public String employeePage(Model model, Principal principal) {
        AppUser user = users.findByUsername(principal.getName()).orElseThrow();
        model.addAttribute("username", user.getDisplayLabel());
        model.addAttribute("stores", stores.findByActiveTrueOrderByNameAsc());
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("entries", performance.recent(user.getId(), 50));
        return "performance";
    }

    @PostMapping("/performance")
    public String save(@RequestParam Long storeId,
                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate,
                       @RequestParam(required = false) BigDecimal gmv,
                       @RequestParam(defaultValue = "0") int orders,
                       @RequestParam(required = false) BigDecimal refund,
                       @RequestParam(required = false) BigDecimal net,
                       @RequestParam(required = false) String remark,
                       Principal principal,
                       RedirectAttributes ra) {
        try {
            AppUser user = users.findByUsername(principal.getName()).orElseThrow();
            performance.save(user.getId(), storeId, bizDate,
                    gmv == null ? BigDecimal.ZERO : gmv, orders,
                    refund == null ? BigDecimal.ZERO : refund,
                    net == null ? BigDecimal.ZERO : net, remark);
            ra.addFlashAttribute("ok", "已保存：" + bizDate + " 的个人业绩");
        } catch (Exception e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/performance";
    }

    @GetMapping("/admin/performance")
    public String adminPage(@RequestParam(required = false) String month,
                            @RequestParam(required = false) Long employeeId,
                            @RequestParam(required = false) Long storeId,
                            Model model, Principal principal) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            month = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"));
        }
        model.addAttribute("username", users.findByUsername(principal.getName())
                .map(AppUser::getDisplayLabel).orElse(principal.getName()));
        model.addAttribute("month", month);
        model.addAttribute("employeeId", employeeId);
        model.addAttribute("storeId", storeId);
        model.addAttribute("employees", users.findByRoleOrderByIdAsc(Role.EMPLOYEE));
        model.addAttribute("stores", stores.findByActiveTrueOrderByNameAsc());
        model.addAttribute("entries", performance.adminList(month, employeeId, storeId, 500));
        model.addAttribute("totals", performance.totals(month, employeeId, storeId));
        return "admin_performance";
    }
}
