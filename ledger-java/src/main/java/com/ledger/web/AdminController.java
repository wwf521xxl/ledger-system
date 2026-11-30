package com.ledger.web;

import com.ledger.domain.BatchStatus;
import com.ledger.domain.AppUser;
import com.ledger.domain.UploadBatch;
import com.ledger.domain.UploadFile;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.AuditLogRepository;
import com.ledger.repo.StoreRepository;
import com.ledger.repo.UploadBatchRepository;
import com.ledger.repo.UploadFileRepository;
import com.ledger.service.AsyncImportService;
import com.ledger.service.ImportService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.Arrays;
import java.util.List;

@Controller
public class AdminController {
    private final UploadBatchRepository batches;
    private final StoreRepository stores;
    private final AppUserRepository users;
    private final UploadFileRepository files;
    private final AuditLogRepository audits;
    private final ImportService importer;
    private final AsyncImportService asyncImport;
    private final JdbcTemplate jdbc;

    public AdminController(UploadBatchRepository batches, StoreRepository stores, AppUserRepository users,
                           UploadFileRepository files, AuditLogRepository audits,
                           ImportService importer, AsyncImportService asyncImport, JdbcTemplate jdbc) {
        this.batches = batches;
        this.stores = stores;
        this.users = users;
        this.files = files;
        this.audits = audits;
        this.importer = importer;
        this.asyncImport = asyncImport;
        this.jdbc = jdbc;
    }

    @GetMapping("/admin")
    public String admin(@RequestParam(required = false) Long employeeId,
                        @RequestParam(required = false) Long storeId,
                        @RequestParam(required = false) String month,
                        @RequestParam(required = false) String status,
                        Model model, Principal principal) {
        model.addAttribute("username", users.findByUsername(principal.getName())
                .map(AppUser::getDisplayLabel).orElse(principal.getName()));
        model.addAttribute("pending", batches.findByStatusOrderByCreatedAtAsc(BatchStatus.PENDING));

        List<UploadBatch> recentAll = batches.findAllByOrderByCreatedAtDesc();
        List<UploadBatch> filtered = recentAll.stream()
                .filter(b -> employeeId == null || employeeId <= 0
                        || (b.getUploader() != null && employeeId.equals(b.getUploader().getId())))
                .filter(b -> storeId == null || storeId <= 0
                        || (b.getStore() != null && storeId.equals(b.getStore().getId())))
                .filter(b -> month == null || month.isBlank() || month.equals(b.getMonth()))
                .filter(b -> {
                    if (status == null || status.isBlank()) return true;
                    try {
                        return b.getStatus() == BatchStatus.valueOf(status);
                    } catch (Exception e) {
                        return true;
                    }
                })
                .limit(200)
                .toList();
        model.addAttribute("recent", filtered);
        model.addAttribute("employees", users.findByRoleOrderByIdAsc(com.ledger.domain.Role.EMPLOYEE));
        model.addAttribute("stores", stores.findAllByOrderByNameAsc());
        model.addAttribute("filterEmployeeId", employeeId);
        model.addAttribute("filterStoreId", storeId);
        model.addAttribute("filterMonth", month == null ? "" : month);
        model.addAttribute("filterStatus", status == null ? "" : status);
        model.addAttribute("pendingCount", batches.countByStatus(BatchStatus.PENDING));
        model.addAttribute("approvedCount", batches.countByStatus(BatchStatus.APPROVED));
        Long flows = jdbc.queryForObject("SELECT COUNT(*) FROM flows", Long.class);
        model.addAttribute("flowCount", flows == null ? 0 : flows);
        model.addAttribute("storeCount", stores.count());
        String latestMonth = jdbc.queryForObject("SELECT MAX(biz_month) FROM flows", String.class);
        Double latestGmv = latestMonth == null ? 0.0 : jdbc.queryForObject(
                "SELECT COALESCE(SUM(income),0) FROM flows WHERE biz_month=? AND biz_type='交易收入' AND is_transfer=FALSE",
                Double.class, latestMonth);
        model.addAttribute("latestMonth", latestMonth == null ? "—" : latestMonth);
        model.addAttribute("latestGmv", latestGmv == null ? 0.0 : latestGmv);

        model.addAttribute("failedBatches", recentAll.stream()
                .filter(b -> b.getStatus() == BatchStatus.REJECTED || b.getStatus() == BatchStatus.CONFLICT)
                .limit(10).toList());
        model.addAttribute("processingCount", recentAll.stream()
                .filter(b -> b.getStatus() == BatchStatus.PENDING || b.getStatus() == BatchStatus.PARSING)
                .count());
        List<String> missingStores = latestMonth == null ? List.of() : jdbc.queryForList("""
                SELECT s.name FROM stores s
                WHERE s.active=true AND NOT EXISTS (
                  SELECT 1 FROM flows f
                  WHERE f.store_id=s.id AND f.biz_month=? AND f.is_transfer=FALSE
                ) ORDER BY s.name
                """, String.class, latestMonth);
        model.addAttribute("missingStores", missingStores);
        long todayTotal = 0;
        long todayOk = 0;
        try {
            Long t = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM upload_batches
                    WHERE created_at::date = CURRENT_DATE
                      AND status IN ('APPROVED','REJECTED','CONFLICT')
                    """, Long.class);
            todayTotal = t == null ? 0 : t;
            Long ok = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM upload_batches
                    WHERE created_at::date = CURRENT_DATE AND status='APPROVED'
                    """, Long.class);
            todayOk = ok == null ? 0 : ok;
        } catch (Exception ignored) {
        }
        model.addAttribute("todayTotal", todayTotal);
        model.addAttribute("todayOk", todayOk);
        model.addAttribute("todaySuccessRate", todayTotal == 0
                ? "—" : String.format(java.util.Locale.ROOT, "%.1f%%", todayOk * 100.0 / todayTotal));

