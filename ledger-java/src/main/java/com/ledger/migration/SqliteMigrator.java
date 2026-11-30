package com.ledger.migration;

import com.ledger.repo.StoreRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次性迁移：Python SQLite -> Java 数据库（H2/PostgreSQL）。
 * 用法：--app.migrate-sqlite="D:\...\账务统计.db"
 * 迁移后不要再加这个参数，否则会重复尝试。
 */
@Component
@Order(10)
public class SqliteMigrator implements CommandLineRunner {
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final StoreRepository stores;
    private final String source;

    public SqliteMigrator(DataSource dataSource, JdbcTemplate jdbc, StoreRepository stores,
                          @Value("${app.migrate-sqlite:}") String source) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.stores = stores;
        this.source = source;
    }

    @Override
    public void run(String... args) throws Exception {
        if (source == null || source.isBlank()) return;
        Path db = Path.of(source);
        if (!Files.exists(db)) {
            System.out.println("[migrate] skip, not found: " + db);
            return;
        }
        Long existing = jdbc.queryForObject("SELECT COUNT(*) FROM flows", Long.class);
        if (existing != null && existing > 0) {
            System.out.println("[migrate] skip, flows already exists=" + existing);
            return;
        }

        Map<String, Long> storeIds = new HashMap<>();
        stores.findAll().forEach(s -> storeIds.put(s.getName(), s.getId()));

        String insert = """
                INSERT INTO flows
                (store_id, store_name, biz_month, biz_date, biz_period, order_no, biz_type, biz_desc,
                 income, expense, net, is_transfer, flow_hash, uploaded_by, batch_id, source_file)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """;
        long total = 0;
        try (Connection src = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
             PreparedStatement ps = src.prepareStatement("""
                     SELECT store_id, store_name, month, date, period, order_no, type, desc,
                            income, expense, net, is_transfer, hash
                     FROM flows
                     """)) {
            ps.setFetchSize(2000);
            try (ResultSet rs = ps.executeQuery()) {
                List<Object[]> batch = new ArrayList<>(1000);
                while (rs.next()) {
                    String storeName = rs.getString("store_name");
                    Long sid = storeIds.get(storeName);
                    if (sid == null) {
                        // 迁移时保持源店铺，不丢数据
                        var s = stores.save(new com.ledger.domain.Store(storeName));
                        sid = s.getId();
                        storeIds.put(storeName, sid);
                    }
                    batch.add(new Object[]{
                            sid, storeName, rs.getString("month"), rs.getString("date"), rs.getString("month") + "-" + rs.getString("period"),
                            rs.getString("order_no"), rs.getString("type"), rs.getString("desc"),
                            rs.getDouble("income"), rs.getDouble("expense"), rs.getDouble("net"),
                            rs.getInt("is_transfer") != 0, rs.getString("hash"), "migration", 0L, "sqlite"
                    });
                    if (batch.size() >= 1000) {
                        jdbc.batchUpdate(insert, batch);
                        total += batch.size();
                        batch.clear();
                        if (total % 100000 == 0) System.out.println("[migrate] " + total);
                    }
                }
                if (!batch.isEmpty()) {
                    jdbc.batchUpdate(insert, batch);
                    total += batch.size();
                }
            }
        }
        System.out.println("[migrate] done flows=" + total);
    }
}
