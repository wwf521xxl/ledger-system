package com.ledger.config;

import com.ledger.domain.AppUser;
import com.ledger.repo.AppUserRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(AppUserRepository users) {
        return username -> {
            AppUser u = users.findByUsername(username)
                    .orElseThrow(() -> new UsernameNotFoundException(username));
            if (!u.isActive()) throw new UsernameNotFoundException("disabled");
            return User.withUsername(u.getUsername())
                    .password(u.getPasswordHash())
                    .roles(u.getRole().name())
                    .build();
        };
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login", "/error", "/css/**", "/js/**", "/favicon.ico").permitAll()
                        .requestMatchers("/upload", "/upload/**").hasAnyRole("EMPLOYEE", "ADMIN")
                        .requestMatchers("/performance", "/performance/**").hasAnyRole("EMPLOYEE", "ADMIN")
                        .requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
                        .requestMatchers("/boss", "/boss/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/flows/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/summary/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/upload/**").hasAnyRole("EMPLOYEE", "ADMIN")
                        .requestMatchers("/api/boss/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/semantic/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/ops/**").hasRole("ADMIN")
                        .requestMatchers("/api/agent/**").hasAnyRole("ADMIN", "VIEWER")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login")
                        .defaultSuccessUrl("/", true)
                        .permitAll())
                .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?logout"))
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**"));
        return http.build();
    }
}