        long failedTotal = batches.countByStatus(BatchStatus.REJECTED)
                + batches.countByStatus(BatchStatus.CONFLICT);
        model.addAttribute("failedTotal", failedTotal);

        long duplicateOrders = 0;
        long refundAnomalies = 0;
        if (latestMonth != null) {
            try {
                Long d = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM (
                          SELECT store_id,biz_month,order_no,biz_type,income,expense
                          FROM flows
                          WHERE biz_month=? AND is_transfer=FALSE
                            AND order_no IS NOT NULL AND order_no <> ''
                          GROUP BY store_id,biz_month,order_no,biz_type,income,expense
                          HAVING COUNT(*) > 1
                        ) x
                        """, Long.class, latestMonth);
                duplicateOrders = d == null ? 0 : d;
            } catch (Exception ignored) {
            }
            try {
                Long r = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM month_store_summary
                        WHERE biz_month=? AND gmv > 0 AND refund / gmv > 0.10
                        """, Long.class, latestMonth);
                refundAnomalies = r == null ? 0 : r;
            } catch (Exception ignored) {
            }
        }
        model.addAttribute("duplicateOrders", duplicateOrders);
        model.addAttribute("refundAnomalies", refundAnomalies);
        // 当前员工自助撤回即时生效，没有待处理申请。
        model.addAttribute("pendingRevokeCount", 0L);
        model.addAttribute("recentAudits", jdbc.queryForList("""
                SELECT user_name AS username, action, target, detail,
                       to_char(created_at, 'MM-dd HH:mm:ss') AS created
                FROM audit_logs ORDER BY created_at DESC LIMIT 8
                """));
        return "admin";
    }

    @GetMapping("/admin/batches/{id}")
    public String batch(@PathVariable Long id, Model model) {
        UploadBatch batch = batches.findById(id).orElse(null);
        if (batch == null) return "redirect:/admin";
        model.addAttribute("batch", batch);
        model.addAttribute("files", files.findByBatch_Id(id));
        model.addAttribute("audits", audits.findByTargetOrderByCreatedAtDesc("batch:" + id));
        model.addAttribute("oldBatches", batches.findByStore_IdAndMonthAndIdNotOrderByCreatedAtDesc(
                batch.getStore().getId(), batch.getMonth(), batch.getId()));
        String details = batch.getErrorDetails();
        List<String> lines = details == null || details.isBlank()
                ? List.of() : Arrays.stream(details.split("\\R")).filter(x -> !x.isBlank()).toList();
        model.addAttribute("errorLines", lines);
        return "admin_batch";
    }

    @GetMapping("/admin/files/{id}")
    public ResponseEntity<Resource> download(@PathVariable Long id) throws Exception {
        UploadFile f = files.findById(id).orElse(null);
        if (f == null) return ResponseEntity.notFound().build();
        Path p = Path.of(f.getStoredPath());
        if (!Files.exists(p)) return ResponseEntity.notFound().build();
        String encoded = URLEncoder.encode(f.getFilename(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new FileSystemResource(p));
    }

    @PostMapping("/admin/batches/{id}/approve")
    public String approve(@PathVariable Long id,
                          @RequestParam(defaultValue = "false") boolean overwrite,
                          Principal principal,
                          RedirectAttributes ra) {
        asyncImport.start(id, overwrite, principal.getName());
        ra.addFlashAttribute("ok", "已提交后台解析，稍后刷新查看状态");
        return "redirect:/admin";
    }

    @PostMapping("/admin/batches/{id}/revoke")
    public String revoke(@PathVariable Long id, Principal principal, RedirectAttributes ra) {
        try {
            long deleted = importer.revoke(id, principal.getName());
            ra.addFlashAttribute("ok", "已撤销批次 #" + id + "，删除流水 " + deleted + " 条");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "撤销失败：" + e.getMessage());
        }
        return "redirect:/admin/batches/" + id;
    }

    @PostMapping("/admin/batches/bulk-revoke")
    public String bulkRevoke(@RequestParam(name = "batchIds", required = false) List<Long> batchIds,
                             Principal principal, RedirectAttributes ra) {
        if (batchIds == null || batchIds.isEmpty()) {
            ra.addFlashAttribute("error", "请先选择要撤销的批次");
            return "redirect:/admin";
        }
        int ok = 0;
        long deleted = 0;
        List<String> errors = new java.util.ArrayList<>();
        for (Long id : new java.util.LinkedHashSet<>(batchIds)) {
            try {
                deleted += importer.revoke(id, principal.getName());
                ok++;
            } catch (Exception e) {
                errors.add("#" + id + "：" + e.getMessage());
            }
        }
        if (ok > 0) ra.addFlashAttribute("ok", "已撤销 " + ok + " 个批次，删除流水 " + deleted + " 条，并清理源文件");
        if (!errors.isEmpty()) ra.addFlashAttribute("error", "部分失败：" + String.join("；", errors));
        return "redirect:/admin";
    }

    @PostMapping("/admin/batches/{id}/reject")
    public String reject(@PathVariable Long id,
                         @RequestParam(defaultValue = "管理员驳回") String reason,
                         Principal principal,
                         RedirectAttributes ra) {
        importer.reject(id, reason, principal.getName());
        ra.addFlashAttribute("ok", "已驳回");
        return "redirect:/admin";
    }
}
