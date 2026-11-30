package com.ledger.service;

import com.ledger.domain.AppUser;
import com.ledger.domain.AuditLog;
import com.ledger.domain.Store;
import com.ledger.domain.UploadBatch;
import com.ledger.domain.UploadFile;
import com.ledger.importer.FlowRow;
import com.ledger.importer.LedgerParser;
import com.ledger.importer.ParseResult;
import com.ledger.repo.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class AutoPackageService {
    private static final Pattern MONTH = Pattern.compile("(20\\d{2})[-年.](\\d{1,2})");
    private final LedgerParser parser;
    private final StoreRepository stores;
    private final UploadBatchRepository batches;
    private final UploadFileRepository uploadFiles;
    private final AuditLogRepository audits;
    private final AsyncImportService asyncImport;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final Path uploadDir;

    public AutoPackageService(LedgerParser parser, StoreRepository stores,
                              UploadBatchRepository batches, UploadFileRepository uploadFiles,
                              AuditLogRepository audits, AsyncImportService asyncImport,
                              org.springframework.jdbc.core.JdbcTemplate jdbc,
                              @Value("${app.upload-dir}") String uploadDir) {
        this.parser = parser;
        this.stores = stores;
        this.batches = batches;
        this.uploadFiles = uploadFiles;
        this.audits = audits;
        this.asyncImport = asyncImport;
        this.jdbc = jdbc;
        this.uploadDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    public record Group(Long storeId, String storeName, String month, List<Path> files,
                        List<FlowRow> rows, double income, double expense, Set<String> periods) {
    }

    public record Unknown(String label, String month, int rows, List<Path> files) {
    }

    public record Result(Path tempDir, List<Group> groups, List<Unknown> unknowns,
                         List<String> errors, List<String> warnings, List<String> sourceNames) {
    }

    public Result parse(MultipartFile[] uploads, Map<String, Long> mapping) throws IOException {
        Path dir = uploadDir.resolve("auto").resolve(UUID.randomUUID().toString());
        Files.createDirectories(dir);
        List<Path> saved = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> names = new ArrayList<>();
        try {
            for (MultipartFile f : uploads) {
                if (f == null || f.isEmpty()) continue;
                String name = f.getOriginalFilename() == null ? "upload.bin" : f.getOriginalFilename();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".zip")) {
                    String zipBase = name.substring(0, name.length() - 4);
                    try (ZipInputStream zin = new ZipInputStream(f.getInputStream())) {
                        ZipEntry e;
                        while ((e = zin.getNextEntry()) != null) {
                            if (e.isDirectory()) continue;
                            String entry = e.getName().replace('\\', '/');
                            if (entry.toLowerCase(Locale.ROOT).contains("__macosx")) continue;
                            String le = entry.toLowerCase(Locale.ROOT);
                            if (!(le.endsWith(".csv") || le.endsWith(".xlsx") || le.endsWith(".xls"))) continue;
                            // 一个 ZIP 通常就是一个店铺：外层 ZIP 名参与匹配，内部文件名只作辅助。
                            String logical = zipBase + "/" + entry;
                            Path target = safe(dir, logical);
                            Files.createDirectories(target.getParent());
                            Files.copy(zin, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                            saved.add(target); names.add(logical);
                        }
                    }
                } else if (lower.endsWith(".csv") || lower.endsWith(".xlsx") || lower.endsWith(".xls")) {
                    Path target = safe(dir, name);
                    Files.copy(f.getInputStream(), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    saved.add(target); names.add(name);
                } else {
                    errors.add(name + "：只支持 ZIP/CSV/XLSX");
                }
            }

            Map<String, List<Path>> grouped = new LinkedHashMap<>();
            Map<String, List<FlowRow>> rowsByKey = new LinkedHashMap<>();
            Map<String, String> meta = new LinkedHashMap<>();
            Map<String, String> unknownLabels = new LinkedHashMap<>();
            if (saved.isEmpty()) {
                errors.add("没有读取到 CSV/XLSX/XLS 文件；如果是 ZIP，请确认压缩包内是表格文件");
            }
            for (int i = 0; i < saved.size(); i++) {
                Path p = saved.get(i);
                String label = names.get(i);
                ParseResult pr;
                try {
                    pr = parser.parse(p);
                } catch (Exception e) {
                    errors.add(label + "：解析失败 " + e.getMessage());
                    continue;
                }
                if (!pr.errors().isEmpty()) {
                    errors.add(label + "：" + pr.errors().get(0));
                }
                try {
                    String hash = sha256(p);
                    List<Long> oldBatches = jdbc.queryForList(
                            "SELECT batch_id FROM upload_files WHERE sha256=? LIMIT 1", Long.class, hash);
                    if (!oldBatches.isEmpty()) {
                        warnings.add(label + "：文件重复，已存在于批次 #" + oldBatches.get(0));
                    }
                } catch (Exception e) {
                    warnings.add(label + "：文件重复检查失败：" + e.getMessage());
                }
                if (pr.rows().isEmpty()) {
                    if (pr.errors().isEmpty()) errors.add(label + "：没有解析到行");
                    continue;
                }
                String month = detectMonth(label, pr.rows());
                if (month == null) {
                    errors.add(label + "：无法识别月份，请把 YYYY-MM 放进文件名或目录名");
                    continue;
                }
                String rowMonth = pr.rows().get(0).month();
                if (!month.equals(rowMonth)) {
                    errors.add(label + "：文件名月份 " + month + " 与数据月份 " + rowMonth + " 不一致");
                    continue;
                }
                Store store = null;
                Long mapped = mapping.get(label);
                if (mapped == null) mapped = mapping.get("unknown:" + label);
                if (mapped != null) store = stores.findById(mapped).orElse(null);
                if (store == null) store = matchStore(label);
                String key;
                if (store == null) {
                    key = "unknown:" + label;
                    unknownLabels.put(key, label);
                } else {
                    key = store.getId() + "|" + month;
                    meta.put(key, store.getId() + "|" + store.getName() + "|" + month);
                }
                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
                rowsByKey.computeIfAbsent(key, k -> new ArrayList<>()).addAll(pr.rows());
            }

            List<Group> groups = new ArrayList<>();
            List<Unknown> unknowns = new ArrayList<>();
            for (var e : grouped.entrySet()) {
                String key = e.getKey();
                List<FlowRow> rows = rowsByKey.getOrDefault(key, List.of());
                if (key.startsWith("unknown:")) {
                    String label = unknownLabels.getOrDefault(key, key);
                    String month = rows.isEmpty() ? null : rows.get(0).month();
                    unknowns.add(new Unknown(label, month, rows.size(), e.getValue()));
                } else {
                    String metaValue = meta.get(key);
                    if (metaValue == null) {
                        errors.add("内部识别错误：店铺分组缺少元数据，请重新预览");
                        continue;
                    }
                    String[] m = metaValue.split("\\|", 3);
                    Set<String> periods = new TreeSet<>();
                    double income = 0, expense = 0;
                    for (FlowRow r : rows) {
                        if (r.period() != null) periods.add(r.period());
                        income += r.income();
                        expense += r.expense();
                    }
                    groups.add(new Group(Long.parseLong(m[0]), m[1], m[2], e.getValue(), rows,
                            round(income), round(expense), periods));
                }
            }
            groups.sort(Comparator.comparing(Group::storeName).thenComparing(Group::month));
            unknowns.sort(Comparator.comparing(Unknown::label));
            return new Result(dir, groups, unknowns, errors, warnings, names);
        } catch (IOException e) {
            cleanup(dir);
            throw e;
        }
    }

    public int importGroups(Result result, Map<String, Long> mapping, AppUser user, String reviewer) throws IOException {
        if (!result.unknowns().isEmpty()) {
            throw new IllegalStateException("还有未识别店铺，请先人工映射");
        }
        int created = 0;
        for (Group g : result.groups()) {
            Store store = stores.findById(g.storeId()).orElse(null);
            if (store == null) continue;
            Path batchDir = uploadDir.resolve(UUID.randomUUID().toString());
            Files.createDirectories(batchDir);
            UploadBatch batch = new UploadBatch();
            batch.setUploader(user);
            batch.setStore(store);
            batch.setMonth(g.month());
            batch.setStoredDir(batchDir.toString());
            batch.setStatus(com.ledger.domain.BatchStatus.PENDING);
            batch = batches.save(batch);
            int n = 0;
            for (Path p : g.files()) {
                String name = p.getFileName().toString();
                Path target = batchDir.resolve(name);
                if (Files.exists(target)) target = batchDir.resolve(UUID.randomUUID() + "_" + name);
                Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                uploadFiles.save(new UploadFile(batch, target.getFileName().toString(), sha256(target),
                        Files.size(target), target.toString()));
                n++;
            }
            audits.save(new AuditLog(reviewer, "UPLOAD", "batch:" + batch.getId(),
                    "auto-package store=" + store.getName() + " month=" + g.month() + " files=" + n, ""));
            asyncImport.start(batch.getId(), false, reviewer);
            created++;
        }
        cleanup(result.tempDir());
        return created;
    }

    public void cleanup(Path dir) {
        if (dir == null) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
    }

    private Store matchStore(String label) {
        String text = label == null ? "" : label;
        List<Store> hits = new ArrayList<>();
        for (Store s : stores.findByActiveTrueOrderByNameAsc()) {
            boolean hit = text.contains(s.getName());
            if (!hit && s.getAliases() != null) {
                for (String a : s.getAliases().split("[,，;；]")) {
                    if (!a.isBlank() && text.contains(a.trim())) { hit = true; break; }
                }
            }
            if (hit) hits.add(s);
        }
        if (hits.isEmpty()) return null;
        hits.sort((a, b) -> b.getName().length() - a.getName().length());
        if (hits.size() > 1 && hits.get(0).getName().length() == hits.get(1).getName().length()) {
            return null; // 同名长度歧义，交给人工
        }
        return hits.get(0);
    }

    private String detectMonth(String label, List<FlowRow> rows) {
        // 数据行里的月份最可信；文件名常带下载时间（如 2026-11-16-15-29-43），不能优先采用。
        Set<String> months = new TreeSet<>();
        for (FlowRow r : rows) months.add(r.month());
        if (months.size() == 1) return months.iterator().next();
        if (months.size() > 1) return null;

        Matcher m = MONTH.matcher(label);
        if (m.find()) {
            int y = Integer.parseInt(m.group(1));
            int mo = Integer.parseInt(m.group(2));
            if (mo >= 1 && mo <= 12) return String.format(Locale.ROOT, "%04d-%02d", y, mo);
        }
        return null;
    }

    private Path safe(Path dir, String name) throws IOException {
        String clean = name.replace('\\', '/');
        while (clean.startsWith("/")) clean = clean.substring(1);
        Path p = dir.resolve(clean).normalize();
        if (!p.startsWith(dir)) throw new IOException("非法路径：" + name);
        return p;
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String sha256(Path p) throws IOException {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
