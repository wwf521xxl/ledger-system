-- Stable dedupe key: order|timestamp|type|income|expense|meaningful-desc.
-- Legacy hashes contain the timestamp as field 2, so we can backfill biz_ts
-- without re-reading source files. Description is kept only where it carries
-- meaning (blank order or fee subtype); normal order descriptions are mutable.
--
-- Keep this migration index-aware: drop secondary indexes, do ONE full-table
-- update, then rebuild them. Updating 8 indexes twice on 3.5M rows is slower
-- than rebuilding them once.

ALTER TABLE flows ADD COLUMN IF NOT EXISTS biz_ts VARCHAR(19);

DROP INDEX IF EXISTS uk_flows_store_hash;
DROP INDEX IF EXISTS idx_flow_store_hash;
DROP INDEX IF EXISTS idx_flows_date;
DROP INDEX IF EXISTS idx_flows_month;
DROP INDEX IF EXISTS idx_flows_month_date_id;
DROP INDEX IF EXISTS idx_flows_period_full;
DROP INDEX IF EXISTS idx_flows_store_month;
DROP INDEX IF EXISTS idx_flows_biz_period;
DROP INDEX IF EXISTS idx_flows_store_biz_period;

UPDATE flows
SET biz_ts = split_part(flow_hash, '|', 2),
    flow_hash =
      COALESCE(order_no, '') || '|' ||
      split_part(flow_hash, '|', 2) || '|' ||
      biz_type || '|' ||
      to_char(income, 'FM999999999990.00') || '|' ||
      to_char(expense, 'FM999999999990.00') || '|' ||
      CASE
        WHEN COALESCE(order_no, '') = ''
          OR biz_type IN ('技术服务费', '扣款', '其他扣费')
        THEN COALESCE(biz_desc, '')
        ELSE ''
      END;

CREATE UNIQUE INDEX uk_flows_store_hash ON flows (store_id, flow_hash);
CREATE INDEX idx_flow_store_hash ON flows (store_id, flow_hash);
CREATE INDEX idx_flows_date ON flows (biz_date);
CREATE INDEX idx_flows_month ON flows (biz_month);
CREATE INDEX idx_flows_month_date_id ON flows (biz_month, biz_date, id);
CREATE INDEX idx_flows_period_full ON flows (period_full);
CREATE INDEX idx_flows_store_month ON flows (store_id, biz_month);
CREATE INDEX idx_flows_biz_period ON flows (biz_period);
CREATE INDEX idx_flows_store_biz_period ON flows (store_id, biz_period);
