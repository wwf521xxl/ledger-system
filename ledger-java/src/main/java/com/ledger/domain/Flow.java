package com.ledger.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "flows",
        indexes = @Index(name = "idx_flow_store_hash", columnList = "store_id,flow_hash"),
        uniqueConstraints = @UniqueConstraint(name = "uk_flows_store_hash", columnNames = {"store_id", "flow_hash"}))
@Getter
@Setter
@NoArgsConstructor
public class Flow {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id", nullable = false)
    private Store store;

    @Column(name = "store_name", nullable = false, length = 120)
    private String storeName;

    @Column(name = "biz_month", nullable = false, length = 7)
    private String month;

    @Column(name = "biz_date", nullable = false, length = 10)
    private String date;

    @Column(name = "biz_ts", length = 19)
    private String bizTs;

    @Column(name = "biz_period", nullable = false, length = 10)
    private String period;

    @Column(name = "order_no", length = 80)
    private String orderNo;

    @Column(name = "biz_type", nullable = false, length = 60)
    private String type;

    @Column(name = "biz_desc", length = 500)
    private String desc;

    @Column(nullable = false)
    private double income;

    @Column(nullable = false)
    private double expense;

    @Column(nullable = false)
    private double net;

    @Column(name = "is_transfer", nullable = false)
    private boolean transfer;

    @Column(name = "flow_hash", nullable = false, length = 512)
    private String hash;

    @Column(name = "uploaded_by", nullable = false, length = 60)
    private String uploadedBy;

    @Column(name = "batch_id", nullable = false)
    private Long batchId;

    @Column(name = "source_file", length = 300)
    private String sourceFile;
}
