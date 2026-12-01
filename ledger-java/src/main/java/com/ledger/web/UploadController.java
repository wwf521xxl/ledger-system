package com.ledger.web;

import com.ledger.domain.*;
import com.ledger.importer.FlowRow;
import com.ledger.importer.LedgerParser;
import com.ledger.importer.ParseResult;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.AuditLogRepository;
import com.ledger.repo.StoreRepository;
import com.ledger.repo.UploadBatchRepository;
import com.ledger.repo.UploadFileRepository;
import com.ledger.service.AsyncImportService;
import com.ledger.service.AutoPackageService;
import com.ledger.service.ImportService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Controller
public class UploadController {
    private final StoreRepository stores;
    private final AppUserRepository users;
    private final UploadBatchRepository batches;
    private final UploadFileRepository files;
    private final AuditLogRepository audits;
    private final AsyncImportService asyncImport;
    private final ImportService importer;
    private final LedgerParser parser;
    private final AutoPackageService autoPackage;
    private final ObjectMapper json;
    private final Path uploadDir;

    public UploadController(StoreRepository stores, AppUserRepository users, UploadBatchRepository batches,
                            UploadFileRepository files, AuditLogRepository audits,
                            AsyncImportService asyncImport, ImportService importer, LedgerParser parser,
                            AutoPackageService autoPackage, ObjectMapper json,
                            @Value("${app.upload-dir}") String uploadDir) {
        this.stores = stores;
        this.users = users;
        this.batches = batches;
        this.files = files;
        this.audits = audits;
        this.asyncImport = asyncImport;
        this.importer = importer;
        this.parser = parser;
        this.autoPackage = autoPackage;
        this.json = json;
        this.uploadDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    @GetMapping("/upload")
    public String page(Model model, java.security.Principal principal,
                       @RequestParam(defaultValue = "all") String status) {
        List<UploadBatch> allMine = batches.findByUploader_UsernameOrderByCreatedAtDesc(principal.getName());
        String filter = switch (status == null ? "all" : status) {
            case "approved", "revoked", "failed" -> status;
            default -> "all";
        };
        long approvedCount = allMine.stream().filter(b -> b.getStatus() == BatchStatus.APPROVED).count();
        long revokedCount = allMine.stream().filter(b -> b.getStatus() == BatchStatus.REVOKED).count();
        long failedCount = allMine.stream()
                .filter(b -> b.getStatus() == BatchStatus.REJECTED || b.getStatus() == BatchStatus.CONFLICT)
                .count();
        List<UploadBatch> mine = allMine.stream().filter(b -> switch (filter) {
            case "approved" -> b.getStatus() == BatchStatus.APPROVED;
            case "revoked" -> b.getStatus() == BatchStatus.REVOKED;
            case "failed" -> b.getStatus() == BatchStatus.REJECTED || b.getStatus() == BatchStatus.CONFLICT;
            default -> true;
        }).toList();
        model.addAttribute("stores", stores.findByActiveTrueOrderByNameAsc());
        model.addAttribute("months", months());
        model.addAttribute("mine", mine);
        model.addAttribute("statusFilter", filter);
        model.addAttribute("allCount", allMine.size());
        model.addAttribute("approvedCount", approvedCount);
        model.addAttribute("revokedCount", revokedCount);
        model.addAttribute("failedCount", failedCount);
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        java.util.Set<Long> revocable = allMine.stream()
                .filter(b -> b.getStatus() == BatchStatus.APPROVED)
                .filter(b -> b.getCreatedAt().atZone(java.time.ZoneId.of("Asia/Shanghai"))
                        .toLocalDate().equals(today))
                .map(UploadBatch::getId)
                .collect(java.util.stream.Collectors.toSet());
        model.addAttribute("revocable", revocable);
        model.addAttribute("latest", mine.isEmpty() ? null : mine.get(0));
        model.addAttribute("failedReason", allMine.stream()
                .filter(b -> b.getStatus() == BatchStatus.REJECTED || b.getStatus() == BatchStatus.CONFLICT)
                .map(UploadBatch::getRejectReason).filter(x -> x != null && !x.isBlank())
                .findFirst().orElse(""));
        model.addAttribute("username", users.findByUsername(principal.getName())
                .map(AppUser::getDisplayLabel).orElse(principal.getName()));
        return "upload";
    }

    @GetMapping("/upload/batches/{id}")
    public String batch(@PathVariable Long id, Model model, java.security.Principal principal) {
        UploadBatch b = batches.findById(id).orElse(null);
        if (b == null || !b.getUploader().getUsername().equals(principal.getName())) {
            return "redirect:/upload";
        }
        model.addAttribute("batch", b);
        model.addAttribute("files", files.findByBatch_Id(id));
        model.addAttribute("audits", audits.findByTargetOrderByCreatedAtDesc("batch:" + id));
        String details = b.getErrorDetails();
        model.addAttribute("errorLines", details == null || details.isBlank()
                ? List.of() : java.util.Arrays.stream(details.split("\\R")).filter(x -> !x.isBlank()).toList());
        return "upload_batch";
    }

    @PostMapping("/upload/batches/{id}/retry")
    public String retry(@PathVariable Long id, java.security.Principal principal, RedirectAttributes ra) {
        UploadBatch b = batches.findById(id).orElse(null);
        if (b == null || !b.getUploader().getUsername().equals(principal.getName())) {
            ra.addFlashAttribute("error", "批次不存在");
            return "redirect:/upload";
        }
        if (b.getStatus() != BatchStatus.REJECTED && b.getStatus() != BatchStatus.CONFLICT) {
            ra.addFlashAttribute("error", "只有失败/冲突批次可以重试");
            return "redirect:/upload/batches/" + id;
        }
        b.setStatus(BatchStatus.PENDING);
        b.setRows(0);
        b.setInsertedRows(0);
        b.setDuplicateRows(0);
        b.setErrors(0);
        b.setErrorDetails(null);
        b.setRejectReason(null);
        b.setReviewedBy(null);
        b.setReviewedAt(null);
        batches.save(b);
        asyncImport.start(id, false, "auto");
        ra.addFlashAttribute("ok", "已重新提交解析，批次号 " + id);
        return "redirect:/upload";
    }

    @PostMapping("/upload/batches/bulk-revoke")
    public String bulkRevokeOwn(@RequestParam(name = "batchIds", required = false) List<Long> batchIds,
                                java.security.Principal principal, RedirectAttributes ra) {
        AppUser user = users.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            ra.addFlashAttribute("error", "用户不存在");
            return "redirect:/upload";
        }
        if (batchIds == null || batchIds.isEmpty()) {
            ra.addFlashAttribute("error", "请先选择要撤回的批次");
            return "redirect:/upload";
        }
        int ok = 0;
        long deleted = 0;
        List<String> errors = new ArrayList<>();
        for (Long id : new java.util.LinkedHashSet<>(batchIds)) {
            try {
                deleted += importer.revokeOwn(id, user.getId(), user.getDisplayLabel());
                ok++;
            } catch (Exception e) {
                errors.add("#" + id + "：" + e.getMessage());
            }
        }
        if (ok > 0) ra.addFlashAttribute("ok", "已撤回 " + ok + " 个批次，删除流水 " + deleted + " 条，并清理源文件");
        if (!errors.isEmpty()) ra.addFlashAttribute("error", "部分失败：" + String.join("；", errors));
        return "redirect:/upload";
    }

