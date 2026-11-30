package com.ledger.config;

import com.ledger.domain.AppUser;
import com.ledger.domain.Role;
import com.ledger.domain.Store;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.StoreRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 首次启动时播种账号和店铺。
 *
 * 这里刻意不写真实员工姓名：仓库会公开，姓名属于个人信息。
 * 真实姓名请通过配置注入（不入库），例如：
 *   app.employees=1:张三,2:李四,3:王五
 * 未配置时使用“员工01…员工16”作为占位显示名。
 *
 * 注意：seed 只在账号不存在时创建，因此线上已有账号的 displayName 不会被覆盖。
 */
@Component
public class DataInitializer implements CommandLineRunner {
    private final AppUserRepository users;
    private final StoreRepository stores;
    private final PasswordEncoder encoder;
    private final String adminPassword;
    private final String employeePassword;
    private final String viewerPassword;
    private final String storeRoot;
    private final Map<String, String> displayNames;

    /** 工号列表：账号名就是工号，与业务侧一致。 */
    private static final String[] EMPLOYEE_IDS = {
            "1", "2", "3", "4", "5", "6", "7", "8",
            "9", "10", "11", "12", "13", "14", "15", "16"
    };

    public DataInitializer(AppUserRepository users, StoreRepository stores, PasswordEncoder encoder,
                           @Value("${app.admin-password}") String adminPassword,
                           @Value("${app.employee-password}") String employeePassword,
                           @Value("${app.viewer-password}") String viewerPassword,
                           @Value("${app.store-root}") String storeRoot,
                           @Value("${app.employees:}") String employeesSpec) {
        this.users = users;
        this.stores = stores;
        this.encoder = encoder;
        this.adminPassword = adminPassword;
        this.employeePassword = employeePassword;
        this.viewerPassword = viewerPassword;
        this.storeRoot = storeRoot;
        this.displayNames = parseEmployees(employeesSpec);
    }

    /** 解析 "1:张三,2:李四"；格式不对的片段直接忽略，不阻塞启动。 */
    private static Map<String, String> parseEmployees(String spec) {
        Map<String, String> map = new HashMap<>();
        if (spec == null || spec.isBlank()) return map;
        for (String part : spec.split("[,;]")) {
            int idx = part.indexOf(':');
            if (idx <= 0) continue;
            String id = part.substring(0, idx).trim();
            String name = part.substring(idx + 1).trim();
            if (!id.isEmpty() && !name.isEmpty()) map.put(id, name);
        }
        return map;
    }

    @Override
    public void run(String... args) throws Exception {
        seedUser("admin", adminPassword, Role.ADMIN);
        seedUser("employee", employeePassword, Role.EMPLOYEE);
        seedUser("boss", viewerPassword, Role.VIEWER);
        for (int i = 0; i < EMPLOYEE_IDS.length; i++) {
            String username = EMPLOYEE_IDS[i];
            String displayName = displayNames.getOrDefault(username,
                    String.format("员工%02d", i + 1));
            AppUser user = users.findByUsername(username).orElse(null);
            if (user == null) {
                user = new AppUser(username, encoder.encode(employeePassword), Role.EMPLOYEE);
                user.setDisplayName(displayName);
                users.save(user);
                System.out.println("[seed] employee=" + username + " name=" + displayName);
            } else if (user.getDisplayName() == null || user.getDisplayName().isBlank()) {
                user.setDisplayName(displayName);
                users.save(user);
            }
        }
        // 16 个员工一人一号后，停用旧的共用 employee 账号。
        users.findByUsername("employee").ifPresent(u -> {
            if (u.isActive()) {
                u.setActive(false);
                u.setDisplayName("旧共用员工账号");
                users.save(u);
                System.out.println("[seed] disabled shared employee account");
            }
        });
        if (stores.count() == 0) {
            List<Store> list = new ArrayList<>();
            Path root = Path.of(storeRoot);
            if (Files.isDirectory(root)) {
                try (var stream = Files.list(root)) {
                    stream.filter(Files::isDirectory)
                            .map(p -> p.getFileName().toString())
                            .sorted()
                            .forEach(name -> list.add(new Store(name)));
                }
            }
            if (list.isEmpty()) {
                list.add(new Store("示例店铺A"));
                list.add(new Store("示例店铺B"));
            }
            stores.saveAll(list);
            System.out.println("[seed] stores=" + list.size() + " from " + storeRoot);
        }
    }

    private void seedUser(String username, String password, Role role) {
        if (users.findByUsername(username).isPresent()) return;
        users.save(new AppUser(username, encoder.encode(password), role));
        System.out.println("[seed] user=" + username + " role=" + role + " (change password in production)");
    }
}
