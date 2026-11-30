package com.ledger.web;

import com.ledger.domain.AppUser;
import com.ledger.repo.AppUserRepository;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class HomeController {
    private final AppUserRepository users;

    public HomeController(AppUserRepository users) {
        this.users = users;
    }

    @GetMapping("/")
    public String home(Authentication auth) {
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"))) {
            return "redirect:/admin";
        }
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_VIEWER"))) {
            return "redirect:/boss";
        }
        return "redirect:/upload";
    }

    @GetMapping("/login")
    public String login() {
        return "login";
    }

    @GetMapping("/boss")
    public String boss(Model model, Authentication auth) {
        model.addAttribute("username", users.findByUsername(auth.getName())
                .map(AppUser::getDisplayLabel).orElse(auth.getName()));
        return "boss";
    }
}