    @PostMapping("/upload/batches/{id}/revoke")
    public String revokeOwn(@PathVariable Long id, java.security.Principal principal,
                            RedirectAttributes ra) {
        AppUser user = users.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            ra.addFlashAttribute("error", "用户不存在");
            return "redirect:/upload";
        }
        try {
            long deleted = importer.revokeOwn(id, user.getId(), user.getDisplayLabel());
            ra.addFlashAttribute("ok", "已撤回批次 #" + id + "，删除流水 " + deleted + " 条，请重新上传正确文件");
        } catch (Exception e) {
            ra.addFlashAttribute("error", "撤回失败：" + e.getMessage());
        }
        return "redirect:/upload";
    }

    @PostMapping("/upload")
    public String upload(@RequestParam Long storeId,
                         @RequestParam String month,
                         @RequestParam(defaultValue = "false") boolean overwriteConfirmed,
                         @RequestParam("files") MultipartFile[] incoming,
                         java.security.Principal principal,
                         RedirectAttributes ra) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            ra.addFlashAttribute("error", "月份格式应为 YYYY-MM");
            return "redirect:/upload";
        }
        Store store = stores.findById(storeId).orElse(null);
        AppUser user = users.findByUsername(principal.getName()).orElse(null);
        if (store == null || user == null) {
            ra.addFlashAttribute("error", "店铺或用户不存在");
            return "redirect:/upload";
        }
        if (incoming == null || incoming.length == 0) {
            ra.addFlashAttribute("error", "请选择文件");
            return "redirect:/upload";
        }
        UploadBatch approved = batches.findFirstByStore_IdAndMonthAndStatusOrderByReviewedAtDesc(
                storeId, month, BatchStatus.APPROVED).orElse(null);
        // 默认追加到已有批次；overwriteConfirmed=true 时才覆盖整月。
        // 旧数据删除在解析/月份校验成功之后由 ImportService 执行。
        String batchDir = UUID.randomUUID().toString();
        Path dir = uploadDir.resolve(batchDir);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            ra.addFlashAttribute("error", "创建上传目录失败：" + e.getMessage());
            return "redirect:/upload";
        }

        UploadBatch batch = new UploadBatch();
        batch.setUploader(user);
        batch.setStore(store);
        batch.setMonth(month);
        batch.setStoredDir(dir.toString());
        batch.setStatus(BatchStatus.PENDING);
        batch = batches.save(batch);

        int saved = 0;
        List<String> errors = new ArrayList<>();
        for (MultipartFile f : incoming) {
            if (f == null || f.isEmpty()) continue;
            String original = f.getOriginalFilename() == null ? "upload.bin" : f.getOriginalFilename();
            String name = Path.of(original).getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (!(lower.endsWith(".zip") || lower.endsWith(".csv") || lower.endsWith(".xlsx"))) {
                errors.add(name + "：只支持 ZIP/CSV/XLSX");
                continue;
            }
            Path target = dir.resolve(name).normalize();
            if (!target.startsWith(dir)) {
                errors.add(name + "：文件名不合法");
                continue;
            }
            try (InputStream in = f.getInputStream()) {
                Files.copy(in, target);
                String sha = sha256(target);
                if (files.findFirstBySha256(sha).isPresent()) {
                    errors.add(name + "：相同文件已经上传过（SHA256 重复）");
                }
                files.save(new UploadFile(batch, name, sha, Files.size(target), target.toString()));
                saved++;
            } catch (Exception e) {
                errors.add(name + "：保存失败 " + e.getMessage());
            }
        }

        if (saved == 0) {
            batch.setStatus(BatchStatus.REJECTED);
            batch.setRejectReason("没有有效文件");
            batches.save(batch);
            ra.addFlashAttribute("error", "没有有效文件" + (errors.isEmpty() ? "" : "：" + String.join("；", errors)));
            return "redirect:/upload";
        }
        audits.save(new AuditLog(principal.getName(), "UPLOAD", "batch:" + batch.getId(),
                "store=" + store.getName() + " month=" + month + " files=" + saved, ""));
        // 不再人工审核：上传后立即后台解析并入库，同店同月自动覆盖旧批次。
        asyncImport.start(batch.getId(), overwriteConfirmed, "auto");
        ra.addFlashAttribute("ok", "已提交，正在自动解析入库。批次号 " + batch.getId());
        if (!errors.isEmpty()) {
            ra.addFlashAttribute("error", "上传提示：" + String.join("；", errors));
        }
        return "redirect:/upload";
    }

    @PostMapping("/upload/multi")
    public String uploadMulti(MultipartHttpServletRequest request,
                              java.security.Principal principal,
                              RedirectAttributes ra) {
        AppUser user = users.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            ra.addFlashAttribute("error", "用户不存在");
            return "redirect:/upload";
        }
        Map<String, List<MultipartFile>> fileMap = request.getMultiFileMap();
        List<String> ok = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int groups = 0;
        for (int i = 0; ; i++) {
            String sid = request.getParameter("storeId_" + i);
            if (sid == null) break;
            groups++;
            String month = request.getParameter("month_" + i);
            boolean overwrite = Boolean.parseBoolean(request.getParameter("overwriteConfirmed_" + i));
            List<MultipartFile> incoming = fileMap.get("files_" + i);
            if (sid.isBlank() || month == null || !month.matches("\\d{4}-\\d{2}")) {
                errors.add("第 " + (i + 1) + " 组：店铺或月份为空");
                continue;
            }
            Store store;
            try {
                store = stores.findById(Long.parseLong(sid)).orElse(null);
            } catch (NumberFormatException e) {
                store = null;
            }
            if (store == null || !store.isActive()) {
                errors.add("第 " + (i + 1) + " 组：店铺不存在或已停用");
                continue;
            }
            String key = store.getId() + "|" + month;
            if (!seen.add(key)) {
                errors.add(store.getName() + " " + month + "：同一店铺/月份重复");
                continue;
            }
            if (incoming == null || incoming.isEmpty()) {
                errors.add(store.getName() + "：没有文件");
                continue;
            }
            UploadBatch approved = batches.findFirstByStore_IdAndMonthAndStatusOrderByReviewedAtDesc(
                    store.getId(), month, BatchStatus.APPROVED).orElse(null);
            // 默认追加；只有勾选覆盖才替换整月。
            Path dir = uploadDir.resolve(UUID.randomUUID().toString());
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                errors.add(store.getName() + "：创建目录失败 " + e.getMessage());
                continue;
            }
            UploadBatch batch = new UploadBatch();
            batch.setUploader(user);
            batch.setStore(store);
            batch.setMonth(month);
            batch.setStoredDir(dir.toString());
            batch.setStatus(BatchStatus.PENDING);
            batch = batches.save(batch);

            int saved = 0;
            for (MultipartFile f : incoming) {
                if (f == null || f.isEmpty()) continue;
                String original = f.getOriginalFilename() == null ? "upload.bin" : f.getOriginalFilename();
                String name = Path.of(original).getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (!(lower.endsWith(".zip") || lower.endsWith(".csv") || lower.endsWith(".xlsx"))) {
                    errors.add(store.getName() + "/" + name + "：只支持 ZIP/CSV/XLSX");
                    continue;
                }
                Path target = dir.resolve(name).normalize();
                if (!target.startsWith(dir)) {
                    errors.add(store.getName() + "/" + name + "：文件名不合法");
                    continue;
                }
                try (InputStream in = f.getInputStream()) {
                    Files.copy(in, target);
                    String sha = sha256(target);
                    if (files.findFirstBySha256(sha).isPresent()) {
                        errors.add(store.getName() + "/" + name + "：相同文件已经上传过");
                    }
                    files.save(new UploadFile(batch, name, sha, Files.size(target), target.toString()));
                    saved++;
                } catch (Exception e) {
                    errors.add(store.getName() + "/" + name + "：保存失败 " + e.getMessage());
                }
            }
            if (saved == 0) {
                batch.setStatus(BatchStatus.REJECTED);
                batch.setRejectReason("没有有效文件");
                batches.save(batch);
                errors.add(store.getName() + "：没有有效文件");
                continue;
            }
            audits.save(new AuditLog(principal.getName(), "UPLOAD", "batch:" + batch.getId(),
                    "store=" + store.getName() + " month=" + month + " files=" + saved + " multi=true", ""));
            asyncImport.start(batch.getId(), overwrite, "auto");
            ok.add(store.getName() + "(#" + batch.getId() + ")");
        }
        if (groups == 0) {
            ra.addFlashAttribute("error", "没有有效的店铺分组");
        } else {
            if (!ok.isEmpty()) ra.addFlashAttribute("ok", "已提交自动入库：" + String.join("、", ok));
            if (!errors.isEmpty()) ra.addFlashAttribute("error", "提示：" + String.join("；", errors));
        }
        return "redirect:/upload";
    }

    @PostMapping("/api/upload/auto/preview")
    @ResponseBody
    public Map<String, Object> autoPreview(@RequestParam("files") MultipartFile[] incoming) throws IOException {
        AutoPackageService.Result r = null;
        try {
            r = autoPackage.parse(incoming, Map.of());
            final AutoPackageService.Result data = r;
            Map<String, Object> out = new LinkedHashMap<>();
            List<Map<String, Object>> groups = new ArrayList<>();
            for (AutoPackageService.Group g : r.groups()) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("storeId", g.storeId()); x.put("storeName", g.storeName()); x.put("month", g.month());
                x.put("rows", g.rows().size()); x.put("income", g.income()); x.put("expense", g.expense());
                x.put("periods", g.periods());
                x.put("files", g.files().stream().map(p -> p.getFileName().toString()).toList());
                var existing = batches.findFirstByStore_IdAndMonthAndStatusOrderByReviewedAtDesc(
                        g.storeId(), g.month(), BatchStatus.APPROVED).orElse(null);
                x.put("existingBatchId", existing == null ? null : existing.getId());
                x.put("existingRows", existing == null ? 0 : existing.getRows());
                x.put("existingUploader", existing == null || existing.getUploader() == null
                        ? null : existing.getUploader().getDisplayLabel());
                x.put("labels", g.files().stream().map(p -> {
                    Path root = data.tempDir();
                    try {
                        return root.relativize(p).toString().replace('\\', '/');
                    } catch (Exception e) {
                        return p.getFileName().toString();
                    }
                }).toList());
                groups.add(x);
            }
            List<Map<String, Object>> unknowns = new ArrayList<>();
            for (AutoPackageService.Unknown u : r.unknowns()) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("label", u.label()); x.put("month", u.month()); x.put("rows", u.rows());
                x.put("files", u.files().stream().map(p -> p.getFileName().toString()).toList());
                unknowns.add(x);
            }
            out.put("ok", true);
            out.put("groups", groups);
            out.put("unknowns", unknowns);
            out.put("errors", r.errors());
            out.put("warnings", r.warnings());
            out.put("received", incoming.length);
            out.put("uploaded", java.util.Arrays.stream(incoming)
                    .map(f -> f.getOriginalFilename() == null ? "" : f.getOriginalFilename())
                    .toList());
            autoPackage.cleanup(r.tempDir());
            return out;
        } catch (Exception e) {
            if (r != null) autoPackage.cleanup(r.tempDir());
            org.slf4j.LoggerFactory.getLogger(UploadController.class)
                    .error("auto upload preview failed", e);
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            err.put("error", "识别失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            err.put("groups", List.of());
            err.put("unknowns", List.of());
            err.put("errors", List.of());
            err.put("warnings", List.of());
            return err;
        }
    }

    @PostMapping("/upload/auto")
    public String autoImport(@RequestParam("files") MultipartFile[] incoming,
                             @RequestParam(defaultValue = "{}") String mapping,
                             java.security.Principal principal,
                             RedirectAttributes ra) throws IOException {
        AppUser user = users.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            ra.addFlashAttribute("error", "用户不存在");
            return "redirect:/upload";
        }
        Map<String, Long> map;
        try {
            map = json.readValue(mapping, new TypeReference<Map<String, Long>>() { });
        } catch (Exception e) {
            map = Map.of();
        }
        AutoPackageService.Result r = autoPackage.parse(incoming, map);
        if (!r.unknowns().isEmpty()) {
            autoPackage.cleanup(r.tempDir());
            ra.addFlashAttribute("error", "还有 " + r.unknowns().size() + " 个店铺无法识别，请先在预览里人工映射");
            return "redirect:/upload";
        }
        if (r.groups().isEmpty()) {
            autoPackage.cleanup(r.tempDir());
            ra.addFlashAttribute("error", "没有可入库的店铺，请检查 ZIP 目录/文件名是否包含店铺名和月份");
            return "redirect:/upload";
        }
        try {
            int n = autoPackage.importGroups(r, map, user, "auto");
            ra.addFlashAttribute("ok", "已自动分包并提交入库：" + n + " 个店铺批次");
        } catch (Exception e) {
            autoPackage.cleanup(r.tempDir());
            ra.addFlashAttribute("error", "自动分包失败：" + e.getMessage());
        }
        return "redirect:/upload";
    }

    @GetMapping("/api/upload/check")
    @ResponseBody
    public Map<String, Object> check(@RequestParam Long storeId, @RequestParam String month) {
        Map<String, Object> out = new LinkedHashMap<>();
        UploadBatch latest = batches.findFirstByStore_IdAndMonthOrderByCreatedAtDesc(storeId, month).orElse(null);
        UploadBatch approved = batches.findFirstByStore_IdAndMonthAndStatusOrderByReviewedAtDesc(
                storeId, month, BatchStatus.APPROVED).orElse(null);
        out.put("exists", latest != null);
        out.put("requiresConfirm", approved != null);
        out.put("approvedBatchId", approved == null ? null : approved.getId());
        out.put("latestBatchId", latest == null ? null : latest.getId());
        out.put("latestStatus", latest == null ? null : latest.getStatus().name());
        out.put("latestUploader", latest == null ? null : latest.getUploader().getDisplayLabel());
        out.put("latestRows", latest == null ? 0 : latest.getRows());
        out.put("latestInserted", latest == null ? 0 : latest.getInsertedRows());
        out.put("latestCreatedAt", latest == null ? null : latest.getCreatedAt().toString());
        return out;
    }

    @PostMapping("/api/upload/preview")
    @ResponseBody
    public Map<String, Object> preview(@RequestParam Long storeId,
                                       @RequestParam String month,
                                       @RequestParam("files") MultipartFile[] incoming) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        if (incoming == null || incoming.length == 0) {
            out.put("errors", List.of("请选择文件"));
            return out;
        }
        Path dir = uploadDir.resolve("preview").resolve(UUID.randomUUID().toString());
        Files.createDirectories(dir);
        List<FlowRow> rows = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<Map<String, Object>> fileInfos = new ArrayList<>();
        try {
            for (MultipartFile f : incoming) {
                if (f == null || f.isEmpty()) continue;
                String original = f.getOriginalFilename() == null ? "upload.bin" : f.getOriginalFilename();
                String name = Path.of(original).getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (!(lower.endsWith(".zip") || lower.endsWith(".csv") || lower.endsWith(".xlsx"))) {
                    errors.add(name + "：只支持 ZIP/CSV/XLSX");
                    continue;
                }
                Path target = dir.resolve(name).normalize();
                if (!target.startsWith(dir)) {
                    errors.add(name + "：文件名不合法");
                    continue;
                }
                try (InputStream in = f.getInputStream()) {
                    Files.copy(in, target);
                }
                try {
                    ParseResult r = parser.parse(target);
                    rows.addAll(r.rows());
                    for (String e : r.errors()) errors.add(name + "：" + e);
                } catch (Exception e) {
                    errors.add(name + "：解析失败 " + e.getMessage());
                }
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("name", name);
                info.put("size", f.getSize());
                fileInfos.add(info);
            }
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) { }
                });
            }
        }

        long mismatch = rows.stream().filter(r -> !month.equals(r.month())).count();
        double income = rows.stream().mapToDouble(FlowRow::income).sum();
        double expense = rows.stream().mapToDouble(FlowRow::expense).sum();
        List<String> dates = rows.stream().map(FlowRow::date).sorted().toList();
        List<Map<String, Object>> sample = rows.stream().limit(5).map(r -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("date", r.date()); x.put("type", r.type()); x.put("desc", r.desc());
            x.put("income", r.income()); x.put("expense", r.expense());
            return x;
        }).toList();
        out.put("files", fileInfos);
        out.put("rows", rows.size());
        out.put("income", Math.round(income * 100) / 100.0);
        out.put("expense", Math.round(expense * 100) / 100.0);
        out.put("dateFrom", dates.isEmpty() ? null : dates.get(0));
        out.put("dateTo", dates.isEmpty() ? null : dates.get(dates.size() - 1));
        out.put("monthMismatchRows", mismatch);
        out.put("sample", sample);
        out.put("errors", errors.stream().limit(30).toList());
        return out;
    }

    private List<String> months() {
        List<String> list = new ArrayList<>();
        YearMonth now = YearMonth.now();
        for (int i = 0; i < 12; i++) list.add(now.minusMonths(i).toString());
        return list;
    }

    private String sha256(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
