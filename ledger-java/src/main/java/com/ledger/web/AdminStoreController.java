package com.ledger.web;

import com.ledger.domain.AuditLog;
import com.ledger.domain.Store;
import com.ledger.repo.AuditLogRepository;
import com.ledger.repo.StoreRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;
import java.util.List;

@Controller
@RequestMapping("/admin/stores")
public class AdminStoreController {
    private final StoreRepository stores;
    private final AuditLogRepository audits;
    private final JdbcTemplate jdbc;

    public AdminStoreController(StoreRepository stores, AuditLogRepository audits, JdbcTemplate jdbc) {
        this.stores = stores;
        this.audits = audits;
        this.jdbc = jdbc;
    }

    @GetMapping
    public String list(Model model) {
        model.addAttribute("stores", stores.findAllByOrderByNameAsc());
        return "admin_stores";
    }

    @PostMapping
    public String create(@RequestParam String name, @RequestParam(required = false) String aliases,
                         Principal principal, RedirectAttributes ra) {
        name = name == null ? "" : name.trim();
        if (name.isEmpty()) {
            ra.addFlashAttribute("error", "店铺名不能为空");
            return "redirect:/admin/stores";
        }
        if (stores.findByName(name).isPresent()) {
            ra.addFlashAttribute("error", "店铺已存在：" + name);
            return "redirect:/admin/stores";
        }
        Store s = new Store(name);
        s.setAliases(aliases == null ? "" : aliases.trim());
        stores.save(s);
        audits.save(new AuditLog(principal.getName(), "STORE_CREATE", "store:" + s.getId(), "name=" + name, ""));
        ra.addFlashAttribute("ok", "已新增店铺：" + name);
        return "redirect:/admin/stores";
    }

    @PostMapping("/{id}/alias")
    public String alias(@PathVariable Long id, @RequestParam(required = false) String aliases,
                        Principal principal, RedirectAttributes ra) {
        Store s = stores.findById(id).orElse(null);
        if (s == null) {
            ra.addFlashAttribute("error", "店铺不存在");
            return "redirect:/admin/stores";
        }
        s.setAliases(aliases == null ? "" : aliases.trim());
        stores.save(s);
        audits.save(new AuditLog(principal.getName(), "STORE_ALIAS", "store:" + id, "aliases=" + s.getAliases(), ""));
        ra.addFlashAttribute("ok", "已保存别名：" + s.getName());
        return "redirect:/admin/stores";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable Long id, Principal principal, RedirectAttributes ra) {
        Store s = stores.findById(id).orElse(null);
        if (s == null) {
            ra.addFlashAttribute("error", "店铺不存在");
            return "redirect:/admin/stores";
        }
        s.setActive(!s.isActive());
        stores.save(s);
        audits.save(new AuditLog(principal.getName(), s.isActive() ? "STORE_ENABLE" : "STORE_DISABLE",
                "store:" + id, "name=" + s.getName(), ""));
        ra.addFlashAttribute("ok", (s.isActive() ? "已启用：" : "已停用：") + s.getName());
        return "redirect:/admin/stores";
    }

    @PostMapping("/merge")
    @Transactional
    public String merge(@RequestParam Long sourceId, @RequestParam Long targetId,
                        Principal principal, RedirectAttributes ra) {
        if (sourceId.equals(targetId)) {
            ra.addFlashAttribute("error", "不能合并到自己");
            return "redirect:/admin/stores";
        }
        Store source = stores.findById(sourceId).orElse(null);
        Store target = stores.findById(targetId).orElse(null);
        if (source == null || target == null) {
            ra.addFlashAttribute("error", "店铺不存在");
            return "redirect:/admin/stores";
        }
        try {
            // 先处理同 hash 重复流水，避免合并时触发唯一索引。
            jdbc.update("""
                    DELETE FROM flows f
                    WHERE f.store_id=? AND EXISTS (
                      SELECT 1 FROM flows t WHERE t.store_id=? AND t.flow_hash=f.flow_hash
                    )
                    """, sourceId, targetId);
            jdbc.update("UPDATE flows SET store_id=?, store_name=? WHERE store_id=?",
                    targetId, target.getName(), sourceId);
            jdbc.update("UPDATE upload_batches SET store_id=? WHERE store_id=?", targetId, sourceId);
            stores.delete(source);
            refreshTargetSummary(targetId);
            audits.save(new AuditLog(principal.getName(), "STORE_MERGE", "store:" + sourceId,
                    "source=" + source.getName() + " target=" + target.getName(), ""));
            ra.addFlashAttribute("ok", "已合并：" + source.getName() + " → " + target.getName());
        } catch (Exception e) {
            org.springframework.transaction.interceptor.TransactionAspectSupport
                    .currentTransactionStatus().setRollbackOnly();
            ra.addFlashAttribute("error", "合并失败（可能有同店同月批次冲突）：" + e.getMessage());
        }
        return "redirect:/admin/stores";
    }

    private void refreshTargetSummary(Long targetId) {
        List<String> months = jdbc.queryForList(
                "SELECT DISTINCT biz_month FROM flows WHERE store_id=?", String.class, targetId);
        jdbc.update("DELETE FROM month_store_summary WHERE store_id=?", targetId);
        for (String month : months) {
            jdbc.update("""
                    INSERT INTO month_store_summary
                      (biz_month,store_id,gmv,orders,refund,net,days,income,expense,service_fee,other_expense,transfer_net)
                    SELECT biz_month,store_id,
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN income ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='交易收入' THEN 1 ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='退款' THEN ABS(expense) ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN net ELSE 0 END),0),
                      COUNT(DISTINCT CASE WHEN is_transfer=FALSE THEN biz_date END),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN income ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE THEN ABS(expense) ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type='技术服务费' THEN ABS(expense) ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=FALSE AND biz_type NOT IN ('退款','技术服务费') THEN ABS(expense) ELSE 0 END),0),
                      COALESCE(SUM(CASE WHEN is_transfer=TRUE THEN net ELSE 0 END),0)
                    FROM flows WHERE store_id=? AND biz_month=? GROUP BY biz_month,store_id
                    """, targetId, month);
        }
    }
}
