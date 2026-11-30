package com.ledger.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "audit_logs")
@Getter
@Setter
@NoArgsConstructor
public class AuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_name", length = 60)
    private String user;

    @Column(nullable = false, length = 60)
    private String action;

    @Column(length = 500)
    private String target;

    @Column(length = 1000)
    private String detail;

    @Column(length = 60)
    private String ip;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public AuditLog(String user, String action, String target, String detail, String ip) {
        this.user = user;
        this.action = action;
        this.target = target;
        this.detail = detail;
        this.ip = ip;
    }
}
