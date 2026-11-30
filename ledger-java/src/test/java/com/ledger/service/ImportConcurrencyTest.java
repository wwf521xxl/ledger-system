package com.ledger.service;

import com.ledger.domain.AppUser;
import com.ledger.domain.Store;
import com.ledger.domain.UploadBatch;
import com.ledger.domain.UploadFile;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.StoreRepository;
import com.ledger.repo.UploadBatchRepository;
import com.ledger.repo.UploadFileRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:importtest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.upload-dir=target/test-uploads",
        "app.store-root=target/test-stores",
        "app.admin-password=admin123",
        "app.employee-password=employee123",
        "app.viewer-password=viewer123",
        "app.wecom-webhook="
})
class ImportConcurrencyTest {
    @Autowired ImportService importer;
    @Autowired UploadBatchRepository batches;
    @Autowired UploadFileRepository files;
    @Autowired StoreRepository stores;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @Test
    void twoApprovesOfSameBatchDoNotDuplicateFlows(@TempDir Path tmp) throws Exception {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS month_store_summary (
                  biz_month VARCHAR(7), store_id BIGINT, gmv DOUBLE, orders BIGINT,
                  refund DOUBLE, net DOUBLE, days BIGINT, income DOUBLE, expense DOUBLE,
                  service_fee DOUBLE, other_expense DOUBLE, transfer_net DOUBLE
                )
                """);
        Store store = stores.save(new Store("并发测试店"));
        AppUser admin = users.findByUsername("admin").orElseThrow();
        Path csv = tmp.resolve("bill.csv");
        Files.writeString(csv, "商户订单号,发生时间,收入金额（+元）,支出金额（-元）,账务类型,备注,业务描述\n"
                + "CONC-1,2026-01-15 10:00:00,12.34,0,交易收入,,并发测试\n", StandardCharsets.UTF_8);

        UploadBatch batch = new UploadBatch();
        batch.setUploader(admin);
        batch.setStore(store);
        batch.setMonth("2026-01");
        batch.setStoredDir(tmp.toString());
        batch = batches.save(batch);
        files.save(new UploadFile(batch, "bill.csv", "sha-conc", Files.size(csv), csv.toString()));
        Long id = batch.getId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<ImportService.ApproveResult> a = pool.submit(() -> {
                start.await();
                return importer.approve(id, false, "test-a");
            });
            Future<ImportService.ApproveResult> b = pool.submit(() -> {
                start.await();
                return importer.approve(id, false, "test-b");
            });
            start.countDown();
            a.get(20, TimeUnit.SECONDS);
            b.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flows WHERE batch_id=?", Integer.class, id);
        assertEquals(1, count, "two concurrent approves must not duplicate the same flow");
    }
}
