package com.ledger.repo;

import com.ledger.domain.AppUser;
import com.ledger.domain.Role;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsername(String username);
    long countByRole(Role role);
    List<AppUser> findByRoleOrderByIdAsc(Role role);
}
