package com.ledger.web;

import com.ledger.domain.AppUser;
import com.ledger.domain.AuditLog;
import com.ledger.domain.Role;
import com.ledger.repo.AppUserRepository;
import com.ledger.repo.AuditLogRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;

@Controller
@RequestMapping("/admin/users")
public class AdminUserController {
    private final AppUserRepository users;
    private final AuditLogRepository audits;
    private final PasswordEncoder encoder;

    public AdminUserController(AppUserRepository users, AuditLogRepository audits, PasswordEncoder encoder) {
        this.users = users;
        this.audits = audits;
        this.encoder = encoder;
    }

    @GetMapping
    public String list(Model model, Principal principal) {
        model.addAttribute("users", users.findByRoleOrderByIdAsc(Role.EMPLOYEE));
        model.addAttribute("username", principal.getName());
        return "admin_users";
    }

    @PostMapping
    public String create(@RequestParam String username,
                         @RequestParam String displayName,
                         @RequestParam String password,
                         Principal principal,
                         RedirectAttributes ra) {
        username = username == null ? "" : username.trim();
        displayName = displayName == null ? "" : displayName.trim();
        if (!username.matches("[0-9A-Za-z_]{1,20}")) {
            ra.addFlashAttribute("error", "账号只允许 1～20 位字母、数字、下划线");
            return "redirect:/admin/users";
        }
        if (displayName.isEmpty()) {
            ra.addFlashAttribute("error", "姓名不能为空");
            return "redirect:/admin/users";
        }
        if (password == null || password.length() < 6) {
            ra.addFlashAttribute("error", "密码至少 6 位");
            return "redirect:/admin/users";
        }
        if (users.findByUsername(username).isPresent()) {
            ra.addFlashAttribute("error", "账号已存在：" + username);
            return "redirect:/admin/users";
        }
        AppUser u = new AppUser(username, encoder.encode(password), Role.EMPLOYEE);
        u.setDisplayName(displayName);
        users.save(u);
        audits.save(new AuditLog(principal.getName(), "USER_CREATE", "user:" + u.getId(),
                "username=" + username + " name=" + displayName, ""));
        ra.addFlashAttribute("ok", "已新增员工：" + displayName);
        return "redirect:/admin/users";
    }

    @PostMapping("/{id}/reset")
    public String reset(@PathVariable Long id, @RequestParam String password,
                        Principal principal, RedirectAttributes ra) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null || u.getRole() != Role.EMPLOYEE) {
            ra.addFlashAttribute("error", "员工不存在");
            return "redirect:/admin/users";
        }
        if (password == null || password.length() < 6) {
            ra.addFlashAttribute("error", "密码至少 6 位");
            return "redirect:/admin/users";
        }
        u.setPasswordHash(encoder.encode(password));
        users.save(u);
        audits.save(new AuditLog(principal.getName(), "USER_RESET_PASSWORD", "user:" + id,
                "username=" + u.getUsername(), ""));
        ra.addFlashAttribute("ok", "已重置密码：" + u.getDisplayLabel());
        return "redirect:/admin/users";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable Long id, Principal principal, RedirectAttributes ra) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null || u.getRole() != Role.EMPLOYEE) {
            ra.addFlashAttribute("error", "员工不存在");
            return "redirect:/admin/users";
        }
        u.setActive(!u.isActive());
        users.save(u);
        audits.save(new AuditLog(principal.getName(), u.isActive() ? "USER_ENABLE" : "USER_DISABLE",
                "user:" + id, "username=" + u.getUsername(), ""));
        ra.addFlashAttribute("ok", (u.isActive() ? "已启用：" : "已停用：") + u.getDisplayLabel());
        return "redirect:/admin/users";
    }
}
