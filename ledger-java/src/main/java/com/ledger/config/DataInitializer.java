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
import java.util.List;

@Component
public class DataInitializer implements CommandLineRunner {
    private final AppUserRepository users;
    private final StoreRepository stores;
    private final PasswordEncoder encoder;
    private final String adminPassword;
    private final String employeePassword;
    private final String viewerPassword;
    private final String storeRoot;

    private static final String[][] EMPLOYEES = {
            {"1", "易小婷"}, {"2", "天猫欧阳柳"}, {"3", "邓小美"}, {"4", "肖梅萍"},
            {"5", "拼多多欧阳柳"}, {"6", "樊鑫"}, {"7", "胡彩丽"}, {"8", "刘晓燕"},
            {"9", "谢娴娜"}, {"10", "马水艳"}, {"11", "周雨莎"}, {"12", "江薰艳"},
            {"13", "巫雅茹"}, {"14", "罗娟"}, {"15", "肖洁"}, {"16", "肖津"}
    };

    public DataInitializer(AppUserRepository users, StoreRepository stores, PasswordEncoder encoder,
                           @Value("${app.admin-password}") String adminPassword,
                           @Value("${app.employee-password}") String employeePassword,
                           @Value("${app.viewer-password}") String viewerPassword,
                           @Value("${app.store-root}") String storeRoot) {
        this.users = users;
        this.stores = stores;
        this.encoder = encoder;
        this.adminPassword = adminPassword;
        this.employeePassword = employeePassword;
        this.viewerPassword = viewerPassword;
        this.storeRoot = storeRoot;
    }

    @Override
    public void run(String... args) throws Exception {
        seedUser("admin", adminPassword, Role.ADMIN);
        seedUser("employee", employeePassword, Role.EMPLOYEE);
        seedUser("boss", viewerPassword, Role.VIEWER);
        for (String[] e : EMPLOYEES) {
            AppUser user = users.findByUsername(e[0]).orElse(null);
            if (user == null) {
                user = new AppUser(e[0], encoder.encode(employeePassword), Role.EMPLOYEE);
                user.setDisplayName(e[1]);
                users.save(user);
                System.out.println("[seed] employee=" + e[0] + " name=" + e[1]);
            } else if (user.getDisplayName() == null || user.getDisplayName().isBlank()) {
                user.setDisplayName(e[1]);
                users.save(user);
            }
        }
        // 10 个员工一人一号后，停用旧的共用 employee 账号。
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
