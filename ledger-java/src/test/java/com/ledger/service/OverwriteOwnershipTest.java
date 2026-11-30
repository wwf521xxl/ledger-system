package com.ledger.service;

import com.ledger.domain.AppUser;
import com.ledger.domain.BatchStatus;
import com.ledger.domain.Role;
import com.ledger.domain.Store;
import com.ledger.domain.UploadBatch;
import com.ledger.domain.UploadFile;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.StoreRepository;
import com.ledger.repo.UploadBatchRepository;
import com.ledger.repo.UploadFileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖整月（overwrite）的归属校验。
 *
 * <p>回归的问题：overwriteConfirmed 是请求参数，员工只要能构造这个参数，
 * 就能删掉同一店铺同一月份里“别人”已经入库的流水。覆盖属于破坏性操作，
 * 必须只作用于上传人自己的批次。
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:overwritetest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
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
class OverwriteOwnershipTest {

    private static final String HEADER =
            "商户订单号,发生时间,收入金额（+元）,支出金额（-元）,账务类型,备注,业务描述\n";

    @Autowired ImportService importer;
    @Autowired UploadBatchRepository batches;
    @Autowired UploadFileRepository files;
    @Autowired StoreRepository stores;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;

    private Store store;
    private AppUser alice;
    private AppUser bob;

    @BeforeEach
    void setUp() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS month_store_summary (
                  biz_month VARCHAR(7), store_id BIGINT, gmv DOUBLE, orders BIGINT,
                  refund DOUBLE, net DOUBLE, days BIGINT, income DOUBLE, expense DOUBLE,
                  service_fee DOUBLE, other_expense DOUBLE, transfer_net DOUBLE
                )
                """);
        store = stores.save(new Store("覆盖测试店-" + UUID.randomUUID().toString().substring(0, 8)));
        alice = users.save(new AppUser("alice-" + UUID.randomUUID().toString().substring(0, 8),
                encoder.encode("pw"), Role.EMPLOYEE));
        bob = users.save(new AppUser("bob-" + UUID.randomUUID().toString().substring(0, 8),
                encoder.encode("pw"), Role.EMPLOYEE));
    }

    /** 造一个批次：一行流水，返回批次 id。 */
    private Long submitBatch(AppUser uploader, String month, String orderNo, double income,
                             Path tmp, String fileName) throws Exception {
        Path csv = tmp.resolve(fileName);
        Files.writeString(csv, HEADER
                + orderNo + ",2026-01-15 10:00:00," + income + ",0,交易收入,," + fileName + "\n",
                StandardCharsets.UTF_8);
        UploadBatch b = new UploadBatch();
        b.setUploader(uploader);
        b.setStore(store);
        b.setMonth(month);
        b.setStoredDir(tmp.toString());
        b = batches.save(b);
        files.save(new UploadFile(b, fileName, "sha-" + fileName, Files.size(csv), csv.toString()));
        return b.getId();
    }

    @Test
    @DisplayName("员工 A 覆盖上传，不得删除员工 B 已入库的同店同月流水")
    void overwriteByAnotherUserKeepsForeignBatch(@TempDir Path tmp) throws Exception {
        Long bobBatch = submitBatch(bob, "2026-01", "BOB-1", 100.0, tmp, "bob.csv");
        ImportService.ApproveResult bobResult = importer.approve(bobBatch, false, "bob");
        assertTrue(bobResult.ok(), "前置条件：B 的批次应入库成功");
        assertEquals(1, flowsOf(bobBatch), "前置条件：B 的批次应有 1 条流水");

        // A 对同店同月选择“覆盖整月”，并入库一条自己的流水。
        Long aliceBatch = submitBatch(alice, "2026-01", "ALICE-1", 50.0, tmp, "alice.csv");
        importer.approve(aliceBatch, true, "alice");

        assertEquals(1, flowsOf(bobBatch),
                "A 的覆盖动作不能删除 B 的流水（越权写 + 数据丢失）");
        assertEquals(1, flowsOf(aliceBatch), "A 自己的流水应正常入库");
        assertEquals(BatchStatus.APPROVED, batches.findById(bobBatch).orElseThrow().getStatus(),
                "B 的批次状态不应被改成 REPLACED");
    }

    @Test
    @DisplayName("同一员工覆盖上传自己的批次，旧流水应被替换")
    void overwriteBySameUserReplacesOwnBatch(@TempDir Path tmp) throws Exception {
        Long first = submitBatch(alice, "2026-01", "ALICE-1", 100.0, tmp, "alice1.csv");
        importer.approve(first, false, "alice");
        assertEquals(1, flowsOf(first));

        Long second = submitBatch(alice, "2026-01", "ALICE-2", 200.0, tmp, "alice2.csv");
        importer.approve(second, true, "alice");

        assertEquals(0, flowsOf(first), "本人覆盖：旧批次流水应被删除");
        assertEquals(1, flowsOf(second), "本人覆盖：新批次流水应入库");
        assertEquals(BatchStatus.REPLACED, batches.findById(first).orElseThrow().getStatus());
    }

    private int flowsOf(Long batchId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM flows WHERE batch_id=?", Integer.class, batchId);
        return n == null ? 0 : n;
    }
}
